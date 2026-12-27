package fm.heterodyne.app.qualitywizard

import fm.heterodyne.app.module.Band
import fm.heterodyne.app.module.ModuleRxEnd
import fm.heterodyne.app.module.ModuleRxFrame
import fm.heterodyne.app.module.ModuleRxObserver
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import org.json.JSONObject

internal data class ModuleCaptureResult(val confirmedAt: Long?, val frames: Int, val boundary: CaptureBoundary)
internal data class ModuleReadout(val status: String, val byte7: Int?, val name: String?, val message: String?)

/** The Module worker publishes complete frames without waiting for the file worker. */
internal class ModuleCapture(
    private val khz: Int,
    private val durationMillis: Long,
    private val armedAt: Long,
    private val clock: () -> Long,
) : ModuleRxObserver {
    private enum class Phase { Transition, Confirmation, Stable, Retuned }
    private enum class TextState { Empty, Transition, Carryover, Observed }
    private data class Text(val field: String, val value: String, val state: TextState, val terminated: Boolean)
    private data class Event(val frame: ModuleRxFrame, val phase: Phase, val byte6: Int?, val byte7: Int?, val text: Text?)
    private data class Observation(val millis: Long, val value: String)
    private data class Published(
        val frames: Int = 0, val firstMillis: Long? = null, val end: CaptureBoundary? = null,
        val strength: Pair<Long, Int>? = null, val name: Observation? = null, val message: Observation? = null,
    )
    private val slots = arrayOfNulls<Event>(512)
    private val published = AtomicReference(Published())
    @Volatile private var consumed = 0
    private var bytes = 0L
    @Volatile private var writer: Thread? = null
    private val transitionalText = mutableMapOf<String, String>()
    private val currentText = mutableMapOf<String, Observation>()
    val firstMillis get() = published.get().firstMillis
    val accepting get() = published.get().end == null

    override fun frame(frame: ModuleRxFrame) {
        val before = published.get()
        val now = frame.elapsedMillis
        if (now < armedAt || before.end != null) return
        if (expire(before, now)) return
        if (before.frames - consumed == slots.size || bytes + frame.bytes.size > 2 * 1024 * 1024) {
            finish(CaptureEnd.QueueFull, now)
            return
        }
        val type = frame.bytes[5].unsigned()
        val onTarget = frame.confirmed?.band == Band.FM && frame.confirmed.frequencyKhz == khz && !frame.transitioning
        val phase = when {
            before.firstMillis != null -> if (onTarget) Phase.Stable else Phase.Retuned
            type == 0x22 && onTarget -> Phase.Confirmation
            else -> Phase.Transition
        }
        val byte6 = frame.bytes.getOrNull(6)?.unsigned()?.takeIf { type == 0x24 && frame.bytes.size > 7 }
        val byte7 = frame.bytes.getOrNull(7)?.unsigned()?.takeIf { type == 0x24 && frame.bytes.size > 8 }
        val retainedStrength = when {
            phase == Phase.Retuned -> null
            type == 0x24 && phase == Phase.Stable -> byte7?.let { now to it }
            else -> before.strength
        }
        val fields = text(frame, type, phase)
        val after = Published(before.frames + 1, before.firstMillis ?: now.takeIf { phase == Phase.Confirmation },
            CaptureBoundary(CaptureEnd.Retuned, now).takeIf { phase == Phase.Retuned }, retainedStrength,
            currentText["name"].takeUnless { phase == Phase.Retuned }, currentText["message"].takeUnless { phase == Phase.Retuned })
        slots[before.frames % slots.size] = Event(frame, phase, byte6, byte7, fields)
        if (published.compareAndSet(before, after)) bytes += frame.bytes.size
        LockSupport.unpark(writer)
    }

    override fun interrupted(reason: ModuleRxEnd) = finish(when (reason) {
        ModuleRxEnd.Retuned -> CaptureEnd.Retuned
        ModuleRxEnd.UsbFailure -> CaptureEnd.UsbFailure
    })

    fun finish(reason: CaptureEnd, now: Long = clock()) {
        while (true) {
            val before = published.get()
            if (before.end != null) return
            val expired = deadline(before, now)
            val ended = before.copy(end = expired ?: CaptureBoundary(reason, now))
            val revoked = expired == null && (reason == CaptureEnd.Retuned || reason == CaptureEnd.UsbFailure)
            val after = if (revoked) ended.copy(strength = null, name = null, message = null) else ended
            if (published.compareAndSet(before, after)) break
        }
        LockSupport.unpark(writer)
    }

    fun readout(now: Long): ModuleReadout {
        val state = published.get()
        val value = state.strength
        val fresh = value?.takeIf { now - it.first in 0 until 2000 }?.second
        fun text(field: Observation?) = field?.takeIf { now - it.millis in 0 until 30_000 }?.value
        val status = when {
            fresh != null -> "Present"
            value != null -> "Stale"
            else -> "Missing"
        }
        return ModuleReadout(status, fresh, text(state.name), text(state.message))
    }

    fun writeTo(output: OutputStream): ModuleCaptureResult {
        writer = Thread.currentThread()
        var confirmedAt: Long? = null
        try {
            while (true) {
                val before = published.get()
                if (consumed < before.frames) {
                    val slot = consumed % slots.size
                    val next = checkNotNull(slots[slot])
                    output.write((next.json().toString() + "\n").toByteArray(Charsets.UTF_8))
                    if (next.phase == Phase.Confirmation) confirmedAt = next.frame.elapsedMillis
                    slots[slot] = null
                    consumed++
                } else {
                    before.end?.let { return ModuleCaptureResult(confirmedAt, consumed, it) }
                    expire(before, clock())
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(25))
                }
            }
        } catch (_: IOException) {
            val boundary = CaptureBoundary(CaptureEnd.StorageFailure, clock())
            finish(boundary.reason, boundary.elapsedMillis)
            return ModuleCaptureResult(confirmedAt, consumed, boundary)
        } finally {
            writer = null
        }
    }

    private fun deadline(state: Published, now: Long): CaptureBoundary? {
        val first = state.firstMillis
        val deadline = first?.plus(durationMillis) ?: (armedAt + 8000)
        if (now < deadline) return null
        return CaptureBoundary(if (first == null) CaptureEnd.TimedOut else CaptureEnd.Complete, deadline)
    }

    private fun expire(before: Published, now: Long): Boolean {
        val boundary = deadline(before, now) ?: return false
        if (published.compareAndSet(before, before.copy(end = boundary))) LockSupport.unpark(writer)
        return true
    }

    private fun text(frame: ModuleRxFrame, type: Int, phase: Phase): Text? {
        val raw = frame.bytes
        val (field, body) = when {
            type == 0x22 && raw.size == 71 -> "name" to raw.copyOfRange(14, 30)
            type == 0x23 && raw.size == 72 -> "message" to raw.copyOfRange(7, 71)
            else -> return null
        }
        val value = body.toString(Charsets.ISO_8859_1).substringBefore('\r')
            .map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
        val state = when {
            phase != Phase.Stable -> {
                if (value.isNotEmpty()) transitionalText[field] = value
                TextState.Transition
            }
            value.isEmpty() -> {
                currentText.remove(field)
                TextState.Empty
            }
            transitionalText[field] == value -> TextState.Carryover
            else -> {
                transitionalText.remove(field)
                currentText[field] = Observation(frame.elapsedMillis, value)
                TextState.Observed
            }
        }
        return Text(field, value, state, '\r'.code.toByte() in body)
    }

    private fun Event.json() = JSONObject().put("source", "Super Radio USB Model B").put("direction", "RX")
        .put("utc", Instant.ofEpochMilli(frame.utcMillis).toString()).put("elapsed_ms", frame.elapsedMillis)
        .put("phase", phase.name).put("mode", frame.mode?.name).put("confirmed_khz", frame.confirmed?.frequencyKhz)
        .put("attributed_khz", khz.takeIf { phase == Phase.Stable })
        .put("wire_sequence", frame.bytes[2].unsigned()).put("type", frame.bytes[5].unsigned())
        .put("length", frame.bytes.size).put("raw_hex", frame.bytes.toHexString())
        .put("byte6", byte6).put("byte7", byte7).also { row ->
            text?.let {
                row.put(it.field, it.value).put("${it.field}_state", it.state.name)
                    .put("${it.field}_cr", it.terminated)
            }
        }

    private fun Byte.unsigned() = toInt() and 255
}
