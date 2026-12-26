package fm.heterodyne.app.test

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fm.heterodyne.app.Journal
import fm.heterodyne.app.audio.AudioGapProbe
import fm.heterodyne.app.audio.AudioPlayback
import fm.heterodyne.app.audio.AudioSink
import fm.heterodyne.app.audio.AudioState
import fm.heterodyne.app.audio.AudioTrackSink
import fm.heterodyne.app.audio.AudioWriteTiming
import fm.heterodyne.app.audio.AudioWriteStopped
import fm.heterodyne.app.audio.FmPcmDiagnostics
import fm.heterodyne.app.audio.FmPcmSource
import fm.heterodyne.app.audio.TunedFmIqInput
import fm.heterodyne.app.preflight.SyntheticPcmSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.locks.LockSupport
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class SdrWriteTimingTest {
    private enum class Mode { A, B, C, MODULE }
    private data class PcmDrop(val atNs: Long, val block: Long, val frames: Int)
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun note(text: String) = instrumentation.sendStatus(0, Bundle().apply {
        putString("stream", "$text\n")
    })

    @Test fun pcmFrameUsesIqBlockContainingItsLastPair() {
        val input = FixtureIq(5)
        assertEquals(0, input.blockIndexFor(1))
        assertEquals(0, input.blockIndexFor(1638))
        assertEquals(1, input.blockIndexFor(1639))
        assertEquals(4, input.blockIndexFor(8192))
        assertEquals(5, input.blockIndexFor(8193))
    }

    @Test fun compareWrites() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Explicit experiment parameters required", args.containsKey("writeMode"))
        val mode = Mode.valueOf(requireNotNull(args.getString("writeMode")))
        val seconds = requireNotNull(args.getString("seconds")).toInt()
        require(seconds in listOf(5, 70, 1800, 1802))
        val sdr = mode != Mode.MODULE
        val input = FixtureIq(seconds)
        val diagnostic = args.getString("diagnosticGaps") == "true"
        require(!diagnostic || mode == Mode.A)
        val probe = if (diagnostic) AudioGapProbe(4096, Debug::threadCpuTimeNanos) else null
        val drops = mutableListOf<PcmDrop>()
        val onDrop: ((Long, Int) -> Unit)? = if (diagnostic) {
            { block, frames -> drops.add(PcmDrop(System.nanoTime(), block, frames)) }
        } else null
        var pcmAtRelease: FmPcmDiagnostics? = null
        val pcm = FmPcmSource(input, onDrop = onDrop, onClosed = { pcmAtRelease = it })
        val source = if (sdr) pcm else SyntheticPcmSource()
        val alternate = if (mode == Mode.B || mode == Mode.C) ExperimentalTrack(mode) else null
        val journal = RunJournal()
        val start = System.nanoTime()
        val clockAtStart = if (diagnostic) clockSync("start", start) else null
        val sink = TimedSink(alternate ?: AudioTrackSink(), start)
        var audioCpuNs = -1L
        val playback = AudioPlayback({ true }, source, sink, null, journal, threadFactory = { task ->
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                val before = Debug.threadCpuTimeNanos()
                task.run()
                val after = Debug.threadCpuTimeNanos()
                if (before >= 0 && after >= before) audioCpuNs = after - before
            }, "Fixture audio")
        })
        playback.gapProbe = probe
        assertTrue(playback.play())
        var stopped: Boolean
        var stateAtStop: AudioState
        var wallNs: Long
        var stopSinceStartUs: Long
        val underrunAt = mutableListOf<Pair<Long, Int>>()
        try {
            // The input worker marks the start of the IQ delivery schedule, including startup.
            while (sdr && input.originNs == 0L && System.nanoTime() - start < 2_000_000_000L) {
                SystemClock.sleep(2)
            }
            val origin = if (sdr) input.originNs else start
            check(origin > 0) { "IQ did not start" }
            val deadline = origin + seconds * 1_000_000_000L
            var lastUnderruns = 0
            while (System.nanoTime() < deadline && playback.snapshot.state != AudioState.Failed) {
                playback.receive()
                val current = playback.snapshot.underruns
                if (current != lastUnderruns) {
                    underrunAt += (System.nanoTime() - origin) / 1_000_000 to current
                    lastUnderruns = current
                }
                val remaining = deadline - System.nanoTime()
                if (remaining > 0) LockSupport.parkNanos(minOf(remaining, 10_000_000L))
            }
        } finally {
            val stopNs = System.nanoTime()
            wallNs = stopNs - if (sdr && input.originNs > 0) input.originNs else start
            stopSinceStartUs = (stopNs - start) / 1_000
            stateAtStop = playback.snapshot.state
            val pcmAtStop = pcm.diagnostics()
            stopped = playback.stop()
            val counters = playback.snapshot
            journal.events.forEach(::note)
            underrunAt.forEach { note("UNDERRUN elapsedMs=${it.first} count=${it.second}") }
            val session = "mode=$mode seconds=$seconds elapsedMs=${wallNs / 1_000_000} " +
                "stateAtStop=$stateAtStop terminal=${counters.state} stopped=$stopped"
            if (stopped) {
                if (probe != null) {
                    note(checkNotNull(clockAtStart))
                    note(clockSync("afterStop", start))
                    reportGaps(probe, input, start)
                    for (drop in drops) {
                        note("PCM_DROP atUs=${(drop.atNs - start) / 1_000} " +
                            "iqBlock=${drop.block} frames=${drop.frames} beforeStop=${drop.atNs <= stopNs}")
                    }
                }
                val finalPcm = pcmAtRelease
                val latencies = if (sdr && finalPcm?.dropped == 0L) sink.latencies(input) else emptyList()
                sink.samples.forEach { note("HEAD elapsedUs=${(it.first - start) / 1_000} frames=${it.second}") }
                note("SUMMARY $session " +
                    "iqOriginUs=${(input.originNs - start).div(1000).takeIf { sdr }} playCalledUs=${sink.playCalledUs} " +
                    "bytes=${counters.bytes} maxGapMs=${counters.maxReadGapMs} longPauses=${counters.longPauses} " +
                    "minTrack=${counters.minBufferedFrames} underruns=${counters.underruns} " +
                    "underrunsAtRelease=${sink.underrunsAtRelease} " +
                    "pcmQueuedAtStop=${pcmAtStop?.queued} pcmQueuedAtRelease=${finalPcm?.queued} " +
                    "pcmDroppedAtStop=${pcmAtStop?.dropped} pcmDropped=${finalPcm?.dropped} " +
                    "iqBlocks=${finalPcm?.iqBlocks} iqBytes=${finalPcm?.iqBytes} expectedIqBlocks=${input.blockCount.takeIf { sdr }} " +
                    "iqFailure=${input.failure} audioCpuUs=${audioCpuNs.takeIf { it >= 0 }?.div(1000)} " +
                    "firstHeadUs=${sink.firstHeadUs} maxWriteUs=${sink.maxWriteUs} writeTotalUs=${sink.writeTotalNs / 1000} " +
                    "waitTotalUs=${alternate?.waitNs?.div(1000) ?: sink.waitUs} " +
                    "shortWrites=${alternate?.shortWrites ?: sink.shortWrites} " +
                    "zeroWrites=${alternate?.zeroWrites ?: sink.zeroWrites} acceptedAtRelease=${sink.written} " +
                    "pendingWriteAtStop=${sink.pendingWriteAtStop} " +
                    "playToStopUs=${sink.playCalledUs?.let { stopSinceStartUs - it }} " +
                    "firstHeadToStopUs=${sink.firstHeadUs?.let { stopSinceStartUs - it }} " +
                    "latencyCount=${latencies.size} latencyMinUs=${latencies.firstOrNull()} " +
                    "latencyMedianUs=${latencies.getOrNull(latencies.size / 2)} latencyMaxUs=${latencies.lastOrNull()}")
            } else note("STOP_TIMEOUT $session")
        }
        assertTrue("Playback stop did not join the audio thread", stopped)
        assertEquals(AudioState.Playing, stateAtStop)
        assertEquals(AudioState.Stopped, playback.snapshot.state)
        assertTrue("Full scheduled duration was not reached", wallNs >= seconds * 1_000_000_000L)
        if (seconds == 1802) {
            val play = checkNotNull(sink.playCalledUs)
            val firstHead = checkNotNull(sink.firstHeadUs)
            assertTrue("30 minutes after play()", stopSinceStartUs - play >= 1_800_000_000L)
            assertTrue("30 minutes after the first playback position", stopSinceStartUs - firstHead >= 1_800_000_000L)
        }
        val finalPcm = pcmAtRelease
        if (sdr) {
            val terminalPcm = checkNotNull(finalPcm)
            assertEquals(null, input.failure)
            assertEquals(input.blockCount.toLong(), terminalPcm.iqBlocks)
            // The fixture produces one PCM frame per five complex samples (ten IQ bytes).
            val produced = terminalPcm.iqBytes / 10
            assertEquals("PCM accepted, queued, pending and dropped after both workers finish", produced,
                sink.written + terminalPcm.queued + sink.pendingWriteAtStop + terminalPcm.dropped)
        }
        if (probe != null) {
            assertEquals("Each PCM drop is recorded",
                checkNotNull(finalPcm).dropped, drops.sumOf { it.frames.toLong() })
            assertEquals("Gap diagnostics reconcile with the budget counter",
                playback.snapshot.longPauses, probe.records.size + probe.overflow)
            assertTrue("Gap phases cover the whole interval",
                probe.records.all { gap -> gap.wallNs.sum() == gap.endNs - gap.startNs })
        }
        if (args.getString("enforceBudget") == "true") {
            val counters = playback.snapshot
            assertTrue("ADR 0004: maxGapMs=${counters.maxReadGapMs}, pauses=${counters.longPauses}",
                counters.maxReadGapMs <= 100 && counters.longPauses == 0)
            if (sdr) assertEquals("SDR6 lost PCM before output release", 0L, finalPcm?.dropped)
            assertEquals("Underruns in Playing and at output release", counters.underruns, sink.underrunsAtRelease)
            assertEquals("All underruns must be observed", counters.underruns, underrunAt.lastOrNull()?.second ?: 0)
            underrunAt.forEachIndexed { index, (elapsedMs, count) ->
                assertEquals("Several underruns in one observation", index + 1, count)
                if (index > 0) {
                    assertTrue("More than one underrun in ten minutes",
                        elapsedMs - underrunAt[index - 1].first > 600_000L)
                }
            }
        }
    }

    private fun clockSync(label: String, origin: Long): String {
        val before = System.nanoTime()
        val utc = System.currentTimeMillis()
        val after = System.nanoTime()
        return "CLOCK point=$label epochMs=$utc lowerUs=${(before - origin) / 1_000} upperUs=${(after - origin) / 1_000}"
    }

    private fun reportGaps(probe: AudioGapProbe, input: FixtureIq, origin: Long) {
        note("GAP_CAPTURE saved=${probe.records.size} overflow=${probe.overflow}")
        for (gap in probe.records) {
            val phases = AudioGapProbe.Phase.entries.joinToString(" ") { phase ->
                val wall = gap.wallNs[phase.ordinal] / 1_000
                val cpu = gap.cpuNs[phase.ordinal].takeIf { it >= 0 }?.div(1_000)
                "${phase.name}=$wall/${cpu ?: "NA"}"
            }
            note("GAP startUs=${(gap.startNs - origin) / 1_000} endUs=${(gap.endNs - origin) / 1_000} " +
                "totalNs=${gap.endNs - gap.startNs} $phases " +
                "pcmQueued=${gap.pcm?.queued} pcmDropped=${gap.pcm?.dropped} " +
                "writeWaitUs=${gap.write?.waitUs} maxWriteCallUs=${gap.write?.maxCallUs} " +
                input.cadence(gap.startNs, gap.endNs, origin))
        }
    }

    private class RunJournal : Journal {
        val events = mutableListOf<String>()
        override fun tx(frame: ByteArray) = error("The audio fixture must not send commands")
        override fun rx(frame: ByteArray) = error("The audio fixture has no transport")
        override fun event(text: String) { events.add(text) }
    }

    private class FixtureIq(private val seconds: Int) : TunedFmIqInput {
        override val tuningEpoch = 1L
        private val data = ByteArray(16_384)
        private val complexSamples = data.size / 2
        val blockCount = seconds * 240_000 / complexSamples
        private val deliveryNs = LongArray(blockCount)
        @Volatile var originNs = 0L
            private set
        @Volatile var failure: String? = null
            private set
        private var worker: Thread? = null

        init {
            for (index in 0 until complexSamples) {
                val phase = 1.5 * sin(2 * PI * (index % 256) / 256)
                data[2 * index] = (127.5 + 100 * cos(phase)).roundToInt().toByte()
                data[2 * index + 1] = (127.5 + 100 * sin(phase)).roundToInt().toByte()
            }
        }

        override fun startTunedIq(sampleRate: Int, samples: (Long, ByteArray, Int) -> Unit, failed: () -> Unit) {
            check(sampleRate == 240_000 && worker == null)
            worker = Thread({
                originNs = System.nanoTime()
                val deadline = originNs + seconds * 1_000_000_000L
                for (index in deliveryNs.indices) {
                    val due = originNs + (index + 1L) * complexSamples * 1_000_000_000L / sampleRate
                    while (!Thread.currentThread().isInterrupted) {
                        val remaining = due - System.nanoTime()
                        if (remaining <= 0) break
                        LockSupport.parkNanos(remaining)
                    }
                    if (Thread.currentThread().isInterrupted) break
                    if (System.nanoTime() >= deadline) {
                        failure = "scheduled input missed stop boundary"
                        failed()
                        break
                    }
                    deliveryNs[index] = System.nanoTime()
                    samples(tuningEpoch, data, data.size)
                }
            }, "Fixture IQ").also { it.start() }
        }

        fun blockIndexFor(position: Long): Int = ((position * 10 - 1) / data.size).toInt()
        fun deliveryOf(position: Long): Long = deliveryNs.getOrElse(blockIndexFor(position)) { 0 }

        fun cadence(start: Long, end: Long, origin: Long): String {
            val count = deliveryNs.indexOfFirst { it == 0L }.takeIf { it >= 0 } ?: deliveryNs.size
            fun boundary(time: Long): Int {
                val index = deliveryNs.binarySearch(time, toIndex = count)
                return if (index < 0) -index - 1 else index
            }
            val first = boundary(start)
            val after = boundary(end)
            val beforeNs = deliveryNs.getOrNull(first - 1)
            val afterNs = deliveryNs.getOrNull(after)?.takeIf { it != 0L }
            var maxDeliveryGapNs = 0L
            for (index in maxOf(1, first)..minOf(after, count - 1)) {
                maxDeliveryGapNs = maxOf(maxDeliveryGapNs, deliveryNs[index] - deliveryNs[index - 1])
            }
            return "iqInGap=${after - first} iqBeforeUs=${beforeNs?.minus(origin)?.div(1_000)} " +
                "iqAfterUs=${afterNs?.minus(origin)?.div(1_000)} iqMaxDeliveryGapUs=${maxDeliveryGapNs / 1_000}"
        }

        override fun stopIq() {
            val running = worker ?: return
            running.interrupt()
            running.join(1_000)
            check(!running.isAlive)
            worker = null
        }
    }

    private class TimedSink(private val delegate: AudioSink, private val origin: Long) : AudioSink by delegate {
        private val androidTrack = delegate as? AudioTrackSink
        private var frameBytes = 2
        var written = 0L
            private set
        private var nextSample = origin
        var firstHeadUs: Long? = null
            private set
        var playCalledUs: Long? = null
            private set
        var maxWriteUs = 0L
            private set
        var writeTotalNs = 0L
            private set
        var waitUs = 0L
            private set
        var zeroWrites = 0L
            private set
        var shortWrites = 0L
            private set
        var underrunsAtRelease: Int? = null
            private set
        var pendingWriteAtStop = 0
            private set
        val samples = mutableListOf<Pair<Long, Long>>()

        override fun open(channels: Int) {
            frameBytes = channels * 2
            delegate.open(channels)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            val begin = System.nanoTime()
            try {
                delegate.write(bytes, offset, length)
            } catch (stopped: AudioWriteStopped) {
                written += stopped.acceptedBytes / frameBytes
                pendingWriteAtStop = (length - stopped.acceptedBytes) / frameBytes
                throw stopped
            }
            written += length / frameBytes
            val elapsed = System.nanoTime() - begin
            writeTotalNs += elapsed
            maxWriteUs = maxOf(maxWriteUs, elapsed / 1000)
            if (androidTrack != null) {
                waitUs += androidTrack.writeWaitUs
                zeroWrites += androidTrack.writeZeroWrites
                shortWrites += androidTrack.writeShortWrites
            }
        }

        override fun play() {
            playCalledUs = (System.nanoTime() - origin) / 1000
            delegate.play()
        }

        override fun bufferedFrames(): Long {
            val buffered = delegate.bufferedFrames()
            val head = written - buffered
            if (head > 0) {
                val now = System.nanoTime()
                if (firstHeadUs == null) firstHeadUs = (now - origin) / 1000
                if (now >= nextSample) {
                    samples += now to head
                    nextSample = now + 1_000_000_000L
                }
            }
            return buffered
        }

        override fun release() {
            try { underrunsAtRelease = delegate.underruns() } finally { delegate.release() }
        }

        fun latencies(input: FixtureIq): List<Long> = samples.mapNotNull { (now, head) ->
            val delivery = input.deliveryOf(head)
            if (delivery in 1..now) (now - delivery) / 1000 else null
        }.sorted()
    }

    /** Test-only writes, with the same format, stream and buffer as AudioTrackSink. */
    private class ExperimentalTrack(private val mode: Mode) : AudioSink {
        private lateinit var track: AudioTrack
        private var written = 0L
        private var timing: AudioWriteTiming? = null
        var waitNs = 0L
            private set
        var shortWrites = 0L
            private set
        var zeroWrites = 0L
            private set

        override fun open(channels: Int) {
            check(channels == 1)
            val mask = AudioFormat.CHANNEL_OUT_MONO
            val encoding = AudioFormat.ENCODING_PCM_16BIT
            val capacity = maxOf(AudioTrack.getMinBufferSize(48_000, mask, encoding), 96_000)
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(48_000)
                    .setEncoding(encoding).setChannelMask(mask).build())
                .setBufferSizeInBytes(capacity).setTransferMode(AudioTrack.MODE_STREAM).build()
            track.setVolume(1f)
        }

        override fun setVolume(volume: Float) { track.setVolume(volume) }
        override fun play() { track.play() }
        override fun bufferedFrames(): Long = (written - (track.playbackHeadPosition.toLong() and 0xffffffffL)).coerceAtLeast(0)
        override fun underruns() = track.underrunCount
        override fun lastWriteTiming() = timing
        override fun release() {
            try { track.stop() } finally { track.release() }
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            val start = System.nanoTime()
            val cpu = Debug.threadCpuTimeNanos()
            var sent = 0
            var calls = 0
            var maxCallNs = 0L
            while (sent < length) {
                val remaining = length - sent
                val request = if (mode == Mode.B) {
                    // A partial request must use the last free frames even before the head advances.
                    minOf(remaining / 2, (track.bufferSizeInFrames - bufferedFrames()).coerceAtLeast(0).toInt()) * 2
                } else remaining
                if (request == 0) {
                    waitForOutput(start)
                    continue
                }
                val begin = System.nanoTime()
                val result = track.write(bytes, offset + sent, request,
                    if (mode == Mode.C) AudioTrack.WRITE_NON_BLOCKING else AudioTrack.WRITE_BLOCKING)
                maxCallNs = maxOf(maxCallNs, System.nanoTime() - begin)
                calls++
                check(result in 0..request && result % 2 == 0) { "AudioTrack returned $result for $request bytes" }
                sent += result
                written += result / 2
                if (result == 0) zeroWrites++ else if (result < remaining) shortWrites++
                if (sent < length) waitForOutput(start)
            }
            val endCpu = Debug.threadCpuTimeNanos()
            timing = AudioWriteTiming(track.bufferSizeInFrames, length / 2, sent / 2, calls,
                maxCallNs / 1000, if (cpu >= 0 && endCpu >= cpu) (endCpu - cpu) / 1000 else -1)
        }

        private fun waitForOutput(start: Long) {
            val now = System.nanoTime()
            check(now - start < 2_000_000_000L) { "AudioTrack progress timeout" }
            LockSupport.parkNanos(5_000_000L)
            waitNs += System.nanoTime() - now
        }
    }
}
