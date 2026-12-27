package fm.heterodyne.app.audio

import java.util.concurrent.locks.LockSupport
import fm.heterodyne.app.rds.RdsDecoder
import fm.heterodyne.app.rds.RdsReadout

/** A receiver implementing this input delivers serial U8 I,Q blocks on its sample worker.
 * Start schedules capture. Stop returns only after release, or throws on timeout and supports retry.
 * An unexpected end or IO error calls failed. The producer may reuse the array after samples returns.
 */
interface FmIqInput {
    fun startIq(sampleRate: Int, samples: (ByteArray, Int) -> Unit, failed: () -> Unit)
    fun stopIq()
}

/** Tags each transfer at capture with its confirmed tuning epoch. A retune starts a new epoch,
 * even on a return to the same frequency. A known sample discontinuity also starts a new epoch.
 * A delayed buffer keeps its original tag.
 */
interface TunedFmIqInput : FmIqInput {
    val tuningEpoch: Long
    fun startTunedIq(sampleRate: Int, samples: (Long, ByteArray, Int) -> Unit, failed: () -> Unit)
    override fun startIq(sampleRate: Int, samples: (ByteArray, Int) -> Unit, failed: () -> Unit) =
        startTunedIq(sampleRate, { _, iq, length -> samples(iq, length) }, failed)
}

internal data class FmPcmDiagnostics(
    val afterRead: Long,
    val queued: Long,
    val dropped: Long,
    val iqBlocks: Long,
    val iqBytes: Long,
    val produced: Long,
)

