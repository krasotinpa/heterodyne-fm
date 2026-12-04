package fm.heterodyne.app.audio

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import fm.heterodyne.app.DiagnosticLog

class FmPcmSourceTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun monoPlaybackOpensOneChannelAndPrefillsExactlyHalfASecondWithoutUsbAudio() {
        val input = Input()
        val output = java.io.ByteArrayOutputStream()
        var playedAt = -1
        val sink = object : AudioSink {
            override fun open(channels: Int) { assertEquals(1, channels) }
            override fun write(bytes: ByteArray, offset: Int, length: Int) = output.write(bytes, offset, length)
            override fun play() { playedAt = output.size() }
            override fun release() {}
            override fun underruns() = 0
            override fun setVolume(volume: Float) {}
        }
        val playback = AudioPlayback({ true }, FmPcmSource(input), sink, null, DiagnosticLog(temporary.newFolder()))
        assertTrue(playback.play())
        val iq = ByteArray(240_000) { (it * 37).toByte() }
        val expected = ShortArray(24_000)
        assertEquals(expected.size, FmMonoDemodulator().process(iq, iq.size, expected))
        input.deliver(iq, iq.size)
        repeat(20) { playback.receive() }
        assertEquals(48_000, playedAt)
        val samples = java.nio.ByteBuffer.wrap(output.toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        assertArrayEquals(expected, ShortArray(samples.remaining()).also { samples.get(it) })
        assertEquals(AudioState.Playing, playback.snapshot.state)
        assertTrue(playback.stop())
        assertEquals(1, input.stops)
    }

    private class Input : FmIqInput {
        lateinit var deliver: (ByteArray, Int) -> Unit
        lateinit var fail: () -> Unit
        var stops = 0
        override fun startIq(sampleRate: Int, samples: (ByteArray, Int) -> Unit, failed: () -> Unit) {
            assertEquals(240_000, sampleRate)
            deliver = samples
            fail = failed
        }
        override fun stopIq() { stops++ }
    }

    @Test fun readerAndProducerCarryWholeFramesAcrossRingWraps() {
        val input = Input()
        val source = FmPcmSource(input, capacityFrames = 11)
        val chunks = List(64) { block -> ByteArray(71) { i -> (i * 37 + block * 19).toByte() } }
        val reference = FmMonoDemodulator()
        val expected = ShortArray(8)
        val ready = java.util.concurrent.Semaphore(0)
        val consumed = java.util.concurrent.Semaphore(0)
        source.open()
        val producer = Thread {
            for (block in chunks) {
                input.deliver(block, block.size)
                ready.release()
                if (!consumed.tryAcquire(2, java.util.concurrent.TimeUnit.SECONDS)) return@Thread
            }
        }
        producer.start()
        try {
            val bytes = ByteArray(17)
            for (block in chunks) {
                assertTrue(ready.tryAcquire(2, java.util.concurrent.TimeUnit.SECONDS))
                val count = reference.process(block, block.size, expected)
                assertEquals(2 * count, source.read(bytes))
                val pcm = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                assertArrayEquals(expected.copyOf(count), ShortArray(count).also { pcm.get(it) })
                consumed.release()
            }
        } finally {
            consumed.release()
            producer.join(2500)
            source.close()
        }
        assertFalse(producer.isAlive)
    }

    @Test fun overflowPreservesUnreadFramesAndAClosedStreamCannotFeedTheNextRun() {
        val input = Input()
        val source = FmPcmSource(input, capacityFrames = 7)
        val iq = ByteArray(900) { (it * 53).toByte() }
        val expected = ShortArray(90)
        assertEquals(90, FmMonoDemodulator().process(iq, iq.size, expected))
        source.open()
        val old = input.deliver
        input.deliver(iq, iq.size)
        val bytes = ByteArray(11)
        fun read(): List<Int> {
            val size = source.read(bytes)
            return (0 until size step 2).map { ((bytes[it].toInt() and 255) or (bytes[it + 1].toInt() shl 8)) }
        }
        assertEquals(expected.take(7).map { it.toInt() }, read() + read())
        val wrap = ByteArray(50) { (it * 31).toByte() }
        input.deliver(wrap, wrap.size)
        assertEquals(5, read().size)
        input.deliver(iq, iq.size)
        source.close()
        assertEquals(1, input.stops)
        source.open()
        old(iq, iq.size)
        assertEquals(0, source.read(bytes))
        val zeros = ByteArray(70) { 128.toByte() }
        input.deliver(zeros, zeros.size)
        assertEquals(List(7) { 0 }, read() + read())
        input.fail()
        assertTrue(source.read(bytes) < 0)
        source.close()
        assertEquals(2, input.stops)
    }
}
