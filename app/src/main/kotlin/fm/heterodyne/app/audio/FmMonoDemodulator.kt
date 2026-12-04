package fm.heterodyne.app.audio

import fm.heterodyne.app.rds.RdsDecoder
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/** Center-tuned unsigned 8-bit I,Q at 240 ksample/s to signed mono PCM at 48 kHz. One instance per stream. */
internal class FmMonoDemodulator(private val rds: RdsDecoder? = null) {
    private var pendingI = -1
    private var previousI = 0.0
    private var previousQ = 0.0
    private var deemphasized = 0.0
    private val delay = DoubleArray(taps.size * 2)
    private var cursor = 0
    private var phase = 0

    fun process(iq: ByteArray, length: Int, pcm: ShortArray): Int {
        require(length in 0..iq.size)
        val pairs = (length.toLong() + if (pendingI >= 0) 1 else 0) / 2
        require((pairs + phase) / DECIMATION <= pcm.size)
        var written = 0
        var pos = 0
        while (pos < length) {
            if (pendingI < 0) pendingI = iq[pos++].toInt() and 255
            if (pos == length) break
            val i = pendingI - 127.5
            val q = (iq[pos++].toInt() and 255) - 127.5
            pendingI = -1
            val delta = if (previousI == 0.0 && previousQ == 0.0) 0.0
                else atan2(q * previousI - i * previousQ, i * previousI + q * previousQ)
            previousI = i
            previousQ = q
            rds?.sample(delta)
            deemphasized += emphasis * (delta - deemphasized)
            delay[cursor] = deemphasized
            delay[cursor + taps.size] = deemphasized
            if (++cursor == taps.size) cursor = 0
            if (++phase == DECIMATION) {
                phase = 0
                var value = 0.0
                for (k in taps.indices) value += taps[k] * delay[cursor + k]
                pcm[written++] = (value * scale).roundToInt().coerceIn(-32768, 32767).toShort()
            }
        }
        rds?.publishBlock()
        return written
    }

    companion object {
        const val IQ_RATE = 240_000
        private const val DECIMATION = 5
        private const val DEVIATION = 75_000
        private val scale = 32767.0 * IQ_RATE / (2 * PI * DEVIATION)
        private val emphasis = 1 - exp(-1.0 / (IQ_RATE * 50e-6))

        // Unity-gain Hamming-windowed low-pass. Reject the 19 kHz pilot and higher multiplex bands before /5.
        private val taps = DoubleArray(193) { index ->
            val n = index - 96
            val cutoff = 16_500.0 / IQ_RATE
            val sinc = if (n == 0) 2 * cutoff else sin(2 * PI * cutoff * n) / (PI * n)
            sinc * (0.54 - 0.46 * cos(2 * PI * index / 192))
        }.also { filter ->
            val sum = filter.sum()
            for (k in filter.indices) filter[k] /= sum
        }
    }
}
