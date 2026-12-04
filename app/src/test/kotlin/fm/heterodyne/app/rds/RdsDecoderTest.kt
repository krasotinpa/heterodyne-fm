package fm.heterodyne.app.rds

import fm.heterodyne.app.audio.FmMonoDemodulator
import fm.heterodyne.app.audio.FmPcmSource
import fm.heterodyne.app.audio.TunedFmIqInput
import java.util.zip.GZIPInputStream
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class RdsDecoderTest {
    // Independent transmitter: polynomial division using a feedback register, then the format's offset word.
    private fun transmit(value: Int, offset: Int): Int {
        var remainder = 0
        for (i in 15 downTo 0) {
            val feedback = (remainder ushr 9) xor (value ushr i)
            remainder = (remainder shl 1) and 1023
            if (feedback and 1 != 0) remainder = remainder xor 0x1b9
        }
        return (value shl 10) or (remainder xor offset)
    }

    @Test fun lockNeedsFourCleanOffsetsThenSingleBitCorrectionPreservesValidTextBlocks() {
        val groups = mutableListOf<List<Int?>>()
        val blocks = RdsBlocks { a, b, c, d, _ -> groups.add(listOf(a, b, c, d)) }
        fun send(pi: Int, b: Int, c: Int, d: Int, badC: Int = 0, badD: Int = 0, badA: Int = 0) {
            val group = listOf(transmit(pi, 0xfc) xor badA, transmit(b, 0x198),
                transmit(c, if (b and 0x800 != 0) 0x350 else 0x168) xor badC, transmit(d, 0x1b4) xor badD)
            for (word in group) for (i in 25 downTo 0) blocks.bit((word ushr i) and 1)
        }
        repeat(200) { blocks.bit(0) }
        send(0x6201, 0x21d6, 0x2020, 0x2020, badC = 1)
        assertTrue(groups.isEmpty())
        send(0x6201, 0x01df, 0x0a14, 0x5349)
        send(0x6201, 0x2800, 0x6201, 0x4869, badD = 1 shl 19)
        send(0x6201, 0x2001, 0x3030, 0x0d20, badC = 3 shl 12)
        assertEquals(listOf(0x6201, 0x01df, 0x0a14, 0x5349), groups[0])
        assertEquals(listOf(0x6201, 0x2800, 0x6201, 0x4869), groups[1])
        assertEquals(listOf(0x6201, 0x2001, null, 0x0d20), groups[2])
        send(0x6201, 0x0800, 0x6201, 0x5954, badA = 3 shl 12)
        assertEquals(listOf(null, 0x0800, 0x6201, 0x5954), groups.last())
        send(0x6201, 0x01df, 0x0a14, 0x5349)
        send(0x6201, 0x0800, 0x1234, 0x5954)
        assertEquals(listOf(null, null, null, null), groups.last())
    }

    @Test fun recordedSubcarrierDemodulatesToYleYksiThroughTheFmIqPath() {
        val decoder = RdsDecoder()
        val fm = FmMonoDemodulator(decoder)
        val iq = recordedYksiIq()
        val pcm = ShortArray(100)
        for (n in iq.indices step 991) {
            val block = iq.copyOfRange(n, minOf(iq.size, n+991))
            fm.process(block, block.size, pcm)
        }
        val readout = decoder.readout()
        assertEquals(0x6201, readout.pi)
        assertEquals("YLE YKSI", readout.ps)
        assertNull(readout.rt)
        assertEquals(7, readout.accepted)
        assertEquals(8, readout.possible)
    }

    @Test fun receiverRejectsDelayedIqAcrossRetunesAndClearsFieldsOnRestart() {
        val input = object : TunedFmIqInput {
            override var tuningEpoch = 1L
            lateinit var deliver: (Long, ByteArray, Int) -> Unit
            override fun startTunedIq(sampleRate: Int, samples: (Long, ByteArray, Int) -> Unit, failed: () -> Unit) { deliver = samples }
            override fun stopIq() {}
        }
        val source = FmPcmSource(input)
        val iq = recordedYksiIq()
        source.open()
        val old = input.deliver
        old(1, iq, iq.size)
        assertEquals("YLE YKSI", source.rds?.ps)
        input.tuningEpoch = 2
        assertNull(source.rds?.pi)
        old(1, iq, iq.size)
        assertNull(source.rds?.pi)
        old(2, iq, iq.size)
        assertEquals(7, source.rds?.accepted)
        source.close()
        assertNull(source.rds)
        source.open()
        old(2, iq, iq.size)
        assertNull(source.rds?.pi)
        source.close()
    }

    @Test fun completeFieldsExpireAtThirtySecondsEvenWhenIqStops() {
        var millis = 100_123L
        val decoder = RdsDecoder { millis }
        val fm = FmMonoDemodulator(decoder)
        val iq = recordedYksiIq()
        fm.process(iq, iq.size, ShortArray(iq.size / 10))
        millis += 29_999
        assertEquals("YLE YKSI", decoder.readout().display?.ps)
        millis++
        assertNull(decoder.readout().display)
        assertEquals(7, decoder.readout().accepted)
    }

    @Test fun diagnosticWindowExpiresGroupsAndInputEvenWhenNewBlocksStop() {
        var seconds = 100L
        val decoder = RdsDecoder { seconds * 1000 }
        val fm = FmMonoDemodulator(decoder)
        val iq = recordedYksiIq()
        fm.process(iq, iq.size, ShortArray(iq.size / 10))
        assertEquals(7, decoder.readout().accepted)
        seconds += 59
        assertEquals(8, decoder.readout().possible)
        seconds++
        assertEquals(0, decoder.readout().accepted)
        assertEquals(0, decoder.readout().possible)
    }
    @Test fun noiseCannotRefreshTheLastCompleteNameOrSupplyNewText() {
        val decoder = RdsDecoder()
        val iq = recordedYksiIq()
        FmMonoDemodulator(decoder).process(iq, iq.size, ShortArray(iq.size / 10))
        assertEquals("YLE YKSI", decoder.readout().ps)
        val lastGood = decoder.readout().display
        val random = java.util.Random(161)
        repeat(240000) { decoder.sample(random.nextDouble() - 0.5) }
        decoder.publishBlock()
        val after = decoder.readout()
        // Even a checked PI in a damaged group can revoke the old programme; noise cannot renew it.
        after.display?.let { assertEquals(lastGood, it) }
        assertNull(after.ps)
        assertNull(after.pi)
        assertNull(after.rt)
        assertEquals(7, after.accepted)
        assertTrue(after.possible > 8)
    }
}

internal fun recordedYksiIq(): ByteArray {
    val signal = GZIPInputStream(RdsDecoderTest::class.java.getResourceAsStream("/rds/yksi-rds-s8.gz")!!).use { it.readBytes() }
    val iq = ByteArray(signal.size * 2)
    var phase = 0.0
    for (n in signal.indices) {
        phase += 2 * PI * 4000 / 240000 * signal[n] / 120.0
        iq[2*n] = (127.5 + 110*cos(phase)).roundToInt().toByte()
        iq[2*n+1] = (127.5 + 110*sin(phase)).roundToInt().toByte()
    }
    return iq
}
