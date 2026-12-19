package fm.heterodyne.app.stations

import android.app.Application
import android.os.Handler
import android.os.Looper
import fm.heterodyne.app.androidCatalogStore
import fm.heterodyne.app.StationsSession
import java.io.File
import java.util.concurrent.Executor
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CatalogSessionTest {
    @Test fun manualUpdateRecoversAfterTransientStartupFailureWithoutFetchingAnUnneededZip() {
        val context = RuntimeEnvironment.getApplication()
        for (revision in listOf("2026-11-28", "2026-11-29", "2026-11-30")) {
            var first = true
            val control = DirectoryCatalogReader(File("src/test/resources/catalog-fixtures/full/control"))
            val builtin = CatalogReader { name ->
                if (first) { first = false; throw java.io.IOException("unavailable") }
                control.read(name)
            }
            val dir = context.filesDir.resolve("recovery-$revision")
            val store = CatalogStore(dir, builtin, areaLabel = { it })
            val online = catalogFixtureReader(revision)
            val requests = mutableListOf<String>()
            val session = StationsSession(context, Handler(Looper.getMainLooper()), Executor { it.run() },
                file = AtomicStationsFile(context.filesDir.resolve("recovery-$revision.json")),
                network = Executor { it.run() }, onlineCatalog = {
                    CatalogReader { name ->
                        requests.add(name)
                        if (name != FULL_POINTER && revision <= "2026-11-29") throw java.io.IOException("CDN offline")
                        online.read(name)
                    }
                }, catalogStore = store)
            session.load {}
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(fm.heterodyne.ui.contract.DataIssue.LoadFailed, session.screen.dataIssue)
            session.allowCatalogUpdate(true)
            session.updateCatalog()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(session.screen.dataIssue)
            assertNotNull(session.screen.state)
            if (revision <= "2026-11-29") {
                assertEquals(listOf(FULL_POINTER), requests)
                assertEquals("Нет обновлений", session.screen.catalogUpdateResult)
                assertEquals(setOf("moskva", "yaroslavl"), session.screen.directory!!.regions.keys)
            } else {
                assertEquals(listOf(FULL_POINTER, "catalog-full-$revision.zip"), requests)
                assertEquals("Справочник обновлён: Ревизия $revision", session.screen.catalogUpdateResult)
                assertEquals(setOf("test"), session.screen.directory!!.regions.keys)
            }
        }
    }

    @Test fun failedDownloadKeepsBuiltinCatalogAndSelections() {
        val context = RuntimeEnvironment.getApplication()
        val session = StationsSession(context, Handler(Looper.getMainLooper()), Executor { it.run() },
            network = Executor { it.run() }, onlineCatalog = { CatalogReader { throw java.io.IOException("offline") } })
        session.load {}; shadowOf(Looper.getMainLooper()).idle()
        val before = session.screen
        session.allowCatalogUpdate(true)
        session.updateCatalog(); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(before.directory, session.screen.directory)
        assertEquals(before.state, session.screen.state)
        assertEquals("Не удалось обновить Справочник", session.screen.catalogUpdateResult)
        assertFalse(session.screen.catalogUpdateBusy)
    }

    @Test fun manualUpdateInstallsNewRevisionWithoutChangingSelectionsAndSkipsSameRevision() {
        val context = RuntimeEnvironment.getApplication()
        val dir = File(context.filesDir, "catalog")
        val file = File(context.filesDir, "stations.json")
        try {
            val session = StationsSession(context, Handler(Looper.getMainLooper()), Executor { it.run() },
                network = Executor { it.run() }, onlineCatalog = { catalogFixtureReader() })
            session.load {}; shadowOf(Looper.getMainLooper()).idle()
            val before = session.screen.state
            session.allowCatalogUpdate(true)
            session.updateCatalog(); shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("test"), session.screen.directory!!.regions.keys.toList())
            assertEquals(before, session.screen.state)
            assertEquals("Справочник обновлён: Ревизия 2026-11-30", session.screen.catalogUpdateResult)
            session.updateCatalog(); shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Нет обновлений", session.screen.catalogUpdateResult)
            val restarted = StationsSession(context, Handler(Looper.getMainLooper()), Executor { it.run() })
            restarted.load {}; shadowOf(Looper.getMainLooper()).idle()
            assertEquals(session.screen.directory, restarted.screen.directory)
        } finally { dir.deleteRecursively(); file.delete() }
    }

    @Test fun installedCatalogSurvivesContextLossImmediatelyAfterCommit() {
        val context = RuntimeEnvironment.getApplication()
        val dir = context.filesDir.resolve("committed-catalog")
        lateinit var session: StationsSession
        val store = CatalogStore(dir, AssetsCatalogReader { context.assets.open("catalogs/$it") }, areaLabel = { it },
            move = { from, to ->
                java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                session.allowCatalogUpdate(false)
            })
        try {
            session = StationsSession(context, Handler(Looper.getMainLooper()), Executor { it.run() },
                network = Executor { it.run() }, onlineCatalog = { catalogFixtureReader() }, catalogStore = store)
            session.load {}
            session.allowCatalogUpdate(true)
            session.updateCatalog()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("test"), session.screen.directory!!.regions.keys.toList())
            assertEquals(store.active(), session.screen.directory)
            assertNull(session.screen.catalogUpdateResult)
        } finally { dir.deleteRecursively() }
    }

    @Test fun drivingAndBackgroundRejectNetworkAndCancelQueuedAndActiveUpdates() {
        val context = RuntimeEnvironment.getApplication()
        val queued = java.util.ArrayDeque<Runnable>()
        var opened = 0
        var closed = false
        val requests = mutableListOf<String>()
        lateinit var session: StationsSession
        session = StationsSession(context, Handler(Looper.getMainLooper()), Executor { it.run() },
            network = Executor { queued.add(it) }, onlineCatalog = {
                opened++
                val reader = catalogFixtureReader()
                object : CatalogReader {
                    override fun read(name: String): ByteArray {
                        requests.add(name)
                        val bytes = reader.read(name)
                        if (name == FULL_POINTER) session.allowCatalogUpdate(false)
                        return bytes
                    }
                    override fun close() { closed = true }
                }
            })
        session.load {}; shadowOf(Looper.getMainLooper()).idle()
        val before = session.screen.directory
        session.updateCatalog()
        assertTrue(queued.isEmpty())
        session.allowCatalogUpdate(true)
        session.updateCatalog()
        session.updateCatalog()
        assertEquals(1, queued.size)
        session.allowCatalogUpdate(false)
        queued.remove().run()
        assertEquals(0, opened)
        session.allowCatalogUpdate(true)
        session.updateCatalog()
        queued.remove().run()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(closed)
        assertEquals(listOf(FULL_POINTER), requests)
        assertEquals(1, opened)
        assertEquals(before, session.screen.directory)
        assertFalse(session.screen.catalogUpdateBusy)
        assertNull(session.screen.catalogUpdateResult)
        session.updateCatalog()
        assertTrue(queued.isEmpty())
    }

    @Test fun cancellationDoesNotWaitForDiskAndRejectsPreparedUpdateAfterReentry() {
        val context = RuntimeEnvironment.getApplication()
        val dir = File(context.filesDir, "catalog")
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val tasks = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        val store = CatalogStore(dir, AssetsCatalogReader { context.assets.open("catalogs/$it") }, areaLabel = { it },
            writer = { file, bytes ->
                if (file.name == "catalog-full-2026-11-30.zip") {
                    entered.countDown()
                    check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                }
                file.writeBytes(bytes)
            })
        val session = StationsSession(context, Handler(Looper.getMainLooper()), Executor { tasks.add(it) },
            network = Executor { it.run() }, onlineCatalog = { catalogFixtureReader() }, catalogStore = store)
        var worker: Thread? = null
        try {
            session.load {}; tasks.remove().run(); shadowOf(Looper.getMainLooper()).idle()
            val before = session.screen.directory
            session.allowCatalogUpdate(true)
            session.updateCatalog()
            tasks.remove().run() // busy
            worker = Thread(tasks.remove()).also { it.start() }
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val cancel = java.util.concurrent.FutureTask { session.allowCatalogUpdate(false) }
            Thread(cancel).start()
            cancel.get(1, java.util.concurrent.TimeUnit.SECONDS)
            session.allowCatalogUpdate(true)
            release.countDown()
            worker.join(5000)
            assertFalse(worker.isAlive)
            while (tasks.isNotEmpty()) tasks.remove().run()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(before, session.screen.directory)
            assertEquals("2026-11-29", store.active().revision)
            assertFalse(session.screen.catalogUpdateBusy)
            assertNull(session.screen.catalogUpdateResult)
        } finally { release.countDown(); worker?.join(5000); dir.deleteRecursively() }
    }

    @Test fun removedRegionKeepsItsLastKnownNameAndSelections() {
        val context = RuntimeEnvironment.getApplication()
        val dir = File(context.filesDir, "catalog")
        val file = File(context.filesDir, "stations.json")
        fun session() = StationsSession(context, Handler(Looper.getMainLooper()), Executor { it.run() })
        fun load(session: StationsSession) { session.load {}; shadowOf(Looper.getMainLooper()).idle() }
        try {
            file.delete()
            val store = androidCatalogStore(context)
            val original = StationsSession(context, Handler(Looper.getMainLooper()), Executor { it.run() },
                network = Executor { it.run() }, onlineCatalog = { catalogFixtureReader() }, catalogStore = store)
            load(original)
            original.selectRegion("moskva")
            shadowOf(Looper.getMainLooper()).idle()
            val selections = original.screen.state!!.regions
            original.allowCatalogUpdate(true)
            original.updateCatalog()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("moskva", original.screen.state!!.selectedRegion)
            assertTrue(original.screen.regions.single { it.id == "moskva" }.obsolete)
            assertNull(original.screen.catalog)
            val updated = session()
            load(updated)
            assertEquals(listOf("Москва", "Тест", "Ярославль"), updated.screen.regions.map { it.name })
            assertEquals(selections, updated.screen.state!!.regions)
            assertEquals("moskva", updated.screen.state!!.selectedRegion)
            val retired = updated.screen.regions.single { it.id == "moskva" }
            assertTrue(retired.obsolete)
            assertNull(retired.stationCount)
            assertEquals(2, updated.screen.regions.single { it.id == "test" }.stationCount)
            assertEquals("Москва", retired.areaName)
            assertEquals(selections.getValue("moskva").active.entries, updated.activeEntries)
            store.reset()
            val restored = session()
            load(restored)
            assertEquals(2506, restored.screen.regions.size)
            assertEquals("moskva", restored.screen.state!!.selectedRegion)
            assertEquals(selections, restored.screen.state!!.regions)
        } finally { dir.deleteRecursively(); file.delete() }
    }

    @Test fun cityKeepsVisitsAndSelectionsWhenItMovesToAnotherArea() {
        val context = RuntimeEnvironment.getApplication()
        val store = androidCatalogStore(context)
        store.install(catalogFixtureReader()).getOrThrow()
        fun open() = StationsSession(context, Handler(Looper.getMainLooper()), Executor { it.run() }).also {
            it.load {}
            shadowOf(Looper.getMainLooper()).idle()
        }
        val session = open()
        session.selectRegion("test")
        session.createSelection("test", "Лето")
        shadowOf(Looper.getMainLooper()).idle()
        val before = session.screen.state!!
        assertEquals("Москва", before.regionAreaNames["test"])
        store.install(catalogFixtureReader("2026-12-01", area = "yaroslavskaya")).getOrThrow()
        val moved = open().screen.state!!
        assertEquals("Ярославская область", moved.regionAreaNames["test"])
        assertEquals("test", moved.selectedRegion)
        assertEquals(before.regions, moved.regions)
        assertEquals(listOf(CityVisit("test", 1)), moved.cityVisits)
    }

    @Test fun namesakeCitiesKeepIndependentCopiesAcrossUpdateAndReturn() {
        val context = RuntimeEnvironment.getApplication()
        val store = androidCatalogStore(context)
        fun open() = StationsSession(context, Handler(Looper.getMainLooper()), Executor { it.run() },
            network = Executor { it.run() }, onlineCatalog = { catalogFixtureReader() }, catalogStore = store).also {
            it.load {}
            shadowOf(Looper.getMainLooper()).idle()
        }
        fun idle() = shadowOf(Looper.getMainLooper()).idle()
        val adygea = "krasnogvardeyskoe-1"
        val stavropol = "krasnogvardeyskoe-29"
        val session = open()
        session.selectRegion(adygea); idle()
        val entry = session.screen.catalog!!.stations.single().copyEntry()
        session.addStation(adygea, "Основной", entry); idle()
        session.editStation(adygea, "Основной", entry, "Моя Адыгея"); idle()
        session.selectRegion(stavropol); idle()
        assertTrue(session.activeEntries.isEmpty())
        val deleted = session.screen.catalog!!.stations.first().copyEntry()
        session.addStation(stavropol, "Основной", deleted); idle()
        session.removeStation(stavropol, "Основной", deleted); idle()
        session.allowCatalogUpdate(true)
        session.updateCatalog(); idle()
        for (snapshot in listOf(session, open())) {
            assertEquals(stavropol, snapshot.screen.state!!.selectedRegion)
            assertTrue(snapshot.screen.regions.single { it.id == stavropol }.obsolete)
            assertNull(snapshot.screen.catalog)
            assertTrue(snapshot.activeEntries.isEmpty())
        }
        store.reset()
        val restored = open()
        assertEquals(stavropol, restored.screen.state!!.selectedRegion)
        assertEquals(3, restored.screen.catalog!!.stations.size)
        assertFalse(restored.screen.regions.single { it.id == stavropol }.obsolete)
        assertTrue(restored.activeEntries.isEmpty())
        restored.selectRegion(adygea); idle()
        assertEquals(listOf(entry.copy(name = "Моя Адыгея")), restored.activeEntries)
    }

    @Test fun onlyObsoleteRegionCanBeDeletedAndFailureKeepsItsSelections() {
        val context = RuntimeEnvironment.getApplication()
        val selections = RegionSelections.defaults().createSelection("Дорога").value!!
        var contents = StationsJson.encode(StationsState("moskva", mapOf("retired" to selections)))
        var fail = false
        val file = object : StationsFile {
            override fun read() = contents
            override fun writeAtomic(text: String) {
                if (fail) throw java.io.IOException("full")
                contents = text
            }
        }
        val queued = java.util.ArrayDeque<Runnable>()
        fun session() = StationsSession(context, Handler(Looper.getMainLooper()), Executor { queued.add(it) }, file)
        fun idle() {
            while (queued.isNotEmpty()) queued.removeFirst().run()
            shadowOf(Looper.getMainLooper()).idle()
        }
        val session = session()
        session.load {}; idle()
        session.selectRegion("retired"); idle()
        val before = session.screen.state
        fail = true
        session.selectRegion("moskva"); idle()
        assertEquals("retired", session.screen.state!!.selectedRegion)
        assertEquals(before, session.screen.state)
        assertEquals(fm.heterodyne.ui.contract.DataIssue.SaveFailed, session.screen.dataIssue)
        session.deleteObsoleteRegion("retired"); idle()
        assertEquals(selections, session.screen.state!!.regions.getValue("retired"))
        assertNotNull(session.screen.error)
        fail = false
        session.deleteObsoleteRegion("moskva"); idle()
        assertEquals("retired", session.screen.state!!.selectedRegion)
        session.deleteObsoleteRegion("retired")
        session.deleteObsoleteRegion("retired")
        assertEquals(selections, session.screen.state!!.regions.getValue("retired"))
        assertEquals(2, queued.size)
        idle()
        assertNull(session.screen.state!!.selectedRegion)
        assertFalse("retired" in session.screen.state!!.regions)
        val restarted = session()
        restarted.load {}; idle()
        assertFalse("retired" in restarted.screen.state!!.regions)
        assertTrue(restarted.screen.state!!.cityVisits.isEmpty())
    }

    @Test fun obsoleteRegionCanBeSelectedAndKeepsSelectionsAfterRestart() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "stations.json")
        val selections = RegionSelections.defaults().let {
            it.replaceActive(it.active.add(StationEntry(90300, "Моя Станция")).value!!)
        }
        file.writeText(StationsJson.encode(StationsState("moskva", mapOf("retired" to selections))))
        fun session() = StationsSession(context, Handler(Looper.getMainLooper()), Executor { it.run() })
        fun load(session: StationsSession) { session.load {}; shadowOf(Looper.getMainLooper()).idle() }
        try {
            val first = session()
            load(first)
            first.selectRegion("retired")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("retired", first.screen.state!!.selectedRegion)
            assertEquals(selections.active.entries, first.activeEntries)
            val restarted = session()
            load(restarted)
            assertEquals("retired", restarted.screen.state!!.selectedRegion)
            restarted.selectRegion("retired")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(selections.active.entries, restarted.activeEntries)
            assertEquals(selections, restarted.screen.state!!.regions.getValue("retired"))
        } finally { file.delete() }
    }

    @Test fun installedSetWithoutMoscowSupportsMissingAndSavedState() {
        val context = RuntimeEnvironment.getApplication()
        val reader = catalogFixtureReader()
        val dir = File(context.filesDir, "catalog")
        val file = File(context.filesDir, "stations.json")
        try {
            val store = androidCatalogStore(context)
            assertTrue(store.install(FullCatalogRelease.download(reader)).isSuccess)
            for (saved in listOf(false, true)) {
                val initial = StationsState.defaults().copy(selectedRegion = "unknown")
                if (saved) file.writeText(StationsJson.encode(initial)) else file.delete()
                val session = StationsSession(context, Handler(Looper.getMainLooper()), Executor { it.run() })
                session.load {}
                shadowOf(Looper.getMainLooper()).idle()
                assertNull(session.screen.error)
                assertEquals(listOf("test"), session.screen.directory!!.regions.keys.toList())
                assertNull(session.screen.state!!.selectedRegion)
                assertEquals(initial.regions, session.screen.state!!.regions)
            }
        } finally {
            dir.deleteRecursively()
            file.delete()
        }
    }
}

