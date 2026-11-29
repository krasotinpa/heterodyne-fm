package fm.heterodyne.app.stations

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class InitialSelectionTest {
    private val expected = mapOf(
        "moskva" to listOf(
            "moskva-biznes-fm", "moskva-radio-rekord", "moskva-moskva-fm",
            "moskva-pervoe-sportivnoe-radio", "moskva-detskoe-radio", "moskva-radio-romantika",
            "moskva-dfm", "moskva-mayak", "moskva-capital-fm", "moskva-militseyskaya-volna"),
        "yaroslavl" to listOf(
            "yaroslavl-radio-rodnyh-dorog", "yaroslavl-radio-iskatel", "yaroslavl-radio-vera",
            "yaroslavl-radio-rossii", "yaroslavl-love-radio", "yaroslavl-radio-7",
            "yaroslavl-radio-dacha", "yaroslavl-avtoradio", "yaroslavl-marusya-fm", "yaroslavl-mayak"),
    )

    private val catalogs = expected.keys.map { id ->
        Catalog.parse(File("src/test/resources/catalog-fixtures/legacy-builtin/$id.json").readText())
    }

    @Test fun missingSeedsExactlyTheChosenStationsInFrequencyOrder() {
        val state = initialSelections(StationsLoad(StationsState.defaults(), LoadStatus.MISSING), catalogs)
        assertEquals(expected.keys, state.regions.keys)
        for ((id, ids) in expected) {
            val entries = state.regions.getValue(id).active.entries
            assertEquals(ids, entries.map { it.catalogId })
            assertEquals(entries.map { it.frequencyKhz }.sorted(), entries.map { it.frequencyKhz })
            val catalog = catalogs.single { it.region.id == id }
            assertEquals(ids.map { chosen -> catalog.stations.single { it.id == chosen }.copyEntry() }, entries)
        }
    }

    @Test fun loadedAndRecoveredKeepEmptyDefaults() {
        for (status in listOf(LoadStatus.LOADED, LoadStatus.RECOVERED)) {
            assertEquals(StationsState.defaults(), initialSelections(StationsLoad(StationsState.defaults(), status), catalogs))
        }
    }
    @Test fun missingSeedsOnlyStationsPresentInActiveSet() {
        val catalog = catalogs.first().copy(stations = catalogs.first().stations.filter { it.id == "moskva-biznes-fm" })
        val state = initialSelections(StationsLoad(StationsState.defaults(), LoadStatus.MISSING), listOf(catalog))
        assertEquals(listOf("moskva-biznes-fm"), state.regions.getValue("moskva").active.entries.map { it.catalogId })
        assertFalse(state.regions.containsKey("yaroslavl"))
    }

    @Test fun missingCanStartWithAnEntirelyNewRegion() {
        val catalog = catalogs.first().copy(region = Region("test", "Тест"), stations = emptyList())
        val initial = StationsState.defaults().copy(selectedRegion = "test")
        val state = initialSelections(StationsLoad(initial, LoadStatus.MISSING), listOf(catalog))
        assertEquals("test", state.selectedRegion)
        assertTrue(state.regionSelections("test").active.entries.isEmpty())
    }
    @Test fun missingSeedsOnlyOneStationPerFrequency() {
        val catalog = catalogs.first().copy(stations = catalogs.first().stations.map { it.copy(frequencyKhz = 90300) })
        val state = initialSelections(StationsLoad(StationsState.defaults(), LoadStatus.MISSING), listOf(catalog))
        assertEquals(listOf("moskva-biznes-fm"), state.regions.getValue("moskva").active.entries.map { it.catalogId })
    }
}
