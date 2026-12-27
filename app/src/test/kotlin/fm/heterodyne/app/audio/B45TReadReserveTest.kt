package fm.heterodyne.app.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class B45TReadReserveTest {
    private val lastRead = 100_000_000L
    private val now = 120_000_000L
    private val deadline = 145_000_000L

    @Test fun reserveRequiresMovingHeadAndBothBufferThresholds() {
        assertEquals(deadline, b45tReadDue(now, lastRead, 1, true) { 24_000L })
        assertEquals(deadline, b45tReadDue(now, lastRead, 6_240, true) { 24_000L })
        assertEquals(now, b45tReadDue(now, lastRead, 6_241, true) { 24_000L })
        assertEquals(now, b45tReadDue(now, lastRead, 6_240, true) { 24_001L })
        assertEquals(now, b45tReadDue(now, lastRead, 6_240, false) { error("No head movement") })
        assertEquals(now, b45tReadDue(now, lastRead, 0, true) { error("Empty ring") })
    }

    @Test fun pressureAndExpiredDeadlineBypassWaiting() {
        assertEquals(now, b45tReadDue(now, lastRead, 22_361, true) { error("Ring at pressure limit") })
        assertEquals(deadline, b45tReadDue(deadline, lastRead, 100, true) { error("Expired") })
        assertEquals(125_000_000L, b45tReadDue(now, lastRead, 7_000, true) { 7_199L })
        assertEquals(deadline, b45tReadDue(now, lastRead, 7_000, true) { 0L })
    }
}