internal fun catalogFixtureReader(revision: String = "2026-11-30",
    area: String = "moskva", editDirectory: (JSONObject) -> Unit = {}): CatalogReader {
    val city = File("src/test/resources/catalog-fixtures/valid/test.json").readBytes()
    val path = "regions/$area/test.json"
    val row = JSONObject().put("id", "test").put("areaId", area).put("name", "Тест").put("file", path)
        .put("revision", "2026-01-01").put("sha256", sha256(city))
    val directory = JSONObject().put("schema", 2).put("revision", revision).put("areas", JSONArray(listOf(area)))
        .put("regions", JSONArray().put(row)).apply(editDirectory)
    val output = java.io.ByteArrayOutputStream()
    java.util.zip.ZipOutputStream(output).use { zip ->
        for ((name, bytes) in mapOf("directory.json" to directory.toString().toByteArray(), path to city)) {
            zip.putNextEntry(java.util.zip.ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    val archive = output.toByteArray()
    val filename = "catalog-full-$revision.zip"
    val pointer = JSONObject().put("schema", 2).put("revision", revision).put("tag", "v$revision")
        .put("file", filename).put("size", archive.size).put("sha256", sha256(archive)).toString().toByteArray()
    return CatalogReader { mapOf(FULL_POINTER to pointer, filename to archive).getValue(it) }
}
