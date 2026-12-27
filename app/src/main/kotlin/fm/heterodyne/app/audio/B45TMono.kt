package fm.heterodyne.app.audio

import fm.heterodyne.app.audio.AudioTest.PORTION_BYTES
import java.util.concurrent.locks.LockSupport

private const val RETRY_NS = 5_000_000L
private const val DEADLINE_NS = 2_000_000_000L

/** Operates on AudioTest's existing portion. Ages belong to frames until Android accepts them. */
internal class B45TMono(
    private val source: FmPcmSource,
    private val sink: AudioTrackSink,
    private val trace: SdrAudioTrace,
    private val stopped: () -> Boolean,
) {
    private val ages = LongArray(PORTION_BYTES / 2)
    var extra = 0
        private set

    fun awaitRead(): Boolean {
        if (!stopped() && !source.ended && source.depth == 0L) {
            val begin = System.nanoTime()
            while (!stopped() && !source.ended && source.depth == 0L) LockSupport.park()
            trace.audio("pcm_wait", begin, System.nanoTime(), source.depth)
        }
        if (stopped()) return false
        verifyNoOverflow()
        val begin = System.nanoTime()
        val depth = source.depth
        val due = b45tReadDue(begin, source.lastAdaptiveReadStart, depth, sink.playbackPositionStarted) {
            (sink.bufferFrames - sink.bufferedFrames()).coerceAtLeast(0L)
        }
        if (due > begin) {
            waitUntil(due) { stopped() || source.ended || source.depth >= PRESSURE_FRAMES || source.dropped > 0L }
            trace.audio("reserve_wait", begin, System.nanoTime(), due, depth, source.depth)
        }
        if (stopped()) return false
        verifyNoOverflow()
        return true
    }

    fun write(portion: ByteArray, length: Int): Int {
        extra = 0
        var used = length
        var sent = 0
        ages.fill(source.lastAdaptiveReadStart, 0, used / 2)
        try {
            while (used > 0) {
                if (stopped()) throw SdrWriteStopped()
                verifyNoOverflow()
                check(System.nanoTime() - ages[0] < DEADLINE_NS) { "Oldest PCM reached 2 s" }
                val accepted = sink.writeSdrOnce(portion, 0, used)
                sent += accepted
                if (accepted > 0) {
                    portion.copyInto(portion, 0, accepted, used)
                    ages.copyInto(ages, 0, accepted / 2, used / 2)
                    used -= accepted
                }
                if (used == 0) break
                if (stopped()) throw SdrWriteStopped()
                verifyNoOverflow()
                if (used < PORTION_BYTES && source.depth > 0L && System.nanoTime() - source.lastAdaptiveReadStart >= REFILL_NS) {
                    val size = source.readSdr(portion, used, PORTION_BYTES - used, wait = false, refill = true)
                    check(size > 0) { "PCM source ended during refill" }
                    ages.fill(source.lastAdaptiveReadStart, used / 2, (used + size) / 2)
                    used += size
                    extra += size
                }
                val begin = System.nanoTime()
                val due = minOf(begin + RETRY_NS, ages[0] + DEADLINE_NS)
                waitUntil(due) { stopped() || source.ended || source.dropped > 0L }
                trace.audio("write_wait", begin, System.nanoTime(), due, used / 2L)
                check(!source.ended || stopped()) { "PCM source ended during write" }
            }
            return sent
        } finally {
            trace.pendingFrames = used / 2
        }
    }

    private fun verifyNoOverflow() = check(source.dropped == 0L) { "PCM ring overflow" }

    private inline fun waitUntil(due: Long, cancel: () -> Boolean) {
        while (!cancel()) {
            val remaining = due - System.nanoTime()
            if (remaining <= 0L) return
            LockSupport.parkNanos(remaining)
        }
    }
}

internal class SdrWriteStopped : RuntimeException()
