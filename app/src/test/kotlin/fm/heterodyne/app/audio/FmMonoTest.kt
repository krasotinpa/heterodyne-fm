package fm.heterodyne.app.audio

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class FmMonoTest {
    // 100 ms, unsigned interleaved I,Q, 240 ksample/s. Peak deviation 30 kHz.
    private fun carrier(tone: Int, amplitude: Double = 110.0): ByteArray {
        var phase = 0.0
        val iq = ByteArray(48_000)
        for (n in 0 until iq.size / 2) {
            phase += 2 * PI * 30_000 / 240_000 * sin(2 * PI * tone * n / 240_000)
            iq[2*n] = (127.5 + amplitude * cos(phase)).roundToInt().toByte()
            iq[2*n+1] = (127.5 + amplitude * sin(phase)).roundToInt().toByte()
        }
        return iq
    }

    private fun decode(iq: ByteArray, chunks: Int = iq.size): List<Int> {
        val demodulator = FmMonoDemodulator()
        val pcm = ShortArray(4800)
        val result = mutableListOf<Int>()
        for (start in iq.indices step chunks) {
            val block = iq.copyOfRange(start, minOf(iq.size, start + chunks))
            val count = demodulator.process(block, block.size, pcm)
            for (i in 0 until count) result.add(pcm[i].toInt())
        }
        return result
    }

    // Independent projection onto the expected 48 kHz tone, insensitive to filter delay.
    private fun level(samples: List<Int>, hz: Int): Double {
        val tail = samples.takeLast(2400)
        var real = 0.0
        var imag = 0.0
        for ((n, v) in tail.withIndex()) {
            val phase = 2 * PI * hz * n / 48_000
            real += v * cos(phase)
            imag += v * sin(phase)
        }
        return 2 * hypot(real, imag) / tail.size
    }

    @Test fun centeredFmRecoversOneKhzAndDeemphasizesHigherAudioBeforeDecimation() {
        val tone = decode(carrier(1000))
        assertEquals(4800, tone.size)
        assertEquals(32767 * 0.4 / sqrt(1 + (2 * PI * 1000 * 50e-6).pow(2)), level(tone, 1000), 260.0)
        assertTrue(level(tone, 8000) < 50)
        val high = decode(carrier(10000))
        assertEquals(32767 * 0.4 / sqrt(1 + (2 * PI * 10000 * 50e-6).pow(2)), level(high, 10000), 160.0)
        assertTrue("57 kHz must not alias into the mono audio", level(decode(carrier(57000)), 9000) < 45)
    }

    @Test fun weakCarrierAndOddUsbBoundariesPreserveThePcmStream() {
        val weak = carrier(1000, 4.0)
        val whole = decode(weak)
        assertEquals(whole, decode(weak, 247))
        assertTrue(level(whole, 1000) in 11_500.0..13_500.0)
        assertTrue(decode(ByteArray(48000) { 128.toByte() }).all { it == 0 })
    }
}
