package fm.heterodyne.ui.contract

import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** One instance per host. Only completed presses count, never frames or hold repeats. */
class ParkingTaps(private val clock: TimeSource) {
    private var first: TimeMark? = null
    private var count = 0

    fun reset() {
        first = null
        count = 0
    }

    fun press(): Boolean {
        val start = first
        if (start == null || start.elapsedNow() > 5.seconds) {
            first = clock.markNow()
            count = 0
        }
        if (++count < 7) return false
        reset()
        return true
    }
}
