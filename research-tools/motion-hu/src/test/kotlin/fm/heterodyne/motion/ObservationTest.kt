package fm.heterodyne.motion

import org.junit.Assert.*
import org.junit.Test

class ObservationTest {
    @Test fun repeatedGpsFixAgesWithoutBecomingANewMeasurement() {
        val record = Observation()
        val fix = Sample(27.8f, 1_000_000_000L, accuracy = 0.3f)
        fun tick(seconds: Long) = record.read(seconds * 1_000_000_000L, { fix }, { Sample(0f) },
            { Sample(4) }, { Sample(true) }, { Sample(false) })
        assertTrue(tick(1).contains("gpsMps=27.8 measuredNs=1000000000 ageMs=0 new=true accuracyMps=0.3"))
        assertTrue(tick(4).contains("ageMs=3000 new=false"))
        assertTrue(tick(11).contains("modelR21=true"))
        assertTrue(tick(12).contains("modelR21=false"))
    }

    @Test fun failureOfOneReadDoesNotHideOthersOrLeakExceptionMessages() {
        val probe = Observation()
        val first = probe.read(5, { Sample(0f, 4) }, { throw SecurityException("owner") },
            { Sample(4) }, { throw IllegalStateException("private") }, { Sample(false) })
        assertTrue(first.contains("carMps=permission_denied"))
        assertTrue(first.contains("gear=4") && first.contains("uxRestricted=false"))
        assertFalse(first.contains("owner") || first.contains("private"))
        val lost = probe.read(6, { Sample(0f) }, { Sample("disconnected") },
            { Sample("disconnected") }, { Sample("disconnected") }, { Sample("disconnected") })
        assertFalse(lost.contains("gear=4"))
        val back = probe.read(8, { Sample(0f) }, { Sample(-2f, 7) },
            { Sample(4) }, { Sample(true) }, { Sample(false) })
        assertTrue(back.contains("carMps=-2.0") && back.contains("gear=4"))
    }

    @Test fun invalidEmulatorClockIsVisibleAndCannotCauseMovement() {
        val observation = Observation()
        val future = 1_797_365_992_444_302_000L
        fun tick(t: Long) = observation.read(t, { Sample(27.78f, future) }, { Sample(0f) },
            { Sample(4) }, { Sample(true) }, { Sample(false) })
        tick(1)
        val line = tick(4_000_000_000)
        assertTrue("ageMs=invalid" in line)
        assertTrue("modelR21=false" in line)
    }

    @Test fun parkedMarkCanBeComparedWithBothSpeedsAndTheSelector() {
        val observation = Observation()
        fun tick(t: Long, gps: Float) = observation.read(t, { Sample(gps, t) },
            { Sample(0f, t) }, { Sample(4) }, { Sample(true) }, { Sample(false) })
        tick(1, 27.8f)
        val high = tick(3_000_000_001, 27.8f)
        assertTrue("modelR21=true" in high)
        assertTrue("GPS   27,8 м/с" in observation.display)
        assertTrue("Автомобиль   0,0 м/с" in observation.display)
        assertTrue("Селектор   P" in observation.display)
        tick(4_000_000_001, 0f)
        assertTrue("modelR21=false" in tick(9_000_000_001, 0f))
    }

    @Test fun pauseResetsTheModelButNotTheMeasurementHistory() {
        fun read(probe: Observation, time: Long, mask: Int) = probe.read(time,
            { Sample(27.8f, 1) }, { Sample(0f, 1) }, { Sample(4, 1) },
            { Sample(true) }, { Sample(true, restrictions = mask) })
        val probe = Observation()
        assertTrue("activeRestrictions=4" in read(probe, 1, 4))
        assertTrue("modelR21=true" in read(probe, 3_000_000_001, 4))
        probe.pause()
        val after = read(probe, 4_000_000_001, 8)
        assertTrue("modelR21=false" in after)
        assertTrue("activeRestrictions=8" in after)
        assertTrue("gear=4 measuredNs=1 ageMs=4000 new=false" in after)
        val restored = read(Observation(recovered = true), 5_000_000_001, 8)
        assertTrue("gear=4 measuredNs=1 ageMs=5000 new=unknown" in restored)
    }
}
