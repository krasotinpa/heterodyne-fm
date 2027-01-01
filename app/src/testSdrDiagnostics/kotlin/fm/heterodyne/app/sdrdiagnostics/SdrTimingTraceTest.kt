package fm.heterodyne.app.sdrdiagnostics

import fm.heterodyne.app.DiagnosticLog
import fm.heterodyne.app.audio.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [30])
class SdrTimingTraceTest {
    @Test fun iqStopRetryDuringExportCannotChangeTheCapturedPrefix() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            lateinit var trace: SdrAudioTrace
            // Complete the delayed read and stop retry at the first disk operation.
            val output = object : File(dir, "traces") {
                override fun mkdirs(): Boolean {
                    trace.iq("usb_read", 4L, 15L, 0L, 0L, 16_384L)
                    trace.finalPcm = FmPcmDiagnostics(0, 0, 0, 0, 0, 0)
                    return super.mkdirs()
                }
            }
            trace = SdrAudioTrace(output, SdrAudioMode.A, StationStart(1L, 2L))
            trace.recordFailure(IllegalStateException("IQ stop timeout"))
            val prefix = trace.save(14L, AudioState.Failed).readText()
            assertTrue(prefix, "iq_rows=0" in prefix)
            assertFalse(prefix, "timing " in prefix)
            assertTrue(prefix, "pcm_produced=null" in prefix)
            val afterRetry = trace.save(14L, AudioState.Failed).readText()
            assertTrue(afterRetry, "usb_read,4,15,0,0,16384" in afterRetry)
            assertTrue(afterRetry, "first_iq ns=15 " in afterRetry)
        } finally { dir.deleteRecursively() }
    }

    @Test fun iqStopTimeoutKeepsTraceRowsWithoutReadingTheLiveStartupSummary() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val trace = SdrAudioTrace(dir, SdrAudioMode.A, StationStart(1L, 2L))
            trace.iq("usb_read", 4L, 5L, 0L, 0L, 16_384L)
            trace.recordFailure(IllegalStateException("IQ stop timeout"))
            val report = trace.save(14L, AudioState.Failed).readText()
            assertTrue(report, "failure=IQ stop timeout" in report)
            assertTrue(report, "usb_read,4,5,0,0,16384" in report)
            assertFalse(report, "timing " in report)
        } finally { dir.deleteRecursively() }
    }

    @Test fun exportIncludesOnlyTheFirstLivePositionAndKeepsTheOriginalCounters() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val session = StationStart(1L, 2L) { 3L }
            val trace = SdrAudioTrace(dir, SdrAudioMode.A, session)
            trace.iq("usb_read", 4L, 5L, 0L, 0L, 16_384L)
            trace.iq("publish", 6L, 7L, 1_638L)
            trace.audio("write", 8L, 9L, 100L, 200L, 23_900L)
            session.play()
            trace.position(null, 10L, 11L, 0L)
            trace.closeReadWindow()
            trace.position(null, 12L, 13L, 480L)
            val report = trace.save(14L, AudioState.Stopped).readText()
            assertTrue(report, "first_iq ns=5 " in report)
            assertTrue(report, "first_pcm ns=7 " in report)
            assertTrue(report, "prefill ns=9 " in report)
            assertTrue(report, "first_position ns=null" in report)
            assertTrue(report, "write,8,9,100,200,23900" in report)
            assertTrue(report, "lost_audio_rows=0 lost_iq_rows=0" in report)
        } finally { dir.deleteRecursively() }
    }

    @Test fun stationOutputReportsFocusAndPlayOnlyAfterPrefill() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val session = StationStart(1L, 2L)
        val sink = AudioTrackSink()
        val source = object : AudioSource {
            override val channels = 1
            override fun open() = Unit
            override fun read(out: ByteArray) = out.size
            override fun badPackets() = 0L
            override fun close() = Unit
        }
        val log = DiagnosticLog(dir)
        val focus = AudioFocusController(object : AudioFocusManager {
            override fun request(listener: (AudioFocusChange) -> Unit) = true
            override fun abandon() = Unit
        }, sink, log)
        val playback = AudioPlayback({ true }, source, sink, null, log, focus)
        playback.diagnosticTrace = { SdrAudioTrace(dir, SdrAudioMode.A, session) }
        try {
            assertTrue(playback.play())
            assertTrue("focus_granted" in session.report())
            repeat(19) { playback.receive() }
            assertTrue("play_call ns=null" in session.report())
            assertNull(session.secondsLeft)
            playback.receive()
            assertEquals(AudioState.Playing, playback.snapshot.state)
            assertFalse("play_call ns=null" in session.report())
            assertEquals(70, session.secondsLeft)
        } finally {
            playback.stop()
            dir.deleteRecursively()
        }
    }

    @Test fun focusReclaimRecordsBothDecisionsAndDoesNotLeakIntoTheNextSession() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            var granted = false
            val focus = AudioFocusController(object : AudioFocusManager {
                override fun request(listener: (AudioFocusChange) -> Unit) = granted
                override fun abandon() = Unit
            }, AudioTrackSink(), DiagnosticLog(dir))
            for (initial in listOf(false, true)) {
                var clock = 2_000_000L
                val session = StationStart(1_000_000L, 1_500_000L) { clock }
                granted = initial
                focus.start(session)
                clock = 5_000_000L
                granted = !initial
                focus.reclaim()
                focus.stop()
                focus.start()
                focus.stop()
                val first = if (initial) "granted" else "denied"
                val next = if (initial) "denied" else "granted"
                assertEquals(listOf(
                    "timing focus_$first ns=2000000 from_start_ms=1.0",
                    "timing focus_$next ns=5000000 from_start_ms=4.0",
                ), session.report().lines().filter { it.startsWith("timing focus_") })
            }
        } finally { dir.deleteRecursively() }
    }
}
