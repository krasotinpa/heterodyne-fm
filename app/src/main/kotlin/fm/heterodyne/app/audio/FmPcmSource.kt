package fm.heterodyne.app.audio

import java.util.concurrent.locks.LockSupport

/** A receiver implementing this input delivers serial U8 I,Q blocks on its sample worker.
 * Start schedules capture. Stop returns only after release, or throws on timeout and supports retry.
 * An unexpected end or IO error calls failed. The producer may reuse the array after samples returns.
 */
interface FmIqInput {
    fun startIq(sampleRate: Int, samples: (ByteArray, Int) -> Unit, failed: () -> Unit)
    fun stopIq()
}

/** The sample worker demodulates; the AudioTrack thread only consumes completed mono frames. */
internal class FmPcmSource(private val input: FmIqInput, private val capacityFrames: Int = 24_000) : AudioSource {
    init { require(capacityFrames > 0) }
    override val channels = 1
    private var stream: Stream? = null
    @Volatile var stopPending = false
        private set

    override fun open() {
        check(stream == null)
        val next = Stream(capacityFrames)
        stream = next
        input.startIq(FmMonoDemodulator.IQ_RATE, next::accept, next::end)
    }

    override fun read(out: ByteArray) = checkNotNull(stream).read(out)
    override fun badPackets() = 0L
    override fun close() {
        val previous = stream ?: return
        previous.end()
        stopPending = true
        input.stopIq()
        stream = null
        stopPending = false
    }

    // A late callback owns only its original stream, including its filter history.
    private class Stream(capacity: Int) {
        private val demodulator = FmMonoDemodulator()
        private val ring = ShortArray(capacity)
        private var scratch = ShortArray(4096)
        private val reader = Thread.currentThread()
        // Single producer and single consumer. Publish each cursor only after its copy completes.
        @Volatile private var written = 0L
        @Volatile private var consumed = 0L
        @Volatile private var ended = false

        fun accept(iq: ByteArray, length: Int) {
            if (ended) return
            if (length !in 0..iq.size) { end(); return }
            val maximum = length / 10 + 1 // two bytes per complex input, five inputs per PCM frame
            if (maximum > scratch.size) scratch = ShortArray(maximum)
            val count = demodulator.process(iq, length, scratch)
            val free = ring.size - (written - consumed).toInt()
            val keep = minOf(count, free)
            if (keep == 0 || ended) return
            val tail = (written % ring.size).toInt()
            val first = minOf(keep, ring.size - tail)
            scratch.copyInto(ring, tail, 0, first)
            scratch.copyInto(ring, 0, first, keep)
            written += keep
            LockSupport.unpark(reader)
        }

        fun read(out: ByteArray): Int {
            require(out.size >= 2)
            if (written == consumed && !ended) LockSupport.parkNanos(20_000_000)
            if (ended) return -1
            val count = minOf((written - consumed).toInt(), out.size / 2)
            var head = (consumed % ring.size).toInt()
            for (n in 0 until count) {
                val sample = ring[head].toInt()
                out[n * 2] = sample.toByte()
                out[n * 2 + 1] = (sample shr 8).toByte()
                if (++head == ring.size) head = 0
            }
            consumed += count
            return count * 2
        }

        fun end() {
            ended = true
            LockSupport.unpark(reader)
        }
    }
}
