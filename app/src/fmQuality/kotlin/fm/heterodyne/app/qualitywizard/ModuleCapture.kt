package fm.heterodyne.app.qualitywizard

import fm.heterodyne.app.module.Band
import fm.heterodyne.app.module.ModuleRxFrame
import fm.heterodyne.app.module.TuneTarget
import java.io.OutputStream
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import org.json.JSONObject

internal data class ModuleCaptureResult(val confirmedAt: Long?, val frames: Int, val boundary: CaptureBoundary)
internal data class ModuleReadout(val status: String, val byte7: Int?, val name: String?, val message: String?)

/** The Module worker queues frames. The file worker formats and writes them outside the lock. */
internal class ModuleCapture(
    private val khz: Int,
    private val durationMillis: Long,
    private val armedAt: Long,
    private val clock: () -> Long,
) {
    private enum class Phase { Transition, Confirmation, Stable, Retuned }
    private enum class TextState { Empty, Transition, Carryover, Observed }
    private data class Text(val field: String, val value: String, val state: TextState, val terminated: Boolean)
    private data class Event(val frame: ModuleRxFrame, val phase: Phase, val byte6: Int?, val byte7: Int?, val text: Text?)
    private data class Observation(val millis: Long, val value: String)
    private val lock = Any()
    private val queue = ArrayDeque<Event>()
    private var bytes = 0L
    @Volatile private var writer: Thread? = null
    @Volatile private var end: CaptureBoundary? = null
    @Volatile var firstMillis: Long? = null
        private set
    private var strength: Pair<Long, Int>? = null
    private val transitionalText = mutableMapOf<String, String>()
    private val currentText = mutableMapOf<String, Observation>()
    val accepting get() = end == null

    fun frame(frame: ModuleRxFrame) {
        synchronized(lock) {
            if (frame.elapsedMillis < armedAt || expired(frame.elapsedMillis)) return
            val type = frame.bytes[5].toInt() and 255
            val onTarget = frame.confirmed == TuneTarget(Band.FM, khz) && !frame.transitioning
            val phase = when {
                firstMillis != null -> if (onTarget) Phase.Stable else Phase.Retuned
                type == 0x22 && onTarget -> Phase.Confirmation
                else -> Phase.Transition
            }
            if (phase == Phase.Confirmation) firstMillis = frame.elapsedMillis
            val byte6 = frame.bytes.getOrNull(6)?.unsigned()?.takeIf { type == 0x24 && frame.bytes.size > 7 }
            val byte7 = frame.bytes.getOrNull(7)?.unsigned()?.takeIf { type == 0x24 && frame.bytes.size > 8 }
            if (type == 0x24 && phase == Phase.Stable)
                strength = byte7?.let { frame.elapsedMillis to it }
            if (phase == Phase.Retuned) {
                strength = null
                currentText.clear()
            }
            val text = text(frame, type, phase)
            if (queue.size >= 512 || bytes + frame.bytes.size > 2 * 1024 * 1024) {
                end = CaptureBoundary(CaptureEnd.QueueFull, frame.elapsedMillis)
            } else {
                bytes += frame.bytes.size
                queue.addLast(Event(frame, phase, byte6, byte7, text))
                if (phase == Phase.Retuned) end = CaptureBoundary(CaptureEnd.Retuned, frame.elapsedMillis)
            }
        }
        LockSupport.unpark(writer)
    }

    fun finish(reason: CaptureEnd) {
        synchronized(lock) {
            if (end == null) end = CaptureBoundary(reason, clock())
        }
        LockSupport.unpark(writer)
    }

    fun readout(now: Long): ModuleReadout = synchronized(lock) {
        val value = strength
        val fresh = value?.takeIf { now - it.first in 0 until 2000 }?.second
        fun text(field: String) = currentText[field]?.takeIf { now - it.millis in 0 until 30_000 }?.value
        val status = when {
            fresh != null -> "Present"
            value != null -> "Stale"
            else -> "Missing"
        }
        ModuleReadout(status, fresh, text("name"), text("message"))
    }

    fun writeTo(output: OutputStream): ModuleCaptureResult {
        writer = Thread.currentThread()
        var frames = 0
        try {
            while (true) {
                val next = synchronized(lock) {
                    expired(clock())
                    queue.removeFirstOrNull()
                }
                if (next != null) {
                    output.write((next.json().toString() + "\n").toByteArray(Charsets.UTF_8))
                    frames++
                } else {
                    val boundary = synchronized(lock) { end.takeIf { queue.isEmpty() } }
                    if (boundary != null) return ModuleCaptureResult(firstMillis, frames, boundary)
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(25))
                }
            }
        } finally {
            writer = null
        }
    }

    private fun expired(now: Long): Boolean {
        if (end != null) return true
        val first = firstMillis
        val deadline = first?.plus(durationMillis) ?: (armedAt + 8000)
        if (now < deadline) return false
        end = CaptureBoundary(if (first == null) CaptureEnd.TimedOut else CaptureEnd.Complete, deadline)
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
