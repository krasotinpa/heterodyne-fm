package fm.heterodyne.app.quality

import java.util.ArrayDeque
import java.util.Random
import java.util.concurrent.Executor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class FmReceptionQualityTest {
    @Test fun prefersCleanerModulatedSignalOnTheSameChannel() {
        val clean = checkNotNull(estimate(signal()).level)
        val noisy = checkNotNull(estimate(signal(noise = 8.0)).level)
        assertTrue("clean=$clean noisy=$noisy", clean >= 8 && noisy < clean)
    }

    @Test fun hidesWhiteNoiseCarrierAndAnAdjacentStation() {
        assertNull(estimate(signal(amplitude = 0.0, noise = 24.0)).level)
        assertNull(estimate(signal(modulation = false, noise = 1.0)).level)
        assertNull(estimate(signal(offset = 100_000.0)).level)
        assertNull(estimate(signal(offset = -100_000.0)).level)
    }

    @Test fun carrierOffsetIsNotVoiceModulation() {
        for (offsetHz in listOf(5_000, -5_000, 20_000)) {
            val carrier = toneIq(FmQualityMeter.WINDOW, 20.0, 2.0, deviationHz = 0, offsetHz = offsetHz)
            val result = estimate(carrier)
            assertNull("$offsetHz Hz: $result", result.level)
            assertNull("$offsetHz Hz: $result", result.snrDb)
        }
    }

    @Test fun rejectsHighPowerWithoutDistinguishableUsefulReception() {
        val noise = estimate(signal(amplitude = 0.0, noise = 110.0))
        assertTrue(noise.channelPowerDbfs > estimate(signal()).channelPowerDbfs)
        assertNull(noise.level)
        val adjacent = signal(offset = 100_000.0, amplitude = 70.0)
        val wanted = signal(amplitude = 8.0)
        val mixture = ByteArray(adjacent.size) { i ->
            ((adjacent[i].toInt() and 255) + (wanted[i].toInt() and 255) - 128).coerceIn(0, 255).toByte()
        }
        assertNull(estimate(mixture).level)
    }

    @Test fun pilotStereoAndRdsDoNotReplaceUsefulModulationOrMasqueradeAsNoise() {
        val mono = checkNotNull(estimate(signal()).level)
        val stereo = checkNotNull(estimate(signal(multiplex = true)).level)
        assertTrue("mono=$mono stereo=$stereo", stereo >= mono - 1)
        assertNull(estimate(signal(modulation = false, multiplex = true)).level)
    }

    @Test fun amplitudeLimitingCannotRaiseTheLevel() {
        val clean = checkNotNull(estimate(signal()).level)
        val railed = estimate(signal(amplitude = 500.0)).level
        assertTrue("clean=$clean clipped=$railed", railed == null || railed <= minOf(clean, 8))
        val internalClipping = estimate(signal(amplitude = 500.0, low = 40, high = 215)).level
        assertTrue("clean=$clean clipped=$internalClipping", internalClipping == null || internalClipping <= clean)
    }

    @Test fun snrNeedsAnUnclippedModulatedChannelAndUsesTheEntireWindow() {
        val noisy = signal(noise = 8.0)
        val result = estimate(noisy)
        assertEquals(14.49, checkNotNull(result.snrDb), 0.3)
        noisy[noisy.lastIndex] = 0
        assertNotNull(estimate(noisy).level)
        assertNull(estimate(noisy).snrDb)
        assertNull(estimate(signal(modulation = false, noise = 2.0)).snrDb)
        assertNull(estimate(signal(amplitude = 500.0, low = 48, high = 207)).snrDb)
    }

    @Test fun halfSecondWindowsSmoothOnlyConsecutiveReadingsAndReportIndependentSnr() {
        var now = 0L
        val monitor = SdrReceptionQuality({ now }, Executor { it.run() })
        val clean = signal()
        val noisy = signal(noise = 16.0)
        val noisyLevel = checkNotNull(estimate(noisy).level)
        assertTrue(noisyLevel < 9)
        monitor.accept(1, clean)
        assertEquals(10, monitor.reading(1)?.level)
        now += 500
        monitor.accept(1, noisy)
        val shown = checkNotNull(monitor.reading(1))
        assertTrue(shown.level in noisyLevel + 1..9)
        assertEquals(8.47, checkNotNull(shown.snrDb), 0.3)
        now += 1_000
        assertEquals(1_000L, monitor.reading(1)?.ageMillis(now))
        monitor.accept(1, signal(modulation = false))
        assertNull(monitor.reading(1))
        monitor.accept(1, noisy)
        assertEquals(noisyLevel, monitor.reading(1)?.level)
        monitor.accept(2, clean)
        assertEquals(10, monitor.reading(2)?.level)
        now += 1_500
        monitor.accept(2, noisy)
        assertEquals(noisyLevel, monitor.reading(2)?.level)
    }

    @Test fun rejectedCalculationCannotEscapeIntoTheIqReaderOrKeepItsPreviousValue() {
        var attempt = 0
        val monitor = SdrReceptionQuality({ 0L }, Executor {
            if (++attempt == 2) throw SecurityException("Thread creation refused")
            it.run()
        })
        val raw = signal()
        monitor.accept(1, raw)
        assertEquals(10, monitor.reading(1)?.level)
        monitor.accept(1, raw)
        assertNull(monitor.reading(1))
        monitor.accept(1, signal(noise = 16.0))
        assertEquals(7, monitor.reading(1)?.level)
    }

    @Test fun onlyFreshWindowsOfTheCurrentEpochAreVisible() {
        var now = 0L
        val work = ArrayDeque<Runnable>()
        val monitor = SdrReceptionQuality({ now }, Executor(work::addLast))
        val raw = signal()
        repeat(2) { monitor.accept(1, raw) }
        assertEquals(1, work.size)
        assertNull(monitor.reading(1)?.level)
        work.removeFirst().run()
        assertNotNull(monitor.reading(1)?.level)
        now += 1_500
        assertNull(monitor.reading(1)?.level)

        monitor.accept(1, raw)
        assertNull(monitor.reading(2)?.level)
        monitor.accept(2, raw)
        work.removeFirst().run()
        assertNull(monitor.reading(1)?.level)
        assertNull(monitor.reading(2)?.level)
        monitor.accept(2, raw)
        work.removeFirst().run()
        assertNotNull(monitor.reading(2)?.level)

        monitor.accept(2, raw)
        monitor.end()
        work.removeFirst().run()
        assertNull(monitor.reading(2)?.level)
    }

    @Test fun aLongGapCannotCompleteAnOldWindow() {
        var now = 0L
        val monitor = SdrReceptionQuality({ now }, Executor { it.run() })
        val half = signal().copyOf(120_000)
        monitor.accept(1, half)
        now += 1_500
        monitor.accept(1, half)
        assertNull(monitor.reading(1))
        monitor.accept(1, half)
        assertNotNull(monitor.reading(1))
    }

    @Test fun windowsCrossReadBoundariesAndCannotRetainTheReusableIqBuffer() {
        val raw = signal()
        val work = ArrayDeque<Runnable>()
        val monitor = SdrReceptionQuality({ 0L }, Executor(work::addLast))
        val reusable = ByteArray(16_384)
        var cursor = 0
        while (cursor < raw.size) {
            val length = minOf(reusable.size, raw.size - cursor)
            raw.copyInto(reusable, endIndex = cursor + length, startIndex = cursor)
            monitor.accept(7, reusable, length)
            cursor += length
        }
        reusable.fill(0)
        assertEquals(1, work.size)
        work.removeFirst().run()
        assertEquals(estimate(raw).level, monitor.reading(7)?.level)
    }

    private fun estimate(raw: ByteArray) = FmReceptionQuality().estimate(raw)

    companion object {
        internal fun signal(
            amplitude: Double = 60.0,
            noise: Double = 0.0,
            modulation: Boolean = true,
            offset: Double = 0.0,
            multiplex: Boolean = false,
            low: Int = 0,
            high: Int = 255,
        ): ByteArray {
            val rate = 240_000
            var phase = 0.0
            val random = Random(541)
            val bytes = ByteArray(rate)
            for (p in 0 until rate / 2) {
                val time = 2 * PI * p / rate
                val audio = if (modulation) 23_000 * sin(719 * time) + 10_000 * sin(1817 * time) +
                    4_000 * sin(4223 * time) else 0.0
                val stereo = if (multiplex) 6750 * sin(19_000 * time) + 8_000 * sin(31_000 * time) +
                    5_000 * sin(45_000 * time) + 1700 * sin(57_000 * time) else 0.0
                phase += 2 * PI * (offset + audio + stereo) / rate
                bytes[2 * p] = (127.5 + amplitude * cos(phase) + noise * random.nextGaussian()).roundToInt().coerceIn(low, high).toByte()
                bytes[2 * p + 1] = (127.5 + amplitude * sin(phase) + noise * random.nextGaussian()).roundToInt().coerceIn(low, high).toByte()
            }
            return bytes
        }
    }
}
