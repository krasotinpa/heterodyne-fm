package fm.heterodyne.app.stations

import android.app.Application
import android.os.Handler
import android.os.Looper
import fm.heterodyne.ui.contract.matchingRegions
import fm.heterodyne.app.view
import fm.heterodyne.app.StationsSession
import java.io.File
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FirstInstallTest {
    private val expected = mapOf(
        "moskva" to listOf(
            "moskva-biznes-fm", "moskva-radio-rekord", "moskva-moskva-fm",
            "moskva-pervoe-sportivnoe-radio", "moskva-detskoe-radio", "moskva-radio-romantika",
            "moskva-dfm", "moskva-mayak", "moskva-radio-moskvy-1503", "moskva-militseyskaya-volna"),
        "yaroslavl" to listOf(
            "yaroslavl-radio-rodnyh-dorog", "yaroslavl-radio-iskatel", "yaroslavl-radio-vera",
            "yaroslavl-radio-rossii", "yaroslavl-love-radio", "yaroslavl-radio-7",
            "yaroslavl-radio-dacha", "yaroslavl-avtoradio", "yaroslavl-marusya-fm", "yaroslavl-mayak"),
    )

    @Test fun cleanOfflineStartupUsesFullDirectoryAndNoSelectedCity() {
        file().delete()
        val session = load()
        assertNull(session.screen.state!!.selectedRegion)
        assertEquals(2506, session.screen.regions.size)
        for ((id, count) in mapOf("krasnogvardeyskoe-1" to 1, "krasnogvardeyskoe-29" to 3, "kazan-16" to 35)) {
            session.selectRegion(id)
            shadowOf(Looper.getMainLooper()).idle()
            val view = session.screen.view()
            assertEquals(id, view.activeRegionId)
            assertEquals(count, view.catalog.size)
            assertTrue(view.catalogSource!!.url.contains("vcfm.ru"))
            assertTrue(session.activeEntries.isEmpty())
        }
    }

    @Test fun fullDirectorySearchUsesRussianWordsAndKeepsDistinctCityIds() {
        val regions = load().screen.view().regions
        fun ids(query: String) = regions.matchingRegions(query).map { it.id }
        assertEquals(2506, ids("").size)
        assertEquals(8, ids("светл").size)
        assertEquals(listOf("svetlyy-32", "svetlyy-58", "svetlyy-14", "svetlyy-81"), ids("светлый"))
        assertEquals(listOf("svetlyy-14"), ids("светлый якут"))
        for (query in listOf("све орен", "орен све", "ОРЕН-све")) assertEquals(listOf("svetlyy-58"), ids(query))
        for (query in listOf("пугачев", "ПУГАЧЁВ", "Пугаче\u0308в")) {
            assertEquals(listOf("pugachev-65", "pugachyov-65"), ids(query))
            assertEquals(listOf(1, 6), regions.matchingRegions(query).map { it.stationCount })
        }
        assertEquals("altay-81", ids("Алтай").first())
        for (query in listOf("Ярославль", "область Ярославль")) assertEquals(listOf("yaroslavl"), ids(query))
        assertTrue("yaroslavl" in ids("Ярославская область"))
        assertEquals(listOf("Красноярский край", "Республика Дагестан"),
            regions.matchingRegions("населённый пункт не указан").map { it.areaName })
        assertTrue(ids("гггщщщ").isEmpty())
    }

    @Test fun everyCityShowsItsOwnDirectorySize() {
        val screen = load().screen
        val sizes = screen.view().regions.associate { it.id to it.stationCount }
        assertEquals(2506, sizes.size)
        assertEquals(8937, sizes.values.filterNotNull().sum())
        assertEquals(listOf(52, 23, 16, 11),
            listOf("Москва", "Ярославль", "Рыбинск", "Углич").map { name ->
                screen.regions.single { it.name == name }.stationCount
            })
        assertEquals(screen.directory!!.catalogs.associate { it.region.id to it.stations.size }, sizes)
    }

    @Test fun frequentCitiesRankSuccessfulChangesAcrossRestart() {
        file().delete()
        val session = load()
        val ids = listOf("moskva", "yaroslavl", "svetlyy-32", "svetlyy-58", "svetlyy-14", "svetlyy-81")
        assertTrue(session.screen.view().frequentIds.isEmpty())
        fun select(id: String) {
            session.selectRegion(id)
            shadowOf(Looper.getMainLooper()).idle()
        }
        (ids + ids.take(2)).forEach(::select)
        val ranked = listOf(ids[1], ids[0], ids[5], ids[4], ids[3])
        val before = session.screen.state
        select(ids[1])
        assertEquals(before, session.screen.state)
        assertEquals(ranked, session.screen.view().frequentIds)
        assertEquals(ranked, load().screen.view().frequentIds)
    }

    @Test fun missingFileSeedsBothRegionsAndPersistsBeforeAnyEdit() {
        file().delete()
        val session = load()
        for ((regionId, ids) in expected) {
            val region = session.screen.state!!.regions.getValue(regionId)
            assertEquals("Основной", region.activeName)
            assertEquals(ids, region.active.entries.map { it.catalogId })
            val frequencies = region.active.entries.map { it.frequencyKhz }
            assertEquals(frequencies.sorted(), frequencies)
            val catalog = session.screen.directory!!.catalog(regionId)!!
            assertEquals(ids.map { id -> catalog.stations.single { it.id == id }.copyEntry() }, region.active.entries)
        }
        assertEquals(LoadStatus.LOADED, StationsRepository(AtomicStationsFile(file())).load().status)
        assertEquals(session.screen.state, load().screen.state)
    }

    @Test fun everySelectedIdExistsInItsAssetCatalog() {
        val directory = load().screen.directory!!
        for ((regionId, ids) in expected) {
            val catalog = directory.catalog(regionId)!!
            ids.forEach { id -> assertTrue(id, catalog.stations.any { it.id == id }) }
        }
    }

    @Test fun loadedAndRecoveredDefaultsRemainEmpty() {
        for (corrupt in listOf(false, true)) {
            file().writeText(if (corrupt) "broken" else StationsJson.encode(StationsState.defaults()))
            val session = load()
            assertEquals(corrupt, session.screen.recovered)
            assertEquals(StationsState.defaults(), session.screen.state)
        }
    }

    @Test fun existingUserEntriesRemainUnchanged() {
        val region = RegionSelections.defaults().let {
            it.replaceActive(it.active.add(StationEntry(90300, "Моя станция")).value!!)
        }
        val state = StationsState.defaults().copy(regions = StationsState.defaults().regions + ("moskva" to region))
        file().writeText(StationsJson.encode(state))
        assertEquals(state.copy(regionNames = mapOf("moskva" to "Москва"),
            regionAreaNames = mapOf("moskva" to "Москва")), load().screen.state)
    }

    @Test fun oldSchemasKeepBothCityIdsAndEditedSelectionsWithTheFullDirectory() {
        for (schema in 1..3) {
            for (id in listOf("moskva", "yaroslavl")) {
                val oldName = if (id == "moskva") "Capital FM" else "Мой Ярославль"
                val catalogId = if (id == "moskva") "moskva-capital-fm" else "yaroslavl-radio-iskatel"
                val frequency = if (id == "moskva") 105300 else 95800
                file().writeText("""{"schema":$schema,"selectedRegion":"$id","lastStation":null,"regions":{
                    "$id":{"activeName":"Дорога","sets":[{"name":"Основной","entries":[]},{"name":"Дорога",
                    "entries":[{"band":"FM","frequencyKhz":$frequency,"name":"$oldName","catalogId":"$catalogId"},
                               {"band":"FM","frequencyKhz":90100,"name":"Моя"}]}]}}}""")
                val first = load()
                assertTrue(first.screen.view().frequentIds.isEmpty())
                assertEquals(id, first.screen.state!!.selectedRegion)
                assertEquals(id, first.screen.catalog!!.region.id)
                assertEquals("Дорога", first.screen.state!!.regionSelections(id).activeName)
                assertEquals(listOf(StationEntry(frequency, oldName, catalogId), StationEntry(90100, "Моя")), first.activeEntries)
                assertTrue(first.screen.state!!.regionSelections(id).selections.first().entries.isEmpty())
                assertEquals(first.screen.state, load().screen.state)
            }
        }
    }

    private fun file() = File(RuntimeEnvironment.getApplication().filesDir, "stations.json")

    private fun load(): StationsSession {
        val session = StationsSession(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()), Executor { it.run() })
        session.load {}
        shadowOf(Looper.getMainLooper()).idle()
        return session
    }
}
