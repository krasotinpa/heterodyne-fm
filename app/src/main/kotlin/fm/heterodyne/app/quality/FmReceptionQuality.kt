package fm.heterodyne.app.quality

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

internal data class FmReceptionWindow(
    val level: Int?,
    val channelPowerDbfs: Double,
    val discriminatorNoiseDb: Double,
    val railFraction: Double,
    val snrDb: Double?,
)

/** Relative FM quality from short, evenly spaced bursts of the same center-tuned 240 ksample/s CU8 stream. */
internal class FmReceptionQuality {
    private val real = DoubleArray(BURST_PAIRS)
    private val imaginary = DoubleArray(BURST_PAIRS)
    private val phase = DoubleArray(BURST_PAIRS)

    fun estimate(iq: ByteArray): FmReceptionWindow {
        require(iq.size == WINDOW_BYTES)
        val moments = FmPowerMoments()
        val histogram = IntArray(256)
        for (p in iq.indices step 2) {
            val i = iq[p].toInt() and 255
            val q = iq[p + 1].toInt() and 255
            moments.add(i, q)
            histogram[i]++
            histogram[q]++
        }
        var channel = 0.0
        var lower = 0.0
        var upper = 0.0
        var voice = 0.0
        var noise = 0.0
        var ultrasonic = 0.0
        var phaseMean = 0.0
        for (burst in 0 until BURSTS) {
            var phaseSum = 0.0
            var previousI = 0.0
            var previousQ = 0.0
            for (p in 0 until BURST_PAIRS) {
                val index = burst * STRIDE_BYTES + p * 2
                val rawI = iq[index].toInt() and 255
                val rawQ = iq[index + 1].toInt() and 255
                val i = rawI - 127.5
                val q = rawQ - 127.5
                real[p] = i * hann[p]
                imaginary[p] = q * hann[p]
                if (p > 0) {
                    phase[p] = atan2(q * previousI - i * previousQ, i * previousI + q * previousQ)
                    phaseSum += phase[p]
                }
                previousI = i
                previousQ = q
            }
            transform()
            for (bin in real.indices) {
                val frequency = frequency(bin)
                val power = power(bin)
                when {
                    frequency < -75_000 -> lower += power
                    frequency >= 75_000 -> upper += power
                    else -> channel += power
                }
            }

            // Keep the tuning offset for the frequency check, but remove it before the Hann
            // window spreads a constant phase step into the first audio bin (234.375 Hz).
            phaseMean += phaseSum
            val mean = phaseSum / (BURST_PAIRS - 1)
            for (p in real.indices) real[p] = (phase[p] - mean) * hann[p]
            imaginary.fill(0.0)
            transform()
            for (bin in 1 until BURST_PAIRS / 2) {
                val frequency = frequency(bin)
                val power = 2 * power(bin)
                when {
                    frequency in 210.0..<15_000.0 -> voice += power
                    frequency in 20_500.0..<22_500.0 -> noise += power
                    frequency in 63_000.0..<74_500.0 -> ultrasonic += power
                }
            }
        }
        val channelPower = decibels(channel / (WINDOW_GAIN * 2 * 127.5 * 127.5))
        val discriminatorNoise = decibels(noise / WINDOW_GAIN)
        val railFraction = moments.railPairs.toDouble() / FmPowerMoments.WINDOW
        val offset = phaseMean * IQ_RATE / (2 * PI * BURSTS * (BURST_PAIRS - 1))
        val plausible = maxOf(lower, upper) < channel * 0.6 && kotlin.math.abs(offset) < 28_000 &&
            voice / WINDOW_GAIN >= 0.002 && voice > noise * 30
        val level = if (plausible) {
            val relative = 1 + boundaries.count { discriminatorNoise <= it }
            val ceiling = if (railFraction >= 0.5 || decibels(ultrasonic / WINDOW_GAIN) > -16) 8 else 10
            minOf(relative, ceiling)
        } else null
        // Internal clipping may leave both CU8 rails untouched. A pile-up in any code
        // invalidates the amplitude model even if the FM modulation remains readable.
        val snr = moments.snrDb?.takeIf { plausible && histogram.max() < WINDOW_BYTES / 10 }
        return FmReceptionWindow(level, channelPower, discriminatorNoise, railFraction, snr)
    }

    private fun power(bin: Int) = real[bin] * real[bin] + imaginary[bin] * imaginary[bin]

    private fun transform() {
        for (i in real.indices) {
            val j = reversed[i]
            if (i < j) {
                val r = real[i]
                val q = imaginary[i]
                real[i] = real[j]
                imaginary[i] = imaginary[j]
                real[j] = r
                imaginary[j] = q
            }
        }
        var span = 2
        while (span <= BURST_PAIRS) {
            val half = span / 2
            val stride = BURST_PAIRS / span
            for (start in real.indices step span) {
                for (offset in 0 until half) {
                    val even = start + offset
                    val odd = even + half
                    val w = offset * stride
                    val r = real[odd] * cosine[w] - imaginary[odd] * sine[w]
                    val q = real[odd] * sine[w] + imaginary[odd] * cosine[w]
                    real[odd] = real[even] - r
                    imaginary[odd] = imaginary[even] - q
                    real[even] += r
                    imaginary[even] += q
                }
            }
            span *= 2
        }
    }

    companion object {
        const val IQ_RATE = FmPowerMoments.WINDOW * 2
        const val WINDOW_BYTES = IQ_RATE
        const val BURSTS = 15
        const val BURST_PAIRS = 1024
        const val STRIDE_BYTES = WINDOW_BYTES / BURSTS

        private val hann = DoubleArray(BURST_PAIRS) { 0.5 - 0.5 * cos(2 * PI * it / (BURST_PAIRS - 1)) }
        private val WINDOW_GAIN = BURSTS * BURST_PAIRS * hann.sumOf { it * it }
        private val reversed = IntArray(BURST_PAIRS) { Integer.reverse(it) ushr 22 }
        private val cosine = DoubleArray(BURST_PAIRS / 2) { cos(-2 * PI * it / BURST_PAIRS) }
        private val sine = DoubleArray(BURST_PAIRS / 2) { sin(-2 * PI * it / BURST_PAIRS) }
        private val boundaries = doubleArrayOf(-20.0, -23.0, -26.0, -29.0, -32.0, -35.0, -38.0, -41.0, -44.0)

        private fun frequency(bin: Int) = (if (bin < BURST_PAIRS / 2) bin else bin - BURST_PAIRS) *
            (IQ_RATE.toDouble() / BURST_PAIRS)

        private fun decibels(power: Double) = 10 * log10(power.coerceAtLeast(1e-14))
    }
}
