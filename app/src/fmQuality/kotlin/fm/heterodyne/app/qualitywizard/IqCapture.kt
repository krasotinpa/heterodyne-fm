package fm.heterodyne.app.qualitywizard

import fm.heterodyne.app.sdr.SdrIqEnd
import fm.heterodyne.app.sdr.SdrIqObserver
import fm.heterodyne.app.sdr.SdrIqTune
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

internal enum class CaptureEnd {
    Complete, Stopped, UsbFailure, Retuned, SequenceGap, QueueFull, TimedOut, Cancelled, StorageFailure, ProcessInterrupted
}
internal data class IqBlock(val sequence: Long, val elapsedMillis: Long)
internal data class CaptureBoundary(
    val reason: CaptureEnd, val elapsedMillis: Long, val expected: Long? = null, val actual: Long? = null,
)
internal data class CaptureResult(
    val bytes: Long, val railPairs: Long?, val tune: SdrIqTune?, val first: IqBlock?,
    val last: IqBlock?, val boundary: CaptureBoundary,
)

/** Single producer (SDR) and single consumer (file writer). The SDR copies and publishes only. */
internal class IqCapture(
    private val targetBytes: Long,
    private val deadlineMillis: Long = Long.MAX_VALUE,
    private val clock: () -> Long,
) : SdrIqObserver {
    private class Slot {
        val data = ByteArray(16_384)
        var size = 0
        var sequence = 0L
        var elapsedMillis = 0L
    }

    private data class Published(
        val blocks: Long = 0, val bytes: Long = 0, val firstMillis: Long? = null, val end: CaptureBoundary? = null,
    )

    private val slots = Array(32) { Slot() } // ~1.09 s at the unchanged 240,000 pair/s rate.
    // Publication and close share one atomic state. A cancellation either includes the entire block or rejects it.
    private val published = AtomicReference(Published())
    @Volatile private var consumed = 0L
    @Volatile private var writer: Thread? = null
    @Volatile var tune: SdrIqTune? = null
        private set
    val firstMillis get() = published.get().firstMillis
    val receivedBytes get() = published.get().bytes
    val accepting get() = published.get().end == null

    init { require(targetBytes > 0 && targetBytes % 2 == 0L) }

    override fun tuned(tune: SdrIqTune) { this.tune = tune }

    override fun samples(sequence: Long, elapsedMillis: Long, iq: ByteArray): Boolean {
        val before = published.get()
        if (before.end != null) return false
        if (elapsedMillis >= deadlineMillis) {
            finish(CaptureEnd.TimedOut, elapsedMillis)
            return false
        }
        if (before.blocks - consumed == slots.size.toLong()) {
            finish(CaptureEnd.QueueFull, elapsedMillis, sequence, sequence)
            return false
        }
        val slot = slots[(before.blocks % slots.size).toInt()]
        slot.size = minOf(targetBytes - before.bytes, iq.size.toLong()).toInt()
        require(slot.size in 2..slot.data.size && slot.size % 2 == 0)
        iq.copyInto(slot.data, endIndex = slot.size)
        slot.sequence = sequence
        slot.elapsedMillis = elapsedMillis
        val total = before.bytes + slot.size
        val end = if (total == targetBytes) CaptureBoundary(CaptureEnd.Complete, elapsedMillis) else null
        if (!published.compareAndSet(before, Published(before.blocks + 1, total, before.firstMillis ?: elapsedMillis, end)))
            return false
        LockSupport.unpark(writer)
        return end == null
    }

    override fun ended(reason: SdrIqEnd, elapsedMillis: Long, expected: Long?, actual: Long?) =
        finish(CaptureEnd.valueOf(reason.name), elapsedMillis, expected, actual)

    fun finish(reason: CaptureEnd, elapsedMillis: Long = clock(), expected: Long? = null, actual: Long? = null) {
        published.updateAndGet { state ->
            if (state.end == null) state.copy(end = CaptureBoundary(reason, elapsedMillis, expected, actual)) else state
        }
        LockSupport.unpark(writer)
    }

    fun writeTo(output: OutputStream, firstBlock: (SdrIqTune, IqBlock) -> Unit = { _, _ -> }): CaptureResult {
        writer = Thread.currentThread()
        var bytes = 0L
        var rails = 0L
        var first: IqBlock? = null
        var last: IqBlock? = null
        try {
            while (true) {
                val state = published.get()
                val end = state.end
                if (consumed == state.blocks) {
                    if (end != null) return CaptureResult(bytes, rails.takeIf { bytes > 0 }, tune, first, last, end)
                    if (clock() >= deadlineMillis) finish(CaptureEnd.TimedOut)
                    LockSupport.parkNanos(20_000_000)
                    continue
                }
                val slot = slots[(consumed % slots.size).toInt()]
                if (first == null) {
                    first = IqBlock(slot.sequence, slot.elapsedMillis)
                    firstBlock(checkNotNull(tune), first)
                }
                output.write(slot.data, 0, slot.size)
                for (offset in 0 until slot.size step 2) {
                    if (slot.data[offset].rail() || slot.data[offset + 1].rail()) rails++
                }
                bytes += slot.size
                last = IqBlock(slot.sequence, slot.elapsedMillis)
                consumed++
            }
        } catch (_: IOException) {
            val failedAt = clock()
            finish(CaptureEnd.StorageFailure, failedAt)
            return CaptureResult(bytes, rails.takeIf { bytes > 0 }, tune, first, last,
                CaptureBoundary(CaptureEnd.StorageFailure, failedAt))
        } finally { writer = null }
    }

    private fun Byte.rail() = this == 0.toByte() || this == (-1).toByte()
}
