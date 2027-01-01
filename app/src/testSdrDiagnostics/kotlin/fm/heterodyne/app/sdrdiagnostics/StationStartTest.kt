package fm.heterodyne.app.sdrdiagnostics

import fm.heterodyne.ui.contract.Admission
import fm.heterodyne.ui.contract.RadioAction
import fm.heterodyne.ui.contract.RejectReason
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StationStartTest {
    @Test fun comparisonCountsSeventySecondsFromFirstPositiveStationPosition() {
        val session = StationStart(10L, 20L) { 25L }
        session.position(null, 21L, 22L, 4000L)
        assertNull(session.secondsLeft)
        session.play()
        session.position(null, 30L, 31L, 0L)
        assertNull(session.secondsLeft)
        session.position(null, 40L, 50L, 480L)
        assertEquals(70, session.secondsLeft)
        session.position(null, 69_999_978_000L, 69_999_979_217L, 3_360_479L)
        assertEquals(1, session.secondsLeft)
        assertTrue("interval_complete ns=null" in session.report())
        session.position(null, 70_000_000_040L, 70_000_000_050L, 3_360_480L)
        assertEquals(0, session.secondsLeft)
        assertTrue("interval_complete ns=70000000050 " in session.report())
        session.position(null, 71_000_000_040L, 71_000_000_050L, 3_408_480L)
        assertEquals(0, session.secondsLeft)
        assertTrue("interval_complete ns=70000000050 " in session.report())
        assertNull(StationStart(null, 90L).secondsLeft)
    }

    @Test fun reportsFirstIqAndPcmFocusDecisionPrefillPlayAndFirstPositiveHead() {
        var now = 15_000_000L
        val session = StationStart(10_000_000L, 12_000_000L) { now }
        session.focus(true)
        session.input("usb_read", 17_000_000L, 0L, 0L)
        session.input("publish", 19_000_000L, 0L, 0L)
        session.input("usb_read", 20_000_000L, 1L, 1L)
        session.input("publish", 21_000_000L, 1638L, 1638L)
        session.written(24_000_000L, 23_999L)
        session.written(26_000_000L, 24_001L)
        now = 27_000_000L
        session.play()
        session.position(null, 30_000_000L, 31_000_000L, 0L)
        session.position(null, 40_000_000L, 41_500_000L, 480L)
        session.position(null, 69_000_000L, 70_000_000L, 960L)
        val report = session.report()
        for (row in listOf(
            "start ns=10000000 from_start_ms=0.0",
            "receiver_ready ns=12000000 from_start_ms=2.0",
            "focus_granted ns=15000000 from_start_ms=5.0",
            "first_iq ns=17000000 from_start_ms=7.0",
            "first_pcm ns=21000000 from_start_ms=11.0",
            "prefill ns=26000000 from_start_ms=16.0",
            "play_call ns=27000000 from_start_ms=17.0",
            "first_position ns=41500000 from_start_ms=31.5",
            "first_frame=480 observation_window_ns=11500000",
            "system_frame=null",
        )) assertTrue(report, row in report)
    }

    @Test fun noPressOrDeniedFocusNeverBecomesAnObservedSuccessfulStart() {
        val session = StationStart(null, 15L)
        session.focus(false)
        val report = session.report()
        assertTrue(report, "start ns=null from_start_ms=null" in report)
        assertTrue(report, "focus_denied" in report)
        assertTrue(report, "first_position ns=null" in report)
        assertTrue(report, "first_pcm ns=null" in report)
        assertFalse(report, "focus_granted" in report)
    }

    @Test fun projectsTheSystemFrameToTheFirstObservedFrameOnlyWhenAvailable() {
        val session = StationStart(1L, 2L) { 3L }
        session.play()
        session.position(null, 10_000_000L, 12_000_000L, 480L)
        session.systemTimestamp(0L, 19_000_000L)
        assertTrue("system_frame=null" in session.report())
        session.systemTimestamp(960L, 21_000_000L)
        session.systemTimestamp(1920L, 42_000_000L)
        val report = session.report()
        assertTrue(report, "system_frame=960 system_ns=21000000" in report)
        assertTrue(report, "first_frame_estimate_ns=11000000 observation_minus_estimate_ms=1.0" in report)
    }

    @Test fun onlyAnAcceptedManualSdrStartIsConsumedByOneStationSession() = runBlocking {
        var clock = 1L
        val starts = StartRequests { clock++ }
        val denied = Admission.Rejected(RejectReason.NotConnected)
        assertEquals(denied, starts.dispatch(RadioAction.Start, true) { denied })
        assertNull(starts.take())
        starts.dispatch(RadioAction.Start, false) { Admission.Accepted }
        assertNull(starts.take())
        starts.dispatch(RadioAction.Start, true) { Admission.Accepted }
        starts.dispatch(RadioAction.Stop, true) { Admission.Accepted }
        assertNull(starts.take())
        starts.dispatch(RadioAction.Start, true) { Admission.Accepted }
        starts.dispatch(RadioAction.TuneFrequency(90_200), true) { Admission.Accepted }
        assertNull(starts.take())
        clock = 9L
        starts.dispatch(RadioAction.Start, true) {
            assertEquals(RadioAction.Start, it)
            clock = 100L
            assertEquals(9L, starts.take())
            assertNull(starts.take())
            Admission.Accepted
        }
        assertNull(starts.take())
    }
}
