package fm.heterodyne.app

import fm.heterodyne.app.module.Band
import fm.heterodyne.app.module.ConnectionState
import fm.heterodyne.app.module.TransitionState
import fm.heterodyne.app.receiver.ReceiverKind
import fm.heterodyne.app.sdr.SdrProfile
import fm.heterodyne.app.stations.Catalog
import fm.heterodyne.app.stations.CatalogSet
import fm.heterodyne.app.stations.StationsState
import fm.heterodyne.ui.contract.RegionIndex
import fm.heterodyne.ui.contract.matchingRegions
import fm.heterodyne.app.stations.CatalogSource
import fm.heterodyne.app.stations.Region
import fm.heterodyne.ui.contract.DisabledReason
import org.junit.Assert.*
import org.junit.Test

class RadioProjectionTest {
    @Test fun regionNamesUseRussianOrderBeforeTheyReachTheScreen() {
        val catalogs = listOf("Жуков", "ёлка", "Ель", "Ёлка", "ель").mapIndexed { i, name ->
            Catalog(1, "test", Region("r$i", name), CatalogSource("test", "https://example.org"), emptyList())
        }
        assertEquals(listOf("Ель", "ель", "ёлка", "Ёлка", "Жуков"),
            StationsScreenState(regionIndex = RegionIndex(sortedRegions(fm.heterodyne.app.stations.CatalogSet("test", catalogs),
                fm.heterodyne.app.stations.StationsState.defaults()))).view().regions.map { it.name })
    }

    @Test fun exactMultiwordCitiesRankFirstAndRepeatedQueriesNeverReadCityFiles() {
        val cities = listOf(
            Region("other", "Новый Береговой", "Алтайский край"),
            Region("z", "Новый-Берег", "Ярославская область"),
            Region("a", "Новый-Берег", "Ярославская область"),
            Region("east", "Новый Берег", "Республика Алтай"),
        )
        val reads = mutableListOf<String>()
        val directory = CatalogSet("test", cities.associateBy { it.id }, cities.associate { it.id to 1 }) { id ->
            reads.add(id)
            Catalog(1, "test", cities.single { it.id == id }, CatalogSource("test", "https://example.org"), emptyList())
        }
        val regions = sortedRegions(directory, StationsState.defaults())
        assertTrue(reads.isEmpty())
        assertEquals(listOf("east", "a", "z", "other"), regions.matchingRegions("БЕРЕГ новый").map { it.id })
        assertEquals(listOf("other", "east", "a", "z"), regions.matchingRegions("бер но").map { it.id })
        assertEquals(listOf("a", "z"), regions.matchingRegions("новый обл берег").map { it.id })
        assertTrue(reads.isEmpty())
    }

    @Test fun receiverReasonsKeepConnectionAndTransitionErrorsVisible() {
        for (receiver in listOf(ReceiverKind.Module, SdrProfile.kind)) {
            fun reason(connection: ConnectionState, phase: TransitionState, band: Band? = null) =
                disabledReason(connection, phase, band, receiver)

            assertEquals(DisabledReason.Unresponsive, reason(ConnectionState.Disconnected, TransitionState.Unresponsive))
            assertEquals(DisabledReason.Disconnected, reason(ConnectionState.Disconnected, TransitionState.Unconfirmed))
            assertEquals(DisabledReason.PermissionPending, reason(ConnectionState.PermissionPending, TransitionState.Disconnected))
            for (connection in listOf(ConnectionState.DeviceFound, ConnectionState.Open)) {
                assertEquals(DisabledReason.Connecting, reason(connection, TransitionState.Unconfirmed))
            }
            assertEquals(DisabledReason.Unconfirmed, reason(ConnectionState.Observing, TransitionState.Unconfirmed))
            for (phase in listOf(TransitionState.Idle, TransitionState.Waiting, TransitionState.CommandPause,
                TransitionState.Seeking, TransitionState.SeekIncomplete)) {
                assertNull(reason(ConnectionState.Observing, phase, Band.FM))
            }
        }
        assertEquals(DisabledReason.Connecting,
            disabledReason(ConnectionState.Observing, TransitionState.Idle, null, ReceiverKind.Module))
    }
}
