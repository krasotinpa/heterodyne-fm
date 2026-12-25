package fm.heterodyne.app.quality

import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class FmQualityMeterTest {
    @Test fun equalSignalAndNoisePowerReadsZeroDecibels() {
        val meter = FmQualityMeter()
        meter.tune(90_300_000, 0)
        val iq = toneIq(FmQualityMeter.WINDOW, amplitude = 20.0, noiseSigma = 14.1421356237)
        meter.accept(iq, iq.size, 0)
        val reading = checkNotNull(meter.latest)
        assertEquals(QualityStatus.ESTIMATED, reading.status)
        assertEquals(0.0, checkNotNull(reading.snrDb), 0.25)
    }

    @Test fun weakPowerAloneDoesNotMeanPoorSnr() {
        val clean = measure(amplitude = 50.0, noiseSigma = 1.0)
        assertEquals(30.97, checkNotNull(clean.snrDb), 0.5)
        val strong = measure(amplitude = 40.0, noiseSigma = 8.0)
        val weak = measure(amplitude = 4.0, noiseSigma = 0.8)
        assertEquals(10.97, checkNotNull(strong.snrDb), 0.2)
        assertEquals(10.97, checkNotNull(weak.snrDb), 0.7)
        assertEquals(20.0, strong.powerDbfs - weak.powerDbfs, 0.1)
    }

    @Test fun noiseOnlyRailHitsAndConstantBytesDoNotProduceSnr() {
        val noiseOnly = measure(amplitude = 0.0, noiseSigma = 20.0)
        val equalPower = measure(amplitude = 20.0, noiseSigma = 14.1421356237)
        assertEquals(equalPower.powerDbfs, noiseOnly.powerDbfs, 0.1)
        assertEquals(QualityStatus.UNRESOLVED_SIGNAL, noiseOnly.status)
        assertNull(noiseOnly.snrDb)
        val clipped = measure(amplitude = 170.0, noiseSigma = 2.0)
        assertEquals(QualityStatus.RAIL_HIT, clipped.status)
        assertTrue(clipped.railPairs > 0)
        assertNull(clipped.snrDb)
        val constant = measure(amplitude = 0.0, noiseSigma = 0.0)
        assertEquals(QualityStatus.UNRESOLVED_NOISE, constant.status)
        assertNull(constant.snrDb)
    }

    @Test fun nextWindowStartsAfterMissingDataAndTuneAndStopInvalidateThePreviousReading() {
        val rows = mutableListOf<QualityReading>()
        val meter = FmQualityMeter(rows::add)
        val iq = toneIq(FmQualityMeter.WINDOW, amplitude = 20.0, noiseSigma = 14.1421356237)
        val window = FmQualityMeter.WINDOW.toLong()
        meter.tune(90_300_000, 0)
        meter.accept(iq, iq.size, 0)
        assertEquals(90_300_000, meter.latest?.frequencyHz)
        assertEquals(0L, meter.latest?.startPair)
        assertEquals(window, meter.latest?.endPair)

        meter.accept(iq, iq.size / 2, window)
        val afterGap = window + window / 2 + 8192
        meter.gap(afterGap)
        assertNull(meter.latest)
        meter.accept(iq, iq.size / 2, afterGap)
        assertNull(meter.latest)
        val afterSecondGap = afterGap + window / 2 + 8192
        meter.accept(iq, iq.size / 2, afterSecondGap)
        assertNull(meter.latest)
        meter.accept(iq, iq.size / 2, afterSecondGap + window / 2)
        assertEquals(afterSecondGap, meter.latest?.startPair)
        assertEquals(afterSecondGap + window, meter.latest?.endPair)

        val retune = afterSecondGap + window + window / 2
        meter.accept(iq, iq.size / 2, afterSecondGap + window)
        meter.tune(100_100_000, retune)
        assertNull(meter.latest)
        meter.accept(iq, iq.size / 2, retune)
        assertNull(meter.latest)
        meter.accept(iq, iq.size / 2, retune + window / 2)
        assertEquals(100_100_000, meter.latest?.frequencyHz)
        assertEquals(retune, meter.latest?.startPair)
        assertEquals(retune + window, meter.latest?.endPair)
        meter.stop()
        assertNull(meter.latest)
        meter.accept(iq, iq.size, retune + window)
        assertNull(meter.latest)
        assertEquals(3, rows.size)
        meter.tune(100_100_000, retune + 2 * window)
        meter.accept(iq, iq.size / 2, retune + 2 * window)
        assertNull(meter.latest)
    }

    private fun measure(amplitude: Double, noiseSigma: Double): QualityReading {
        val meter = FmQualityMeter()
        meter.tune(90_300_000, 0)
        val iq = toneIq(FmQualityMeter.WINDOW, amplitude, noiseSigma)
        meter.accept(iq, iq.size, 0)
        return checkNotNull(meter.latest)
    }
}

/** Original 1 kHz FM test tone, peak deviation 30 kHz. Noise sigma is per IQ component. */
internal fun toneIq(
    pairs: Int,
    amplitude: Double,
    noiseSigma: Double,
    deviationHz: Int = 30_000,
    offsetHz: Int = 0,
): ByteArray {
    val iq = ByteArray(pairs * 2)
    val random = Random(159)
    var phase = 0.0
    for (pair in 0 until pairs) {
        val instantaneousHz = offsetHz + deviationHz * sin(2 * PI * 1_000 * pair / 240_000)
        phase += 2 * PI * instantaneousHz / 240_000
        iq[2 * pair] = quantize(amplitude * cos(phase) + noiseSigma * random.nextGaussian())
        iq[2 * pair + 1] = quantize(amplitude * sin(phase) + noiseSigma * random.nextGaussian())
    }
    return iq
}

private fun quantize(value: Double) = (127.5 + value).roundToInt().coerceIn(0, 255).toByte()
