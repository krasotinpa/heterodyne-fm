package fm.heterodyne.app.stations

import android.app.Application
import android.os.Handler
import android.os.Looper
import fm.heterodyne.app.StationsSession
import fm.heterodyne.app.edit
import fm.heterodyne.ui.contract.DataIssue
import fm.heterodyne.ui.contract.EditIssue
import fm.heterodyne.ui.contract.InsertionSide
import fm.heterodyne.ui.contract.SelectionEdit
import fm.heterodyne.ui.contract.SelectionRef
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ParkingSessionTest {
    @Test fun stationNameEditIsQueuedPersistedAndReportsFieldErrors() {
        val context = RuntimeEnvironment.getApplication()
        File(context.filesDir, "stations.json").delete()
        val queued = java.util.ArrayDeque<Runnable>()
        val session = StationsSession(context, Handler(Looper.getMainLooper()), java.util.concurrent.Executor { queued.add(it) })
        session.load {}
        session.selectRegion("moskva")
        drain(queued)
        val original = session.activeEntries.first()
        val catalog = session.screen.catalog!!
        session.editStation("moskva", "Основной", original, "  Моё имя  ")
        assertEquals(original, session.activeEntries.first())
        drain(queued)
        assertEquals(original.copy(name = "Моё имя"), session.activeEntries.first())
        assertEquals(catalog, session.screen.catalog!!)
        for (invalid in listOf(" ", "я".repeat(33))) {
            session.editStation("moskva", "Основной", original, invalid)
            drain(queued)
            assertEquals("Введите имя Станции: от 1 до 32 символов", session.screen.nameError)
            assertNull(session.screen.error)
        }
        session.clearNameError()
        drain(queued)
        assertNull(session.screen.nameError)
        session.load {}
        drain(queued)
        assertEquals(original.copy(name = "Моё имя"), session.activeEntries.first())
        session.selectRegion("yaroslavl")
        session.editStation("moskva", "Основной", original, "Устаревшее")
        drain(queued)
        assertEquals("Моё имя", session.screen.state!!.regionSelections("moskva").active.entries.first().name)
    }

    @Test fun invalidAndDuplicateNamesStayAtFieldAndSuccessfulSaveClearsThem() {
        val context = RuntimeEnvironment.getApplication()
        File(context.filesDir, "stations.json").delete()
        val queued = java.util.ArrayDeque<Runnable>()
        val session = StationsSession(context, Handler(Looper.getMainLooper()), java.util.concurrent.Executor { queued.add(it) })
        session.load {}
        session.selectRegion("moskva")
        drain(queued)
        session.createSelection("moskva", "Дорога")
        drain(queued)
        for (rename in listOf(false, true)) {
            for ((name, message) in listOf(" " to "Введите имя Подборки", "Основной" to "Подборка с таким именем уже есть")) {
                if (rename) session.renameSelection("moskva", "Дорога", name)
                else session.createSelection("moskva", name)
                drain(queued)
                assertEquals(message, session.screen.nameError)
                assertNull(session.screen.error)
                // Even a save of the unchanged state clears the field error.
                session.selectRegion("moskva")
                drain(queued)
                assertNull(session.screen.nameError)
            }
        }
        session.createSelection("moskva", "")
        drain(queued)
        session.createSelection("moskva", "Новая")
        drain(queued)
        assertNull(session.screen.nameError)
        session.renameSelection("moskva", "Дорога", "Основной")
        drain(queued)
        assertEquals("Подборка с таким именем уже есть", session.screen.nameError)
        session.renameSelection("moskva", "Дорога", "Поездка")
        drain(queued)
        assertNull(session.screen.nameError)
        session.createSelection("moskva", "")
        drain(queued)
        session.clearNameError()
        drain(queued)
        assertNull(session.screen.nameError)
        session.deleteSelection("moskva", "missing")
        drain(queued)
        assertEquals("Подборка или Станция не найдены", session.screen.error)
        assertNull(session.screen.nameError)
    }

    @Test fun newStationsRequireValidNameFrequencyAndRejectDuplicatesAtField() {
        val context = RuntimeEnvironment.getApplication()
        File(context.filesDir, "stations.json").delete()
        val queued = java.util.ArrayDeque<Runnable>()
        val session = StationsSession(context, Handler(Looper.getMainLooper()), java.util.concurrent.Executor { queued.add(it) })
        session.load {}
        session.selectRegion("moskva")
        drain(queued)
        session.createSelection("moskva", "Новая")
        drain(queued)
        for (name in listOf(null, " ", "я".repeat(33))) {
            session.addStation("moskva", "Новая", StationEntry(101700, name))
            drain(queued)
            assertEquals("Введите имя Станции: от 1 до 32 символов", session.screen.nameError)
        }
        session.addStation("moskva", "Новая", StationEntry(101750, "Имя"))
        drain(queued)
        assertEquals("Введите FM-частоту 87,5–108,0 МГц с шагом 0,1", session.screen.frequencyError)
        session.addStation("moskva", "Новая", StationEntry(101700, "  Новая  "))
        drain(queued)
        session.addStation("moskva", "Новая", StationEntry(101700, "Дубликат"))
        drain(queued)
        assertEquals("Частота уже есть в Подборке", session.screen.frequencyError)
        assertNull(session.screen.error)
        session.clearNameError()
        drain(queued)
        assertNull(session.screen.frequencyError)
        assertEquals(listOf(StationEntry(101700, "Новая")),
            session.screen.state!!.regionSelections("moskva").selections.first { it.name == "Новая" }.entries)
    }

    @Test fun failedStopWriteIsRetriedWhenRememberingStationAndSurvivesRestart() {
        val context = RuntimeEnvironment.getApplication()
        val handler = Handler(Looper.getMainLooper())
        val queued = java.util.ArrayDeque<Runnable>()
        val storage = java.util.concurrent.Executor { queued.add(it) }
        var contents: String? = null
        var failWrite = false
        val file = object : StationsFile {
            override fun read(): String? = contents
            override fun writeAtomic(text: String) {
                if (failWrite) throw java.io.IOException("temporary write failure")
                contents = text
            }
        }
        val session = StationsSession(context, handler, storage, file)
        session.load {}
        drain(queued)
        session.setLastPlayed(true)
        drain(queued)
        assertTrue(session.screen.state!!.lastPlayed)

        failWrite = true
        session.setLastPlayed(false)
        drain(queued)
        assertEquals("Не удалось сохранить состояние", session.screen.error)
        assertTrue(session.screen.state!!.lastPlayed)

        failWrite = false
        var remembered = false
        session.rememberStation(fm.heterodyne.app.module.Band.FM, 90300) { remembered = true }
        drain(queued)
        assertTrue(remembered)
        assertNull(session.screen.error)
        val restarted = StationsSession(context, handler, storage, file)
        restarted.load {}
        drain(queued)
        assertEquals(SessionStation(90300), restarted.screen.state!!.lastStation)
        assertFalse(restarted.screen.state!!.lastPlayed)
    }

    @Test fun lastPlayedSurvivesRestartAndOtherSessionChangesUntilExplicitStop() {
        val context = RuntimeEnvironment.getApplication()
        File(context.filesDir, "stations.json").delete()
        val handler = Handler(Looper.getMainLooper())
        val queued = java.util.ArrayDeque<Runnable>()
        var session = StationsSession(context, handler, java.util.concurrent.Executor { queued.add(it) })
        session.load {}
        drain(queued)
        session.setLastPlayed(true)
        assertFalse(session.screen.state!!.lastPlayed)
        drain(queued)
        fun restartAndCheck(expected: Boolean) {
            session = StationsSession(context, handler, java.util.concurrent.Executor { queued.add(it) })
            session.load {}
            drain(queued)
            assertEquals(expected, session.screen.state!!.lastPlayed)
        }
        restartAndCheck(true)
        session.rememberStation(fm.heterodyne.app.module.Band.FM, 90300) {}
        drain(queued)
        restartAndCheck(true)
        assertEquals(SessionStation(90300), session.screen.state!!.lastStation)
        session.selectRegion("yaroslavl")
        drain(queued)
        restartAndCheck(true)
        assertEquals("yaroslavl", session.screen.state!!.selectedRegion)
        session.createSelection("yaroslavl", "Поездка")
        drain(queued)
        restartAndCheck(true)
        session.activateSelection("Поездка")
        drain(queued)
        restartAndCheck(true)
        assertEquals("Поездка", session.screen.state!!.regions.getValue("yaroslavl").activeName)
        session.setLastPlayed(false)
        drain(queued)
        restartAndCheck(false)
    }

    @Test fun selectedRegionAndItsSelectionsSurviveSessionRestart() {
        val context = RuntimeEnvironment.getApplication()
        File(context.filesDir, "stations.json").delete()
        val handler = Handler(Looper.getMainLooper())
        val session = StationsSession(context, handler)
        load(session)
        session.selectRegion("yaroslavl")
        session.createSelection("yaroslavl", "Поездка")
        session.activateSelection("Поездка")
        session.addStation("yaroslavl", "Поездка", StationEntry(90300, "Моя"))
        // load is queued after all mutations on the same storage queue.
        load(session)
        val restarted = StationsSession(context, handler)
        load(restarted)
        val state = restarted.screen.state!!
        assertEquals("yaroslavl", state.selectedRegion)
        assertEquals("Поездка", state.regionSelections(state.selectedRegion).activeName)
        assertEquals(listOf(StationEntry(90300, "Моя")), state.regionSelections(state.selectedRegion).active.entries)
        assertEquals("Ярославль", restarted.screen.catalog!!.region.name)
    }

    @Test fun revokedParkingAccessBeforeCityWriteLeavesHistoryAndFileIntact() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "stations.json")
        val session = StationsSession(context, Handler(Looper.getMainLooper()))
        load(session)
        val before = file.readText()
        var admitted = true
        session.captureAccess = { { admitted.also { admitted = false } } }
        session.selectRegion("yaroslavl")
        load(session)
        assertFalse(admitted)
        assertEquals(before, file.readText())
        assertNull(session.screen.state!!.selectedRegion)
        assertTrue(session.screen.state!!.cityVisits.isEmpty())
    }

    @Test fun queuedChoicesKeepTheirIdsAndOrderWithoutDoubleCountingCityVisits() {
        val queued = java.util.ArrayDeque<Runnable>()
        val context = RuntimeEnvironment.getApplication()
        val main = Handler(Looper.getMainLooper())
        fun open() = StationsSession(context, main, storage = { queued.add(it) }).also {
            it.load {}
            drain(queued)
        }
        val session = open()
        session.selectRegion("moskva")
        drain(queued)
        session.selectRegion("yaroslavl")
        session.selectRegion("yaroslavl")
        session.selectRegion("svetlyy-58")
        assertEquals("moskva", session.screen.state?.selectedRegion)
        assertEquals(3, queued.size)
        drain(queued)
        val state = requireNotNull(open().screen.state)
        assertEquals("svetlyy-58", state.selectedRegion)
        assertEquals(listOf(CityVisit("svetlyy-58", 1), CityVisit("yaroslavl", 1), CityVisit("moskva", 1)), state.cityVisits)

        val id = "svetlyy-58"
        session.createSelection(id, "Дорога")
        session.createSelection(id, "Поездка")
        drain(queued)
        session.activateSelection("Дорога", id)
        session.activateSelection("Поездка", id)
        assertEquals("Основной", session.screen.state?.regionSelections(id)?.activeName)
        queued.removeFirst().run()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Дорога", session.screen.state?.regionSelections(id)?.activeName)
        drain(queued)
        assertEquals("Поездка", open().screen.state?.regionSelections(id)?.activeName)
    }

    @Test fun queuedChangesInvalidateEarlierRemovalConfirmations() {
        val id = "svetlyy-58"
        val queued = java.util.ArrayDeque<Runnable>()
        val session = StationsSession(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()), storage = { queued.add(it) })
        session.load {}
        session.selectRegion(id)
        session.createSelection(id, "Б")
        drain(queued)
        fun entries() = session.screen.state!!.regionSelections(id).selections.single { it.name == "Б" }.entries
        assertTrue(entries().isEmpty())
        val station = StationEntry(97700, "Первая")
        session.addStation(id, "Б", station)
        session.deleteSelection(id, "Б") // The UI still shows an empty selection.
        drain(queued)
        assertEquals(listOf(station), entries())
        session.editStation(id, "Б", station, "Вторая")
        session.removeStation(id, "Б", station)
        drain(queued)
        assertEquals(listOf(station.copy(name = "Вторая")), entries())
        session.deleteSelection(id, "Б")
        session.deleteSelection(id, "Б")
        assertEquals(2, queued.size)
        drain(queued)
        assertEquals(listOf("Основной"), session.screen.state!!.regionSelections(id).selections.map { it.name })
    }

    @Test fun failedSelectionWritesPreserveOrderAndRetryKeepsTheRecipient() {
        val id = "svetlyy-58"
        val first = StationEntry(101200, "Первая")
        val second = StationEntry(90300, "Вторая")
        val third = StationEntry(97700, "Третья")
        val extra = StationEntry(100100, "Новая")
        val original = listOf(first, second, third)
        val primary = "Основной"
        val road = "Дорога"
        val renamed = "Поездка"
        val primaryEntries = listOf(second)
        val initialSelections = linkedMapOf(primary to primaryEntries, road to original)
        data class Operation(
            val name: String,
            val selections: Map<String, List<StationEntry>>,
            val apply: (StationsSession) -> Unit,
            val active: String = primary,
        )
        val operations = listOf(
            Operation("create", initialSelections + (renamed to emptyList()), { it.createSelection(id, renamed) }),
            Operation("rename", linkedMapOf(primary to primaryEntries, renamed to original),
                { it.renameSelection(id, road, renamed) }),
            Operation("activate", initialSelections, { it.activateSelection(road, id) }, active = road),
            Operation("add", initialSelections + (road to original + extra), { it.addStation(id, road, extra) }),
            Operation("edit", initialSelections + (road to listOf(first, second.copy(name = "Изменена"), third)),
                { it.editStation(id, road, second, "Изменена") }),
            Operation("move", initialSelections + (road to listOf(third, first, second)),
                { it.moveStation(id, road, third.frequencyKhz, first.frequencyKhz, afterNeighbor = false) }),
            Operation("remove", initialSelections + (road to listOf(first, third)),
                { it.removeStation(id, road, second) }),
            Operation("delete", mapOf(primary to primaryEntries), { it.deleteSelection(id, road) }),
        )
        for (operation in operations) {
            val queued = java.util.ArrayDeque<Runnable>()
            var contents: String? = null
            var failWrite = false
            val file = object : StationsFile {
                override fun read() = contents
                override fun writeAtomic(text: String) {
                    if (failWrite) throw java.io.IOException("Test write failure")
                    contents = text
                }
            }
            val context = RuntimeEnvironment.getApplication()
            val main = Handler(Looper.getMainLooper())
            fun open() = StationsSession(context, main, storage = { queued.add(it) }, file = file).also {
                it.load {}
                drain(queued)
            }

            val session = open()
            session.selectRegion("yaroslavl")
            session.createSelection("yaroslavl", road)
            session.addStation("yaroslavl", road, second)
            session.selectRegion(id)
            session.createSelection(id, road)
            session.addStation(id, primary, second)
            for (entry in original) session.addStation(id, road, entry)
            drain(queued)
            val originalRegions = requireNotNull(session.screen.state).regions
            session.selectRegion("yaroslavl")
            operation.apply(session)
            assertEquals(operation.name, id, session.screen.state?.selectedRegion)
            drain(queued)
            assertEquals(operation.name, "yaroslavl", session.screen.state?.selectedRegion)
            assertEquals(operation.name, originalRegions, session.screen.state?.regions)
            session.selectRegion(id)
            drain(queued)

            val before = requireNotNull(session.screen.state)
            val stored = contents
            assertEquals(operation.name, primary, before.regionSelections(id).activeName)
            assertEquals(operation.name, initialSelections.toList(),
                before.regionSelections(id).selections.map { it.name to it.entries })

            operation.apply(session)
            assertEquals(operation.name, 1, queued.size)
            assertEquals(operation.name, stored, contents)
            failWrite = true
            drain(queued)
            assertEquals(operation.name, DataIssue.SaveFailed, session.screen.dataIssue)
            assertEquals(operation.name, before, session.screen.state)
            assertEquals(operation.name, stored, contents)

            val reopened = open()
            assertEquals(operation.name, before, reopened.screen.state)
            failWrite = false
            operation.apply(reopened)
            operation.apply(reopened)
            assertEquals(operation.name, 2, queued.size)
            drain(queued)
            assertNull(operation.name, reopened.screen.dataIssue)
            val updated = requireNotNull(open().screen.state)
            assertEquals(operation.name, id, updated.selectedRegion)
            assertEquals(operation.name, before.regionSelections("yaroslavl"), updated.regionSelections("yaroslavl"))
            assertEquals(operation.name, operation.active, updated.regionSelections(id).activeName)
            assertEquals(operation.name, operation.selections.toList(),
                updated.regionSelections(id).selections.map { it.name to it.entries })


        }
    }

    @Test fun delayedEditFromOldRegionDoesNotChangeNewRegion() {
        val context = RuntimeEnvironment.getApplication()
        val entry = StationEntry(90300)
        val populated = RegionSelections.defaults().let { it.replaceActive(it.active.add(entry).value!!) }
        val initial = StationsState("moskva", mapOf("moskva" to populated, "yaroslavl" to populated))
        assertTrue(StationsRepository(AtomicStationsFile(File(context.filesDir, "stations.json"))).save(initial))
        val queued = java.util.ArrayDeque<Runnable>()
        val session = StationsSession(context, Handler(Looper.getMainLooper()), java.util.concurrent.Executor { queued.add(it) })
        session.load {}
        drain(queued)
        val oldRegionId = requireNotNull(session.screen.state!!.selectedRegion)
        assertEquals("moskva", oldRegionId)
        session.selectRegion("yaroslavl")
        session.removeStation(oldRegionId, "Основной", entry)
        // Both operations are pending while the UI still holds the Moscow snapshot.
        assertEquals("moskva", session.screen.state!!.selectedRegion)
        drain(queued)
        assertEquals(initial.copy(selectedRegion = "yaroslavl", cityVisits = listOf(CityVisit("yaroslavl", 1)),
            regionNames = mapOf("moskva" to "Москва", "yaroslavl" to "Ярославль"),
            regionAreaNames = mapOf("moskva" to "Москва", "yaroslavl" to "Ярославская область")), session.screen.state)
    }

    @Test fun delayedMoveDoesNotMoveAnotherStationAfterRemoval() {
        val context = RuntimeEnvironment.getApplication()
        val first = StationEntry(90300)
        val second = StationEntry(91000)
        val third = StationEntry(92000)
        val region = RegionSelections.defaults().let {
            it.replaceActive(it.active.add(first).value!!.add(second).value!!.add(third).value!!)
        }
        val initial = StationsState.defaults().copy(selectedRegion = "moskva", regions = StationsState.defaults().regions + ("moskva" to region))
        assertTrue(StationsRepository(AtomicStationsFile(File(context.filesDir, "stations.json"))).save(initial))
        val queued = java.util.ArrayDeque<Runnable>()
        val session = StationsSession(context, Handler(Looper.getMainLooper()), java.util.concurrent.Executor { queued.add(it) })
        session.load {}
        drain(queued)
        session.removeStation("moskva", "Основной", first)
        session.moveStation("moskva", "Основной", second.frequencyKhz, third.frequencyKhz, afterNeighbor = false)
        drain(queued)
        assertEquals(listOf(second, third), session.screen.state!!.regions.getValue("moskva").active.entries)
    }

    @Test fun queuedMoveFollowsTheVisibleNeighborAfterADeletionAndReopening() {
        val context = RuntimeEnvironment.getApplication()
        val file = AtomicStationsFile(File(context.filesDir, "stations.json"))
        val ref = SelectionRef("moskva", "Дорога")
        val entries = listOf(90300, 91000, 92000, 93000).map { StationEntry(it) }
        val original = entries.fold(StationSelection.empty(ref.name)) { selection, entry ->
            requireNotNull(selection.add(entry).value)
        }
        val active = StationSelection.empty("Основной").add(entries.first()).value!!
        val region = RegionSelections.restore(listOf(active, original), active.name)
        assertTrue(StationsRepository(file).save(StationsState(ref.regionId, mapOf(ref.regionId to region))))
        val queued = java.util.ArrayDeque<Runnable>()
        fun open() = StationsSession(context, Handler(Looper.getMainLooper()), storage = { queued.add(it) }, file = file)
            .also { it.load {}; drain(queued) }

        val session = open()
        session.edit(SelectionEdit.Remove(ref, 91000))
        session.edit(SelectionEdit.Move(ref, 90300, 92000, InsertionSide.After))
        assertEquals(2, queued.size)
        drain(queued)

        val expected = listOf(92000, 90300, 93000)
        for (loaded in listOf(session, open())) {
            val state = requireNotNull(loaded.screen.state)
            val actual = state.regionSelections(ref.regionId)
            assertEquals(ref.regionId, state.selectedRegion)
            assertEquals(active, actual.active)
            assertEquals(expected, actual.selections.single { it.name == ref.name }.entries.map { it.frequencyKhz })
        }
    }

    @Test fun queuedMoveKeepsTheSideOfARelocatedNeighborAndPreservesCurrentEntries() {
        val ref = SelectionRef("moskva", "Основной")
        val neighbor = StationEntry(90300, "Ориентир")
        val first = StationEntry(91000, "Первая")
        val moving = StationEntry(92000, "Перемещаемая", "copied-station")
        val last = StationEntry(93000, "Последняя")
        val initial = listOf(neighbor, first, moving, last).fold(RegionSelections.defaults()) { region, entry ->
            region.replaceActive(requireNotNull(region.active.add(entry).value))
        }
        var contents = StationsJson.encode(StationsState(ref.regionId, mapOf(ref.regionId to initial)))
        var writes = 0
        val file = object : StationsFile {
            override fun read() = contents
            override fun writeAtomic(text: String) {
                writes++
                contents = text
            }
        }
        val queued = java.util.ArrayDeque<Runnable>()
        val context = RuntimeEnvironment.getApplication()
        val main = Handler(Looper.getMainLooper())
        val session = StationsSession(context, main, storage = { queued.add(it) }, file = file)
        session.load {}
        drain(queued)

        session.edit(SelectionEdit.Move(ref, neighbor.frequencyKhz, last.frequencyKhz, InsertionSide.After))
        session.edit(SelectionEdit.EditName(ref, moving.frequencyKhz, "Новое имя"))
        session.edit(SelectionEdit.Move(ref, moving.frequencyKhz, neighbor.frequencyKhz, InsertionSide.Before))
        drain(queued)
        val renamed = moving.copy(name = "Новое имя")
        assertEquals(listOf(first, last, renamed, neighbor), session.activeEntries)

        val replacement = neighbor.copy(name = "Заново добавленная")
        session.edit(SelectionEdit.Remove(ref, neighbor.frequencyKhz))
        session.addStation(ref.regionId, ref.name, replacement)
        val move = SelectionEdit.Move(ref, moving.frequencyKhz, neighbor.frequencyKhz, InsertionSide.After)
        session.edit(move)
        drain(queued)
        val expected = listOf(first, last, replacement, renamed)
        assertEquals(expected, session.activeEntries)

        session.edit(SelectionEdit.Move(ref, moving.frequencyKhz, 94000, InsertionSide.After))
        drain(queued)
        assertEquals(EditIssue.NotFound, session.screen.editIssue)

        val beforeRepeat = writes
        session.edit(move)
        drain(queued)
        assertEquals(beforeRepeat, writes)
        assertNull(session.screen.editIssue)

        val reopened = StationsSession(context, main, storage = { queued.add(it) }, file = file)
        reopened.load {}
        drain(queued)
        assertEquals(expected, reopened.activeEntries)
    }

    @Test fun unknownSelectedRegionStaysActiveWithItsSelections() {
        for (schema in listOf(1, 2, 3)) {
            val context = RuntimeEnvironment.getApplication()
            val region = RegionSelections.defaults().createSelection("Дорога").value!!
            val initial = StationsState("unknown-region", mapOf("unknown-region" to region))
            var contents = org.json.JSONObject(StationsJson.encode(initial)).put("schema", schema).toString()
            val file = object : StationsFile {
                override fun read() = contents
                override fun writeAtomic(text: String) { contents = text }
            }
            val queued = java.util.ArrayDeque<Runnable>()
            val session = StationsSession(context, Handler(Looper.getMainLooper()),
                java.util.concurrent.Executor { queued.add(it) }, file)
            session.load {}
            drain(queued)
            assertFalse(session.screen.recovered)
            assertEquals("unknown-region", session.screen.state!!.selectedRegion)
            assertEquals(initial.regions, session.screen.state!!.regions)
            assertTrue(session.activeEntries.isEmpty())
            session.selectRegion("yaroslavl")
            drain(queued)
            assertEquals("yaroslavl", session.screen.state!!.selectedRegion)
            session.createSelection("yaroslavl", "Поездка")
            drain(queued)
            assertEquals(listOf("Основной", "Поездка"),
                session.screen.state!!.regionSelections("yaroslavl").selections.map { it.name })
            assertEquals(region, StationsJson.decode(contents).regions.getValue("unknown-region"))
            session.selectRegion("unknown-region")
            drain(queued)
            assertEquals("unknown-region", session.screen.state!!.selectedRegion)
        }
    }

    private fun drain(queued: java.util.ArrayDeque<Runnable>) {
        while (queued.isNotEmpty()) queued.removeFirst().run()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun load(session: StationsSession) {
        val loaded = CountDownLatch(1)
        session.load { loaded.countDown() }
        assertTrue("Storage queue did not complete", loaded.await(5, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
    }
}
