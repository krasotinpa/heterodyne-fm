package fm.heterodyne.app.audio

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import fm.heterodyne.app.DiagnosticLog

class FmPcmSourceTest {
    @Test fun fifteenFullIqBlocksDrop576FramesOnlyWithoutAnInterveningRead() {
        val iq = ByteArray(16_384) { 128.toByte() }
        val out = ByteArray(48_000)
        for (readBetweenBlocks in listOf(false, true)) {
            lateinit var deliver: (Long, ByteArray, Int) -> Unit
            val input = object : TunedFmIqInput {
                override val tuningEpoch = 1L
                override fun startTunedIq(sampleRate: Int, samples: (Long, ByteArray, Int) -> Unit, failed: () -> Unit) {
                    assertEquals(240_000, sampleRate)
                    deliver = samples
                }
                override fun stopIq() = Unit
            }
            var elapsedNs = 0L
            val drops = mutableListOf<Triple<Long, Long, Int>>()
            val source = FmPcmSource(input, millis = { elapsedNs / 1_000_000 },
                onDrop = { block, frames -> drops.add(Triple(elapsedNs, block, frames)) })
            source.open()
            try {
                var readFrames = 0
                repeat(15) { block ->
                    // Schedule full 8,192-complex-sample transfers at 240 kHz.
                    elapsedNs = (block + 1L) * 8_192 * 1_000_000_000 / 240_000
                    deliver(input.tuningEpoch, iq, iq.size)
                    if (readBetweenBlocks && block == 13) readFrames = source.read(out) / 2
                }
                assertEquals(512_000_000L, elapsedNs)
                val diagnostics = checkNotNull(source.diagnostics())
                val expectedDrops = if (readBetweenBlocks) emptyList() else listOf(Triple(512_000_000L, 15L, 576))
                assertEquals(expectedDrops, drops)
                assertEquals(15L, diagnostics.iqBlocks)
                assertEquals(245_760L, diagnostics.iqBytes)
                assertEquals(if (readBetweenBlocks) 0L else 576L, diagnostics.dropped)
                assertEquals(if (readBetweenBlocks) 24_576 else 24_000, readFrames + source.read(out) / 2)
            } finally { source.close() }
        }
    }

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

    @Test fun writerReturnTimingWithFullSdrOutputAndReadyPcm() {
        for (writerReturnFrames in listOf(0, 24_000)) {
            val delayed = writerReturnFrames > 0
            val input = Input()
            var elapsedFrames = 0L
            fun nowNs() = elapsedFrames * 1_000_000_000 / AudioTest.RATE
            val drops = mutableListOf<Pair<Long, Int>>()
            val source = FmPcmSource(input, onDrop = { _, frames -> drops.add(nowNs() to frames) })
            val log = DiagnosticLog(temporary.newFolder())
            var onWait: (Int) -> Unit = {}
            val sink = object : AudioSink {
                private var buffered = 0L
                var requestedFrames = 0
                override fun setVolume(volume: Float) {}
                override fun open(channels: Int) { assertEquals(1, channels) }
                override fun play() {}
                override fun release() {}
                override fun bufferedFrames() = buffered
                override fun underruns() = 0
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    requestedFrames = length / 2
                    val framesNeeded = (buffered + requestedFrames - 48_000).coerceAtLeast(0)
                    if (framesNeeded > 0) {
                        // Model steady drain, with optional delay before the writer can return.
                        val waitFrames = maxOf(framesNeeded, writerReturnFrames.toLong())
                        check(waitFrames <= buffered)
                        val halfway = waitFrames / 2
                        elapsedFrames += halfway
                        buffered -= waitFrames
                        onWait(waitFrames.toInt())
                        elapsedFrames += waitFrames - halfway
                    }
                    buffered += requestedFrames
                }
            }
            fun produce(frames: Int) {
                val iq = ByteArray(frames * 10) { 128.toByte() }
                input.deliver(iq, iq.size)
            }
            val probe = AudioGapProbe(capacity = 2, cpuTime = { 0L })
            val playback = AudioPlayback({ true }, source, sink, null, log, nanoTime = ::nowNs)
            playback.gapProbe = probe
            assertTrue(playback.play())
            try {
                repeat(40) {
                    produce(1_200)
                    playback.receive()
                }
                assertEquals(AudioState.Playing, playback.snapshot.state)
                assertEquals(48_000L, sink.bufferedFrames())
                produce(2_448)
                var producedWhileWriting = 0
                onWait = { frames ->
                    producedWhileWriting = frames
                    produce(frames)
                }
                playback.receive()
                assertEquals(1_248, sink.requestedFrames)
                assertEquals(if (delayed) 24_000 else 1_248, producedWhileWriting)
                onWait = {}
                playback.receive()
                val queuedAfterWrite = sink.requestedFrames + source.read(ByteArray(48_000)) / 2
                assertEquals(if (delayed) 24_000 else 2_448, queuedAfterWrite)
                assertEquals(if (delayed) 1_200 else 0, 1_200 + producedWhileWriting - queuedAfterWrite)
                assertEquals(if (delayed) 500L else 26L, playback.snapshot.maxReadGapMs)
                assertEquals(if (delayed) 1 else 0, playback.snapshot.longPauses)
                assertEquals(0, playback.snapshot.underruns)
                if (delayed) {
                    val (dropAt, frames) = drops.single()
                    val gap = probe.records.single()
                    assertEquals(1_200, frames)
                    assertEquals("Drop occurs 250 ms into the write stall", 250_000_000L, dropAt - gap.startNs)
                    assertEquals(500_000_000L, gap.endNs - gap.startNs)
                    val event = log.readTail(32768).lineSequence().single { "audio pause:" in it }
                    assertTrue(event, "audio pause: 500 мс" in event)
                    assertTrue(event, "чтение=0 мкс, запись=500000 мкс, остаток=0 мкс" in event)
                    assertTrue(event, "перед записью=48000 кадров, underrun=0" in event)
                    assertTrue(event, "SDR6 trackAfter=25248" in event)
                    assertTrue(event, "pcmAfterRead=1200 pcmQueued=24000 pcmDropped=1200 iqBlocks=42 iqBytes=744480" in event)
                } else {
                    assertTrue(drops.isEmpty())
                    assertTrue(probe.records.isEmpty())
                }
            } finally { playback.stop() }
        }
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
        val closed = mutableListOf<Pair<Int, FmPcmDiagnostics>>()
        val source = FmPcmSource(input, capacityFrames = 7, onClosed = { closed.add(input.stops to it) })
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
        assertEquals(listOf(1 to FmPcmDiagnostics(0, 7, 166, 3, 1850)), closed)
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
        assertEquals(2 to FmPcmDiagnostics(0, 0, 0, 1, 70), closed.last())
    }
}
