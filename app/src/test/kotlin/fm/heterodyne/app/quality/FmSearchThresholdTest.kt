package fm.heterodyne.app.quality

import org.junit.Assert.assertEquals
import org.junit.Test

class FmSearchThresholdTest {
    @Test fun countsFalseStopsMissesAndUnavailableWindowsSeparately() {
        val windows = listOf(5.0, 4.0, null)
        assertEquals(
            SearchThresholdCounts(stops = 1, below = 1, unavailable = 1, falseStops = null, misses = 2),
            assessSearchThreshold(windows, 5.0, SearchReference.STATION),
        )
        assertEquals(
            SearchThresholdCounts(stops = 1, below = 1, unavailable = 1, falseStops = 1, misses = null),
            assessSearchThreshold(windows, 5.0, SearchReference.NO_STATION),
        )
        assertEquals(
            SearchThresholdCounts(stops = 1, below = 1, unavailable = 1, falseStops = null, misses = null),
            assessSearchThreshold(windows, 5.0, SearchReference.UNKNOWN),
        )
    }
}

internal enum class SearchReference { STATION, NO_STATION, UNKNOWN }

internal data class SearchThresholdCounts(
    val stops: Int,
    val below: Int,
    val unavailable: Int,
    val falseStops: Int?,
    val misses: Int?,
)

internal fun assessSearchThreshold(
    windows: List<Double?>,
    thresholdDb: Double,
    reference: SearchReference,
): SearchThresholdCounts {
    val available = windows.filterNotNull()
    val stops = available.count { it >= thresholdDb }
    return SearchThresholdCounts(
        stops = stops,
        below = available.size - stops,
        unavailable = windows.size - available.size,
        falseStops = stops.takeIf { reference == SearchReference.NO_STATION },
        misses = (windows.size - stops).takeIf { reference == SearchReference.STATION },
    )
}
