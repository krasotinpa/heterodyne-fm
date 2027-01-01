package fm.heterodyne.app.quality

import fm.heterodyne.app.receiver.ReceiverReception
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/** The IQ producer only copies raw blocks. At most one calculation can be in flight. */
internal class SdrReceptionQuality(
    private val clock: () -> Long,
    private val worker: Executor = receptionWorker,
) {
    private data class Reading(val value: ReceiverReception, val atMillis: Long)
    private class Input(val epoch: Long) {
        var offset = 0
        var startedAt = 0L
        var sample = ByteArray(FmReceptionQuality.WINDOW_BYTES)
        var spare = ByteArray(FmReceptionQuality.WINDOW_BYTES)
        @Volatile var reading: Reading? = null
        // Accessed only by the calculation worker.
        var smoothed: Double? = null
    }

    private val estimator = FmReceptionQuality()
    @Volatile private var input: Input? = null
    private val busy = AtomicBoolean()

    fun accept(epoch: Long, iq: ByteArray, length: Int = iq.size) {
        val stream = input?.takeIf { it.epoch == epoch } ?: Input(epoch).also { input = it }
        val now = clock()
        if (now - stream.startedAt >= MAX_AGE_MS) stream.offset = 0
        var received = 0
        while (received < length) {
            if (stream.offset == 0) stream.startedAt = now
            val count = minOf(length - received, FmReceptionQuality.WINDOW_BYTES - stream.offset)
            iq.copyInto(stream.sample, stream.offset, received, received + count)
            received += count
            stream.offset += count
            if (stream.offset == FmReceptionQuality.WINDOW_BYTES) {
                stream.offset = 0
                submit(stream)
            }
        }
    }

    private fun submit(stream: Input) {
        if (!busy.compareAndSet(false, true)) return
        val atMillis = clock()
        val sample = stream.sample
        stream.sample = stream.spare
        stream.spare = sample
        try {
            worker.execute {
                try {
                    if (input !== stream) return@execute
                    val window = estimator.estimate(sample)
                    val previous = stream.smoothed.takeIf { fresh(stream.reading) }
                    val filtered = window.level?.let { previous?.let { old -> (old + it) / 2 } ?: it.toDouble() }
                    stream.smoothed = filtered
                    stream.reading = filtered?.let {
                        Reading(ReceiverReception(it.roundToInt(), window.snrDb, 0), atMillis)
                    }
                } finally {
                    busy.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            busy.set(false)
        }
    }

    fun reading(epoch: Long): ReceiverReception? {
        val stream = input?.takeIf { it.epoch == epoch } ?: return null
        val reading = stream.reading ?: return null
        val age = clock() - reading.atMillis
        if (input !== stream || age !in 0 until MAX_AGE_MS) return null
        return if (age < 1000) reading.value else reading.value.copy(ageSeconds = 1)
    }

    private fun fresh(reading: Reading?) = reading != null && clock() - reading.atMillis in 0 until MAX_AGE_MS

    fun end() { input = null }

    companion object {
        private const val MAX_AGE_MS = 1_500L
        private val receptionWorker = ThreadPoolExecutor(0, 1, 5, TimeUnit.SECONDS, SynchronousQueue()) { work ->
            Thread(work, "SDR6-quality").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }
    }
}