/** The sample worker demodulates; the AudioTrack thread only consumes completed mono frames. */
internal class FmPcmSource(private val input: FmIqInput, private val capacityFrames: Int = 24_000,
                            private val millis: () -> Long = { System.nanoTime() / 1_000_000 },
                            private val iqTrace: ((SdrAudioTrace?) -> Unit)? = null) : AudioSource {
    init { require(capacityFrames > 0) }
    override val channels = 1
    @Volatile private var stream: Stream? = null
    val rds: RdsReadout? get() {
        val tuned = input as? TunedFmIqInput ?: return null
        return stream?.reading(tuned.tuningEpoch)
    }
    @Volatile var stopPending = false
        private set

    var trace: SdrAudioTrace? = null // Assigned by AudioPlayback before opening the source.
    var adaptiveReads = false
    var lastAdaptiveReadStart = 0L
        private set
    val depth get() = checkNotNull(stream).depth
    val dropped get() = checkNotNull(stream).dropped
    val ended get() = checkNotNull(stream).ended

    override fun open() {
        check(stream == null)
        lastAdaptiveReadStart = 0L
        val next = Stream(capacityFrames, millis, trace)
        stream = next
        iqTrace?.invoke(trace)
        if (input is TunedFmIqInput) {
            input.startTunedIq(FmMonoDemodulator.IQ_RATE, { epoch, iq, length ->
                if (epoch == input.tuningEpoch) next.acceptTuned(epoch, iq, length)
            }, next::end)
        } else input.startIq(FmMonoDemodulator.IQ_RATE, next::accept, next::end)
    }

    override fun read(out: ByteArray) = readSdr(out, 0, out.size, wait = !adaptiveReads)

    fun readSdr(out: ByteArray, offset: Int, limit: Int, wait: Boolean, refill: Boolean = false): Int {
        val current = checkNotNull(stream)
        val activeTrace = trace
        if (!adaptiveReads && activeTrace == null) return current.read(out, offset, limit, wait)
        val begin = System.nanoTime()
        if (adaptiveReads) lastAdaptiveReadStart = begin
        if (activeTrace == null) return current.read(out, offset, limit, wait)
        activeTrace.readStarted(begin)
        val before = current.depth
        val count = current.read(out, offset, limit, wait)
        activeTrace.audio(if (refill) "refill" else "read", begin, System.nanoTime(),
            count.toLong(), before, current.depth)
        return count
    }
    override fun badPackets() = 0L
    fun diagnostics() = stream?.diagnostics()
    override fun close() {
        val previous = stream ?: return
        previous.end()
        stopPending = true
        input.stopIq()
        iqTrace?.invoke(null)
        trace?.finalPcm = previous.diagnostics()
        trace = null
        stream = null
        stopPending = false
    }

    // A late callback owns only its original stream, including its filter history.
    private class Stream(capacity: Int, private val millis: () -> Long, private val trace: SdrAudioTrace?) {
        private data class Epoch(val number: Long, val rds: RdsDecoder)
        @Volatile private var epoch: Epoch? = null
        private var demodulator = FmMonoDemodulator()
        fun reading(currentEpoch: Long): RdsReadout? = if (ended) null
            else epoch?.takeIf { it.number == currentEpoch }?.rds?.readout()

        fun acceptTuned(number: Long, iq: ByteArray, length: Int) {
            if (ended) return
            if (epoch?.number != number) {
                val next = Epoch(number, RdsDecoder(millis))
                demodulator = FmMonoDemodulator(next.rds)
                epoch = next
            }
            accept(iq, length)
        }

        private val ring = ShortArray(capacity)
        private var scratch = ShortArray(4096)
        private val reader = Thread.currentThread()
        // Single producer and single consumer. Publish each cursor only after its copy completes.
        @Volatile private var written = 0L
        @Volatile private var consumed = 0L
        @Volatile var ended = false
            private set
        @Volatile var dropped = 0L
            private set
        val depth get() = written - consumed
        @Volatile private var iqBlocks = 0L
        @Volatile private var iqBytes = 0L
        private var queuedAfterRead = 0L

        // The audio thread owns consumed and queuedAfterRead. The producer may progress
        // while the snapshot reads its counters.
        fun diagnostics() = FmPcmDiagnostics(queuedAfterRead, depth, dropped, iqBlocks, iqBytes, written + dropped)

        fun accept(iq: ByteArray, length: Int) {
            if (ended) return
            if (length !in 0..iq.size) { end(); return }
            val maximum = length / 10 + 1 // two bytes per complex input, five inputs per PCM frame
            if (maximum > scratch.size) scratch = ShortArray(maximum)
            val begin = if (trace != null) System.nanoTime() else 0L
            val count = demodulator.process(iq, length, scratch)
            val free = ring.size - (written - consumed).toInt()
            val keep = minOf(count, free)
            if (ended) return
            iqBlocks++
            iqBytes += length
            dropped += count - keep
            if (keep == 0) {
                trace?.iq("publish", begin, System.nanoTime(), 0, depth, (count - keep).toLong())
                return
            }
            val tail = (written % ring.size).toInt()
            val first = minOf(keep, ring.size - tail)
            scratch.copyInto(ring, tail, 0, first)
            scratch.copyInto(ring, 0, first, keep)
            written += keep
            trace?.iq("publish", begin, System.nanoTime(), keep.toLong(), depth, (count - keep).toLong())
            LockSupport.unpark(reader)
        }

        fun read(out: ByteArray, offset: Int, limit: Int, wait: Boolean): Int {
            require(offset >= 0 && limit >= 2 && offset + limit <= out.size)
            if (wait && written == consumed && !ended) {
                val begin = if (trace != null) System.nanoTime() else 0L
                LockSupport.parkNanos(20_000_000)
                trace?.audio("read_wait", begin, System.nanoTime(), begin + 20_000_000L)
            }
            if (ended) return -1
            val count = minOf((written - consumed).toInt(), limit / 2)
            var head = (consumed % ring.size).toInt()
            for (n in 0 until count) {
                val sample = ring[head].toInt()
                out[offset + n * 2] = sample.toByte()
                out[offset + n * 2 + 1] = (sample shr 8).toByte()
                if (++head == ring.size) head = 0
            }
            consumed += count
            queuedAfterRead = written - consumed
            return count * 2
        }

        fun end() {
            ended = true
            LockSupport.unpark(reader)
        }
    }
}
