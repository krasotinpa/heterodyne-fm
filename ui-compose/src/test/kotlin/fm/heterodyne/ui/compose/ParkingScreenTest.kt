package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1600dp-h800dp-land")
class ParkingScreenTest {
    @Test fun createSelectsTheNewEditorOnlyAfterPublicationAndKeepsPlaybackSelection() {
        val a = SelectionView("Основной", listOf(station(97700, "Маяк")))
        val b = SelectionView("FM-B", emptyList())
        val screen = mutableStateOf(stationsView(entries = a.entries))
        val edits = mutableListOf<SelectionEdit>()
        compose.setContent {
            ParkingScreen(parking(screen.value)) {
                if (it is RadioAction.Edit && it.change != SelectionEdit.ClearIssue) edits.add(it.change)
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Создать").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement(b.name)
        compose.onNodeWithText("Создать подборку").performClick()
        compose.onNodeWithText("Отмена").assertIsNotEnabled()
        assertEquals(listOf(SelectionEdit.Create(SelectionRef("moskva", b.name))), edits)
        compose.runOnIdle { screen.value = screen.value.copy(selections = listOf(a, b)) }
        compose.onNodeWithText(b.name).assertIsSelected()
        compose.onNodeWithText("Активная Подборка: Основной", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Подборка: FM-B").assertIsDisplayed()
        compose.onNodeWithText("Сделать активной").assertIsEnabled()
        assertEquals(1, edits.size)
    }

    @Test fun renameFollowsPublicationWithoutChangingTheActiveSelection() {
        val a = SelectionView("Основной", emptyList())
        val b = SelectionView("Дорога", listOf(station(90300)))
        val screen = mutableStateOf(stationsView().copy(selections = listOf(a, b)))
        val requests = mutableListOf<SelectionEdit.Rename>()
        compose.setContent {
            ParkingScreen(parking(screen.value)) { action ->
                ((action as? RadioAction.Edit)?.change as? SelectionEdit.Rename)?.let(requests::add)
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText(b.name).performClick()
        compose.onNodeWithText("Переименовать").performClick()
        compose.onNodeWithTag("selection-name").assertTextEquals(b.name).performTextReplacement("Новая")
        compose.onNodeWithText("Сохранить имя").performClick()
        compose.onNodeWithText("Сохранить имя").assertIsNotEnabled()
        assertEquals(listOf(SelectionEdit.Rename(SelectionRef("moskva", b.name), "Новая")), requests)
        compose.runOnIdle { screen.value = screen.value.copy(selections = listOf(a, b.copy(name = "Новая"))) }
        compose.onNodeWithText("Новая").assertIsSelected()
        compose.onNodeWithText("Сделать активной").assertIsEnabled()
        compose.onNodeWithTag("station:90300").assertIsDisplayed()
    }

    @Test fun deletionIsRejectedBetweenPublicationAndRedraw() {
        val b = SelectionView("В дороге", listOf(station(97700, "Первая")))
        val data = stationsView().let { it.copy(selections = it.selections + b) }
        val sends = mutableListOf<SelectionEdit>()
        val radio = object : RadioUi {
            override val state = MutableStateFlow(parking(data))
            override suspend fun dispatch(action: RadioAction): Admission {
                if (action is RadioAction.Edit && action.change != SelectionEdit.ClearIssue) sends.add(action.change)
                return Admission.Accepted
            }
        }
        compose.setContent { RadioContent(radio) }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText(b.name).performClick()
        for (removeStation in listOf(false, true)) {
            if (removeStation) compose.onNodeWithContentDescription("Удалить Станцию Первая").performClick()
            else compose.onNodeWithText("Удалить Подборку").performClick()
            val confirm = compose.onNodeWithText("Подтвердить удаление")
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            // A newer snapshot exists, but the old confirmation is still on screen in this frame.
            compose.runOnIdle {
                val changed = b.copy(entries = b.entries + station(if (removeStation) 99000 else 101200))
                radio.state.value = parking(data.copy(selections = listOf(data.selections.first(), changed)))
                confirm()
            }
            compose.onNodeWithText("Подтвердить удаление").assertDoesNotExist()
            assertTrue(sends.toString(), sends.isEmpty())
        }
        compose.onNodeWithText("Удалить Подборку").performClick()
        compose.onNodeWithText("Удалить подборку «В дороге»? Станций: 2").assertIsDisplayed()
        compose.onNodeWithText("Подтвердить удаление").performClick()
        assertEquals(listOf(SelectionEdit.Delete(SelectionRef("moskva", b.name))), sends)
    }

    @Test fun cityChangeInvalidatesDeletionEvenWhenSelectionsLookIdentical() {
        val station = station(97700, "Первая")
        val data = stationsView(entries = listOf(station))
        val removals = mutableListOf<SelectionEdit.Remove>()
        val radio = object : RadioUi {
            override val state = MutableStateFlow(parking(data))
            override suspend fun dispatch(action: RadioAction): Admission {
                ((action as? RadioAction.Edit)?.change as? SelectionEdit.Remove)?.let(removals::add)
                return Admission.Accepted
            }
        }
        compose.setContent { RadioContent(radio) }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithContentDescription("Удалить Станцию Первая").performClick()
        val confirm = compose.onNodeWithText("Подтвердить удаление")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle {
            radio.state.value = parking(data.copy(activeRegionId = "yaroslavl"))
            confirm()
        }
        compose.onNodeWithText("Подтвердить удаление").assertDoesNotExist()
        assertTrue(removals.toString(), removals.isEmpty())

        compose.onNodeWithContentDescription("Удалить Станцию Первая").performClick()
        compose.onNodeWithText("Подтвердить удаление").performClick()
        assertEquals(listOf(SelectionEdit.Remove(SelectionRef("yaroslavl", "Основной"), station.frequencyKhz)), removals)
    }

    @Test fun recreatingParkingDropsBothUnconfirmedRemovals() {
        val removalActions = mutableListOf<SelectionEdit>()
        val data = stationsView(entries = listOf(station(97700, "Первая"))).let {
            it.copy(selections = it.selections + SelectionView("Дорога", emptyList()))
        }
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            ParkingScreen(parking(data)) { action ->
                val change = (action as? RadioAction.Edit)?.change
                if (change is SelectionEdit.Remove || change is SelectionEdit.Delete) removalActions.add(change)
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        val buttons = listOf(hasContentDescription("Удалить Станцию Первая"), hasText("Удалить Подборку"))
        for (button in buttons) {
            compose.onNode(button).performClick()
            compose.onNodeWithText("Подтвердить удаление").assertIsDisplayed()

            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText("Подборки").performClick()
            compose.onNodeWithText("Подтвердить удаление").assertDoesNotExist()
            compose.onNodeWithTag("station:97700").assertIsDisplayed()
            compose.onNodeWithText("Дорога").assertIsDisplayed()
            assertTrue(removalActions.isEmpty())
        }
    }

    @Test fun cancelledAndRecreatedFormsDispatchNoSelectionEdits() {
        val actions = mutableListOf<SelectionEdit>()
        val data = stationsView(entries = listOf(station(97700, "Первая")))
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            ParkingScreen(parking(data)) { action ->
                (action as? RadioAction.Edit)?.change?.takeUnless { it == SelectionEdit.ClearIssue }?.let(actions::add)
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        val forms = listOf(
            hasText("Создать") to "selection-name",
            hasText("Переименовать") to "selection-name",
            hasText("Добавить Станцию") to "station-name",
            hasTestTag("station:97700") to "station-name",
        )
        for ((open, field) in forms) {
            compose.onNode(open).performClick()
            compose.onNodeWithTag(field).performTextReplacement("Черновик")
            compose.onNodeWithText("Отмена").performClick()
            compose.onNodeWithTag(field).assertDoesNotExist()
            compose.onNode(open).performClick()
            compose.onNodeWithTag(field).performTextReplacement("Черновик")
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText("Подборки").performClick()
            compose.onNodeWithTag(field).assertDoesNotExist()
            assertTrue(actions.toString(), actions.isEmpty())
        }
    }

    @Test fun formsFromOldFrameKeepTheirCityAndSelection() {
        val actions = mutableListOf<SelectionEdit>()
        val data = stationsView(entries = listOf(station(97700, "Первая")))
        val screen = mutableStateOf(parking(data))
        compose.setContent {
            ParkingScreen(screen.value) { action ->
                (action as? RadioAction.Edit)?.change?.takeUnless { it == SelectionEdit.ClearIssue }?.let(actions::add)
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        val ref = SelectionRef("moskva", "Основной")
        val forms = listOf(
            hasText("Создать") to SelectionEdit.Create(SelectionRef("moskva", "Черновик")),
            hasText("Переименовать") to SelectionEdit.Rename(ref, "Черновик"),
            hasText("Добавить Станцию") to SelectionEdit.Add(ref, station(101200, "Черновик")),
            hasTestTag("station:97700") to SelectionEdit.EditName(ref, 97700, "Черновик"),
        )
        for ((open, expected) in forms) {
            compose.onNode(open).performClick()
            val selectionForm = expected is SelectionEdit.Create || expected is SelectionEdit.Rename
            compose.onNodeWithTag(if (selectionForm) "selection-name" else "station-name").performTextReplacement("Черновик")
            if (expected is SelectionEdit.Add) compose.onNodeWithTag("station-frequency").performTextReplacement("101,2")
            val label = when (expected) {
                is SelectionEdit.Create -> "Создать подборку"
                is SelectionEdit.Rename -> "Сохранить имя"
                else -> "Сохранить Станцию"
            }
            val submit = compose.onNodeWithText(label).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            compose.runOnIdle {
                screen.value = parking(data.copy(activeRegionId = "yaroslavl"))
                submit()
            }
            assertEquals(expected, actions.last())
            compose.onNodeWithText(label).assertDoesNotExist()
            compose.runOnIdle { screen.value = parking(data) }
        }
        assertEquals(forms.map { it.second }, actions)
    }

    @Test fun activationFromOldFrameKeepsItsCityAndSelection() {
        val data = stationsView().let { it.copy(selections = it.selections + SelectionView("Дорога", emptyList())) }
        val screen = mutableStateOf(parking(data))
        val activations = mutableListOf<RadioAction.ActivateSelection>()
        compose.setContent {
            ParkingScreen(screen.value) { action ->
                if (action is RadioAction.ActivateSelection) activations.add(action)
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Дорога").performClick()
        val activate = compose.onNodeWithText("Сделать активной").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle {
            screen.value = parking(data.copy(activeRegionId = "yaroslavl"))
            activate()
        }
        assertEquals(listOf(RadioAction.ActivateSelection("moskva", "Дорога")), activations)
        compose.onNodeWithText("Дорога").performClick()
        compose.onNodeWithText("Сделать активной").performClick()
        assertEquals(RadioAction.ActivateSelection("yaroslavl", "Дорога"), activations.last())
    }

    @Test fun deletingOnlyTheConfirmedSelectionRequiresItsNameAndCount() {
        val ref = SelectionRef("moskva", "Дорога")
        val second = SelectionView(ref.name, listOf(station(90300, "Одна"), station(97700, "Две")))
        val state = stationsView()
        val stations = mutableStateOf(state.copy(selections = state.selections + second))
        val actions = mutableListOf<RadioAction>()
        compose.setContent { ParkingScreen(parking(stations.value), send = actions::add) }
        compose.runOnIdle { assertTrue(actions.isEmpty()) }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText(ref.name).performClick()
        compose.onNodeWithText("Удалить Подборку").performClick()
        compose.onNodeWithText("Удалить подборку «Дорога»? Станций: 2").assertIsDisplayed()
        compose.onNodeWithText("Отмена").performClick()
        assertTrue(actions.none { (it as? RadioAction.Edit)?.change is SelectionEdit.Delete })
        compose.onNodeWithText("Удалить Подборку").performClick()
        compose.onNodeWithText("Подтвердить удаление").performClick()
        assertEquals(listOf(RadioAction.Edit(SelectionEdit.Delete(ref))),
            actions.filterNot { it == RadioAction.Edit(SelectionEdit.ClearIssue) })
        compose.runOnIdle { stations.value = state }
        compose.onNodeWithText("Удалить Подборку").assertIsNotEnabled()
    }

    @Test fun stationRemovalCanBeUndoneBeforeWritingAndIsInvalidatedByListChanges() {
        val entry = station(90300, "Одна")
        val stations = mutableStateOf(stationsView(entries = listOf(entry)))
        val removed = mutableListOf<SelectionEdit.Remove>()
        compose.setContent { ParkingScreen(parking(stations.value)) {
            ((it as? RadioAction.Edit)?.change as? SelectionEdit.Remove)?.let(removed::add)
        } }
        compose.onNodeWithText("Подборки").performClick()
        val remove = compose.onNodeWithContentDescription("Удалить Станцию Одна")
        remove.performClick()
        compose.onNodeWithText("Отменить удаление").performClick()
        compose.onNodeWithTag("station:90300").assertIsDisplayed()
        assertTrue(removed.isEmpty())
        remove.performClick()
        compose.runOnIdle { stations.value = stationsView(entries = listOf(entry, station(97700))) }
        compose.onNodeWithText("Подтвердить удаление").assertDoesNotExist()
        assertTrue(removed.isEmpty())
        remove.performClick()
        compose.onNodeWithText("Подтвердить удаление").performClick()
        assertEquals(listOf(SelectionEdit.Remove(SelectionRef("moskva", "Основной"), 90300)), removed)
    }

    @Test fun developerCanReadDiagnosticsWithoutModuleSettingsOrMeasurements() {
        val audio = AudioMetrics(null, null, null, null, null, null, null, null, null)
        val detail = DeveloperDetail(emptySet(), emptyList(), null, audio, emptyList(), null, null)
        val snapshot = parking(settings = sampleSettings.copy(transitionSignal = null, seekLimitSeconds = null),
            diagnostics = sampleDiagnostics.copy(developerEnabled = true, detail = detail),
            profiles = listOf(testOption), selected = testOption.id)
        compose.setContent { ParkingScreen(snapshot) {} }
        compose.onNodeWithText("Сервис").performClick()
        compose.onNodeWithText("Режим разработчика").performClick()
        compose.onNodeWithText("Показания").assertExists()
        compose.onNodeWithText("Звук: байты —", substring = true).assertExists()
        compose.onAllNodesWithText("null", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Повысить частоту · TUNEDOWN").assertIsNotEnabled()
    }

    @Test fun catalogUpdateIsManualAndShowsBusyAndResult() {
        val screen = mutableStateOf(stationsView())
        val mode = mutableStateOf(ScreenMode.Parking)
        var requests = 0
        compose.setContent {
            ParkingScreen(parking(screen.value).copy(mode = mode.value, moving = true)) { if (it == RadioAction.UpdateCatalog) requests++ }
        }
        assertEquals(0, requests)
        compose.onNodeWithText("Справочник").performClick()
        compose.onNodeWithText("Обновить Справочник").performScrollTo().performClick()
        assertEquals(1, requests)
        compose.runOnIdle { screen.value = screen.value.copy(catalogUpdate = CatalogUpdate.InProgress) }
        compose.onNodeWithText("Обновление Справочника…").assertIsNotEnabled()
        compose.runOnIdle { screen.value = screen.value.copy(catalogUpdate = CatalogUpdate.NoUpdate) }
        compose.onNodeWithText("Нет обновлений").assertExists()
        // A single visit remains open despite motion until the host revokes access.
        compose.onNodeWithText("Обновить Справочник").assertIsEnabled()
        compose.runOnIdle { mode.value = ScreenMode.Efir }
        compose.onNodeWithText("Обновить Справочник").assertDoesNotExist()
    }

    @Test fun formsShowAndSaveToTheirOwnRecipients() {
        val entries = (87500..89200 step 100).map { station(it, "Станция $it") }
        val a = SelectionView("Основной", entries)
        val b = SelectionView("В дороге", entries)
        val screen = mutableStateOf(stationsView().copy(selections = listOf(a, b)))
        val adds = mutableListOf<SelectionEdit.Add>()
        compose.setContent {
            ParkingScreen(parking(screen.value, station(90300))) { action ->
                val change = (action as? RadioAction.Edit)?.change as? SelectionEdit.Add ?: return@ParkingScreen
                adds.add(change)
                screen.value = screen.value.copy(selections = screen.value.selections.map {
                    if (it.name == change.selection.name) it.copy(entries = it.entries + change.station) else it
                })
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText(b.name).performClick()
        fun save(target: String, name: String) {
            compose.onNodeWithText("Сохранить в «$target»").assertIsDisplayed()
            compose.onNodeWithTag("station-name").performTextReplacement(name)
            compose.onNodeWithText("Сохранить Станцию").assert(hasText("в «$target»")).performClick()
            compose.onNodeWithTag("station-name").assertDoesNotExist()
            compose.onNodeWithText("Подборка: $target").assertIsDisplayed()
        }
        compose.onNodeWithText("Добавить Станцию").performClick()
        compose.onNodeWithTag("station-frequency").performTextReplacement("101,2")
        save(b.name, "Ручная")
        compose.onNodeWithTag("station:101200").assertIsDisplayed()
        compose.onNodeWithText("Сохранить текущую частоту").performClick()
        save(a.name, "Текущая")
        compose.onNodeWithTag("station:90300").assertIsDisplayed()
        assertEquals(listOf(SelectionEdit.Add(SelectionRef("moskva", b.name), station(101200, "Ручная")),
            SelectionEdit.Add(SelectionRef("moskva", a.name), station(90300, "Текущая"))), adds)
    }

    @Test fun stationFormClosesAfterSuccessfulAddCurrentFrequencyAndRename() {
        val screen = mutableStateOf(stationsView())
        compose.setContent {
            ParkingScreen(parking(screen.value, confirmed = station(102000))) { action ->
                val change = (action as? RadioAction.Edit)?.change
                val selection = screen.value.selections.single()
                val entries = when (change) {
                    is SelectionEdit.Add -> selection.entries + change.station
                    is SelectionEdit.EditName -> selection.entries.map {
                        if (it.frequencyKhz == change.frequencyKhz) it.copy(name = change.newName) else it
                    }
                    else -> selection.entries
                }
                screen.value = screen.value.copy(selections = listOf(selection.copy(entries = entries)))
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Добавить Станцию").performClick()
        compose.onNodeWithTag("station-name").performTextReplacement("Новая")
        compose.onNodeWithTag("station-frequency").performTextReplacement("101,7")
        compose.onNodeWithText("Сохранить Станцию").performClick()
        compose.onNodeWithTag("station-name").assertDoesNotExist()
        compose.onNodeWithText("Сохранить текущую частоту").performClick()
        compose.onNodeWithTag("station-name").performTextReplacement("Текущая")
        compose.onNodeWithText("Сохранить Станцию").performClick()
        compose.onNodeWithTag("station-name").assertDoesNotExist()
        compose.onNodeWithTag("station:101700").performClick()
        compose.onNodeWithTag("station-name").performTextReplacement("Новое имя")
        compose.onNodeWithText("Сохранить Станцию").performClick()
        compose.onNodeWithTag("station-name").assertDoesNotExist()
        compose.onNodeWithTag("station:101700").assertTextContains("Новое имя").assertTextContains("101,7 МГц")
    }

    @Test fun currentFrequencyPreservesKhzAndRejectsFrequencyOutsideStep() {
        val added = mutableListOf<StationView>()
        compose.setContent {
            ParkingScreen(parking(confirmed = station(101750))) { action ->
                ((action as? RadioAction.Edit)?.change as? SelectionEdit.Add)?.let { added.add(it.station) }
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Сохранить текущую частоту").performClick()
        compose.onNodeWithTag("station-frequency").assertTextEquals("101,750")
        compose.onNodeWithTag("station-name").performTextReplacement("Моя")
        compose.onNodeWithText("Сохранить Станцию").performClick()
        compose.onNodeWithText("Введите FM-частоту 87,5–108,0 МГц с шагом 0,1").assertIsDisplayed()
        compose.onNodeWithTag("station-name").assertIsDisplayed()
        assertEquals(emptyList<StationView>(), added)
    }

    @Test
    @Config(qualifiers = "w935dp-h720dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun invalidFrequencyAndFormActionsFitAboveTheKeyboard() {
        val availableHeight = mutableStateOf(648.dp)
        val target = SelectionView("В дороге", emptyList())
        val data = stationsView().let { it.copy(selections = it.selections + target) }
        val added = mutableListOf<SelectionEdit.Add>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) {
                Box(Modifier.height(availableHeight.value)) {
                    ParkingScreen(parking(data)) { action ->
                        ((action as? RadioAction.Edit)?.change as? SelectionEdit.Add)?.let(added::add)
                    }
                }
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText(target.name).performClick()
        compose.onNodeWithText("Добавить Станцию").performClick()
        compose.onNodeWithTag("station-name").performTextReplacement("Маяк")
        val field = compose.onNodeWithTag("station-frequency")
        field.performClick().performTextReplacement("200,0")
        compose.runOnIdle { availableHeight.value = 192.dp }
        val save = compose.onNodeWithText("Сохранить Станцию")
        save.performClick()
        field.assertIsFocused().assertTextEquals("200,0")
        val error = compose.onNodeWithText("Введите FM-частоту 87,5–108,0 МГц с шагом 0,1")
        val layout = mutableListOf<TextLayoutResult>()
        error.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        val result = layout.single()
        val lastLine = result.lineCount - 1
        assertEquals("The last visible character is the final digit of the step",
            result.layoutInput.text.length, result.getLineEnd(lastLine, visibleEnd = true))
        assertTrue("The whole frequency error fits above the keyboard",
            result.getLineBottom(lastLine) <= result.size.height)
        val requiredNodes = listOf(error, save, compose.onNodeWithText("Отмена"), compose.onNodeWithText("Сохранить в «В дороге»"),
            compose.onNodeWithText("Частота, МГц"), compose.onNodeWithText("Имя Станции"), field)
        for (node in requiredNodes) {
            node.assertIsDisplayed()
            val bounds = node.getUnclippedBoundsInRoot()
            assertEquals((bounds.bottom - bounds.top).value, node.fetchSemanticsNode().boundsInRoot.height, 1f)
        }
        assertEquals(emptyList<SelectionEdit.Add>(), added)
    }

    @Test fun stationDialogKeepsItsFocusedFieldWhenTheHostResizes() {
        val availableHeight = mutableStateOf(720.dp)
        compose.setContent {
            Box(Modifier.height(availableHeight.value)) {
                ParkingScreen(parking(stationsView())) {}
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Добавить Станцию").performClick()
        val field = compose.onNode(hasTestTag("station-name") and hasAnyAncestor(isDialog()))
        field.performClick().performTextReplacement("Маяк")
        field.assertIsFocused()
        compose.runOnIdle { availableHeight.value = 310.dp }
        field.assertIsFocused().assertTextEquals("Маяк")
    }

    @Test fun invalidFrequencyKeepsTheCursorAndBothSeparatorsWorkAtFmLimits() {
        val added = mutableListOf<Int>()
        compose.setContent {
            ParkingScreen(parking(stationsView())) { action ->
                val change = (action as? RadioAction.Edit)?.change
                if (change is SelectionEdit.Add) added.add(change.station.frequencyKhz)
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Добавить Станцию").performClick()
        compose.onNodeWithText("87,5–108,0 МГц · шаг 0,1 · точка или запятая").assertIsDisplayed()
        compose.onNodeWithTag("station-name").performTextReplacement("Тест")
        val field = compose.onNodeWithTag("station-frequency")
        val save = compose.onNodeWithText("Сохранить Станцию")
        field.performClick().performTextReplacement("200,0")
        save.performClick()
        field.assertIsFocused().assertTextEquals("200,0")
        compose.onNodeWithText("Введите FM-частоту 87,5–108,0 МГц с шагом 0,1").assertIsDisplayed()
        for (text in listOf("87,5", "99.3", "108,0")) {
            field.performTextReplacement(text)
            save.performClick()
        }
        assertEquals(listOf(87500, 99300, 108000), added)
    }

    @Test fun stationFormAddsNamedMhzFrequencyAndEditsOnlyName() {
        val entry = station(90300, "Прежнее")
        val state = stationsView(entries = listOf(entry))
        val added = mutableListOf<StationView>()
        val edited = mutableListOf<SelectionEdit.EditName>()
        compose.setContent {
            ParkingScreen(parking(state, confirmed = entry)) { action ->
                when (val change = (action as? RadioAction.Edit)?.change) {
                    is SelectionEdit.Add -> added.add(change.station)
                    is SelectionEdit.EditName -> edited.add(change)
                    else -> Unit
                }
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Добавить Станцию").performClick()
        compose.onNodeWithTag("station-name").assertTextEquals("")
        compose.onNodeWithTag("station-frequency").assertTextEquals("")
        compose.onNodeWithText("Сохранить Станцию").performClick()
        compose.onNodeWithText("Введите имя Станции: от 1 до 32 символов").assertIsDisplayed()
        compose.onNodeWithTag("station-name").performTextReplacement("я".repeat(33))
        compose.onNodeWithText("Сохранить Станцию").performClick()
        compose.onNodeWithText("Введите имя Станции: от 1 до 32 символов").assertIsDisplayed()
        compose.onNodeWithTag("station-name").performTextReplacement("  Новая  ")
        for (invalid in listOf("", "87,4", "108,1", "101,75", "текст")) {
            compose.onNodeWithTag("station-frequency").performTextReplacement(invalid)
            compose.onNodeWithText("Сохранить Станцию").performClick()
            compose.onNodeWithText("Введите FM-частоту 87,5–108,0 МГц с шагом 0,1").assertIsDisplayed()
        }
        compose.onNodeWithTag("station-frequency").performTextReplacement("101,7")
        compose.onNodeWithText("Сохранить Станцию").performClick()
        assertEquals(listOf(StationView(101700, "Новая")), added)
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithTag("station:90300").performClick()
        compose.onNodeWithTag("station-name").assertTextEquals("Прежнее").performTextReplacement("  Моё  ")
        compose.onNodeWithTag("station-frequency").assertTextEquals("90,3").assertIsNotEnabled()
        compose.onNodeWithText("Сохранить Станцию").performClick()
        assertEquals(listOf(SelectionEdit.EditName(SelectionRef("moskva", "Основной"), 90300, "Моё")), edited)
    }

    @Test fun saveCurrentFrequencyRequiresNameAndShowsDuplicateInForm() {
        val entry = StationView(101700, "Имя из эфира")
        val added = mutableListOf<StationView>()
        val screen = mutableStateOf(stationsView())
        compose.setContent {
            ParkingScreen(parking(screen.value, confirmed = entry)) { action ->
                when (val change = (action as? RadioAction.Edit)?.change) {
                    is SelectionEdit.Add -> {
                        added.add(change.station)
                        screen.value = screen.value.copy(editIssue = EditIssue.DuplicateFrequency)
                    }
                    SelectionEdit.ClearIssue -> screen.value = screen.value.copy(editIssue = null)
                    else -> Unit
                }
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Сохранить текущую частоту").performClick()
        assertEquals(emptyList<StationView>(), added)
        compose.onNodeWithTag("station-frequency").assertTextEquals("101,7")
        compose.onNodeWithTag("station-name").assertTextEquals("")
        compose.onNodeWithText("Сохранить Станцию").performClick()
        compose.onNodeWithText("Введите имя Станции: от 1 до 32 символов").assertIsDisplayed()
        compose.onNodeWithTag("station-name").performTextReplacement("Моя")
        compose.onNodeWithText("Сохранить Станцию").performClick()
        compose.onNodeWithText("Частота уже есть в Подборке").assertIsDisplayed()
        compose.onNodeWithTag("station-name").assertIsDisplayed()
        compose.onNodeWithTag("station-frequency").performTextReplacement("102,0")
        compose.onNodeWithText("Частота уже есть в Подборке").assertDoesNotExist()
        assertEquals(listOf(StationView(101700, "Моя")), added)
    }


    @Test fun nameErrorAppearsBelowFieldAndClearsOnInputAndSelectionChange() {
        val state = stationsView().let { it.copy(selections = it.selections + SelectionView("Дорога", emptyList())) }
        val screen = mutableStateOf(state)
        compose.setContent {
            ParkingScreen(parking(screen.value)) { action ->
                when ((action as? RadioAction.Edit)?.change) {
                    is SelectionEdit.Rename -> screen.value = screen.value.copy(editIssue = EditIssue.DuplicateName)
                    SelectionEdit.ClearIssue -> screen.value = screen.value.copy(editIssue = null)
                    else -> Unit
                }
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Дорога").performClick()
        compose.onNodeWithText("Переименовать").performClick()
        compose.onNodeWithTag("selection-name").performTextReplacement("Основной")
        compose.onNodeWithText("Сохранить имя").performClick()
        val error = compose.onNodeWithText("Подборка с таким именем уже есть")
        error.assertIsDisplayed()
        val fieldBounds = compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        assertEquals(true, error.fetchSemanticsNode().boundsInRoot.top >= fieldBounds.bottom)
        compose.onNode(hasSetTextAction()).performTextReplacement("Новое имя")
        error.assertDoesNotExist()
        compose.onNodeWithText("Сохранить имя").performClick()
        error.assertIsDisplayed()
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText("Основной").performClick()
        error.assertDoesNotExist()
    }

    @Test fun nameErrorClearsWhenLeavingSelections() {
        val screen = mutableStateOf(stationsView())
        compose.setContent {
            ParkingScreen(parking(screen.value)) { action ->
                when ((action as? RadioAction.Edit)?.change) {
                    is SelectionEdit.Rename -> screen.value = screen.value.copy(editIssue = EditIssue.DuplicateName)
                    SelectionEdit.ClearIssue -> screen.value = screen.value.copy(editIssue = null)
                    else -> Unit
                }
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Переименовать").performClick()
        compose.onNodeWithTag("selection-name").performTextReplacement("Ошибка")
        compose.onNodeWithText("Сохранить имя").performClick()
        compose.onNodeWithText("Подборка с таким именем уже есть").assertIsDisplayed()
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText("Приём и звук").performClick()
        compose.runOnIdle { assertEquals(null, screen.value.editIssue) }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Подборка с таким именем уже есть").assertDoesNotExist()
    }

    @Test fun scaleMarkerSettingSelectsEveryShapeImmediately() {
        val marker = mutableStateOf(ScaleMarker.Pin)
        compose.setContent {
            ParkingScreen(parking(settings = sampleSettings.copy(scaleMarker = marker.value))) { action ->
                val change = (action as? RadioAction.ChangeSetting)?.change
                if (change is SettingChange.Marker) marker.value = change.value
            }
        }
        compose.onNodeWithText("Вид").performClick()
        compose.onNodeWithTag("scale-marker-options").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Булавка").assertIsSelected()
        ScaleMarker.entries.forEach { shape ->
            compose.onNodeWithText(shape.title).performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
            assertEquals(shape, marker.value)
        }
    }

    @Test fun receiverChoiceHidesModuleSettingsAndSelectsReceiver() {
        val selected = mutableStateOf(testOption.id)
        compose.setContent {
            ParkingScreen(parking(profiles = listOf(moduleOption, testOption), selected = selected.value,
                settings = if (selected.value == moduleOption.id) sampleSettings else sampleSettings.copy(seekLimitSeconds = null, transitionSignal = null))) { action ->
                val change = (action as? RadioAction.ChangeSetting)?.change
                if (change is SettingChange.Receiver) selected.value = change.id
            }
        }
        compose.onNodeWithText("Приём и звук").performClick()
        compose.onNodeWithText("Предел Поиска").assertDoesNotExist()
        compose.onNodeWithText("Сигнал Перехода").assertDoesNotExist()
        compose.onNodeWithContentDescription("Тестовый приёмник").assertIsSelected()
        compose.onNodeWithContentDescription("Модуль").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("Предел Поиска").performScrollTo().assertIsDisplayed()
    }

    @Test fun singleKindHasNoReceiverSettingsSection() {
        compose.setContent {
            ParkingScreen(parking()) {}
        }
        compose.onNodeWithText("Приём и звук").performClick()
        compose.onNodeWithText("Приёмник").assertDoesNotExist()
    }
    @get:Rule val compose = createComposeRule()

    @Test fun settingsOmitParkButtonAppearanceInBothSemanticsTrees() {
        val actions = mutableListOf<RadioAction>()
        compose.setContent {
            ParkingScreen(parking(settings = sampleSettings.copy(parkShowLabel = false, parkLargeIcon = true))) { actions.add(it) }
        }
        compose.onNodeWithText("Вид").performClick()
        for (unmerged in listOf(false, true)) {
            listOf("Кнопка «Стоянка»", "Подпись", "Размер пиктограммы").forEach {
                compose.onNodeWithText(it, useUnmergedTree = unmerged).assertDoesNotExist()
            }
        }
        compose.runOnIdle { assertTrue(actions.isEmpty()) }
    }

    @Test fun settingsSelectTransitionSignal() {
        val method = mutableStateOf(SignalChoice.Tone)
        compose.setContent {
            HeterodyneTheme(ResolvedTheme.Dark) {
                ParkingScreen(parking(settings = sampleSettings.copy(transitionSignal = method.value))) { action ->
                val change = (action as? RadioAction.ChangeSetting)?.change
                if (change is SettingChange.TransitionSignal) method.value = change.value
            }
            }
        }
        compose.onNodeWithText("Приём и звук").performClick()
        compose.onNodeWithText("Сигнал Перехода").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Тон").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Выключено").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("Тон").performClick().assertIsSelected()
        compose.onNodeWithText("Звук клавиши").performClick().assertIsSelected()
        compose.onNodeWithText("Тишина").performClick().assertIsSelected()
    }

    @Test fun menuOffersRegionsAndAboutWithSafeSourceLink() {
        val regions = listOf("moskva" to "Москва", "yaroslavl" to "Ярославль").map { (id, name) ->
            RegionView(id, name, false)
        }
        val selected = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides object : UriHandler {
                override fun openUri(uri: String) { throw android.content.ActivityNotFoundException() }
            }) {
                ParkingScreen(parking(stationsView().copy(regionIndex = RegionIndex(regions),
                    catalogSource = CatalogSourceView("vcfm.ru", "https://vcfm.ru/")))) {
                    if (it is RadioAction.SelectRegion) selected.add(it.id)
                }
            }
        }
        compose.onNodeWithTag("parking-menu").assertWidthIsEqualTo(255.dp)
        compose.onNodeWithText("← Эфир").assertHeightIsEqualTo(60.dp)
        compose.onNodeWithText("Нет связи").assertIsDisplayed()
        compose.onNodeWithText("Режим разработчика").assertDoesNotExist()
        listOf("Подборки", "Приём и звук", "Вид", "Доступ", "Сервис").forEach {
            compose.onNodeWithText(it).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        compose.onNodeWithText("Выбрать город").performScrollTo().performClick()
        compose.onNodeWithText("Москва ✓").assertIsSelected()
        compose.onNodeWithText("Ярославль").performClick()
        assertEquals(listOf("yaroslavl"), selected)
        compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("Сервис").performClick()
        compose.onNodeWithText("О приложении").performClick()
        compose.onNodeWithText("Версия test-version").assertIsDisplayed()
        compose.onNodeWithText("Источник: vcfm.ru ↗").performClick()
        compose.onNodeWithText("Нет приложения для открытия ссылки").assertIsDisplayed()
    }

    @Test fun appearanceKeepsThemeAndMarkerActionsWithoutExposingTheSavedPalette() {
        val theme = mutableStateOf(ThemeChoice.Auto)
        val marker = mutableStateOf(ScaleMarker.Pin)
        val savedPalette = mutableStateOf(Palette.Coral)
        val changes = mutableListOf<SettingChange>()
        compose.setContent {
            RadioSnapshot(parking(settings = sampleSettings.copy(
                theme = theme.value, scaleMarker = marker.value, palette = savedPalette.value,
            )), { action ->
                (action as? RadioAction.ChangeSetting)?.change?.let {
                    changes.add(it)
                    when (it) {
                        is SettingChange.Theme -> theme.value = it.value
                        is SettingChange.Marker -> marker.value = it.value
                        else -> Unit
                    }
                }
            })
        }
        compose.onNodeWithText("Вид").performClick()
        compose.onNode(hasText("Вид") and hasClickAction()).assertIsSelected()
        compose.onNodeWithText("Авто").performScrollTo().assertIsSelected()
        for (palette in Palette.entries) {
            compose.runOnIdle { savedPalette.value = palette }
            (listOf("Палитра") + Palette.entries.map { it.title }).forEach {
                compose.onNodeWithText(it, substring = true, useUnmergedTree = true).assertDoesNotExist()
            }
        }
        compose.onNodeWithText("Светлая").performScrollTo().performClick()
        compose.onNodeWithText("Игла").performScrollTo().performClick()
        compose.onNodeWithText("Светлая").assertIsSelected()
        compose.onNodeWithText("Игла").assertIsSelected()
        compose.onNodeWithText("Образец · Игла").performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(SettingChange.Theme(ThemeChoice.Light), SettingChange.Marker(ScaleMarker.Needle)), changes)
        }
    }

    @Test fun parkingEntranceReportsProtectionAndMissingGpsWithoutClaimingAStop() {
        val state = mutableStateOf(parking(settings = sampleSettings.copy(gpsLock = false)))
        compose.setContent { ParkingScreen(state.value) {} }
        compose.onNodeWithText("Настраивайте только на стоянке").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Блокировка по GPS выключена", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Доступ к настройкам открыт и в движении", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Нет данных GPS").performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            state.value = state.value.copy(settings = sampleSettings.copy(gpsLock = true), gpsAvailable = true, moving = true)
        }
        compose.onNodeWithText("Блокировка по GPS включена", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("GPS указывает на движение", substring = true).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(gpsAvailable = false, moving = false) }
        compose.onNodeWithText("Нет данных GPS").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("При отсутствии данных возможен доступ в движении", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun settingsSelectSearchLimitImmediately() {
        val seconds = mutableStateOf(20)
        compose.setContent {
            ParkingScreen(parking(settings = sampleSettings.copy(seekLimitSeconds = seconds.value))) { action ->
                val change = (action as? RadioAction.ChangeSetting)?.change
                if (change is SettingChange.SeekLimit) seconds.value = change.seconds
            }
        }
        compose.onNodeWithText("Приём и звук").performClick()
        compose.onNode(hasText("60 с") and !hasTestTag("seek-limit")).assertDoesNotExist()
        for ((previous, next) in listOf(20 to 10, 10 to 60, 60 to 20)) {
            compose.onNodeWithTag("seek-limit").performScrollTo().assertTextContains("$previous с").performClick()
            compose.onNodeWithText("$next с").performScrollTo().performClick()
            compose.onNodeWithTag("seek-limit").assertTextContains("$next с")
            compose.onNode(hasText("60 с") and !hasTestTag("seek-limit")).assertDoesNotExist()
            compose.runOnIdle { assertEquals(next, seconds.value) }
        }
    }

    @Test fun receptionSwitchIsSharedForBothProfiles() {
        val actions = mutableListOf<RadioAction>()
        val selected = mutableStateOf(moduleOption.id)
        compose.setContent {
            ParkingScreen(parking(profiles = listOf(moduleOption, testOption), selected = selected.value)) { actions.add(it) }
        }
        compose.onNodeWithText("Приём и звук").performClick()
        val toggle = compose.onNodeWithText("Показывать индикатор приёма", substring = true)
        toggle.performScrollTo().assertIsOn().performClick()
        compose.runOnIdle { selected.value = testOption.id }
        toggle.performScrollTo().assertIsOn().performClick()
        assertEquals(List(2) { RadioAction.ChangeSetting(SettingChange.ShowReception(false)) }, actions)
    }

    @Test fun settingsAutostartIsSelectedByDefault() {
        compose.setContent {
            ParkingScreen(parking()) {}
        }
        compose.onNodeWithText("Приём и звук").performClick()
        compose.onNodeWithTag("autostart-switch").performScrollTo()
            .assertIsDisplayed().assertIsOn().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("возврате Модуля", substring = true)
            .performScrollTo().assertIsDisplayed()
    }

    @Test fun settingsAutostartClickCallsCallbackAndUpdatesSelection() {
        val enabled = mutableStateOf(true)
        val selected = mutableListOf<Boolean>()
        compose.setContent {
            ParkingScreen(parking(settings = sampleSettings.copy(autostart = enabled.value))) { action ->
                val change = (action as? RadioAction.ChangeSetting)?.change
                if (change is SettingChange.Autostart) { selected.add(change.enabled); enabled.value = change.enabled }
            }
        }
        compose.onNodeWithText("Приём и звук").performClick()
        val toggle = compose.onNodeWithTag("autostart-switch")
        toggle.performScrollTo().assertIsOn().performClick()
        toggle.assertIsOff()
        compose.onNodeWithText("Запускайте радио вручную").assertIsDisplayed()
        compose.onNodeWithText("возврате Модуля", substring = true).assertDoesNotExist()
        toggle.performClick().assertIsOn()
        compose.runOnIdle { assertEquals(listOf(false, true), selected) }
    }

    @Test fun rejectedRenameKeepsSelectedSelection() {
        val state = stationsView().let { it.copy(selections = it.selections + SelectionView("Дорога", emptyList())) }
        val deleted = mutableListOf<Pair<String, String>>()
        compose.setContent {
            ParkingScreen(parking(state)) { action ->
                val change = (action as? RadioAction.Edit)?.change
                if (change is SelectionEdit.Delete) deleted.add(change.selection.regionId to change.selection.name)
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Дорога").performClick()
        compose.onNodeWithText("Переименовать").performClick()
        compose.onNodeWithTag("selection-name").performTextReplacement("Основной")
        compose.onNodeWithText("Сохранить имя").performClick()
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText("Дорога").assertIsSelected()
        compose.onNodeWithText("Удалить Подборку").performClick()
        compose.onNodeWithText("Подтвердить удаление").performClick()
        assertEquals(listOf("moskva" to "Дорога"), deleted)
    }

    @Test fun developerMenuTracksSwitchAndKeepsSidebarOnEveryPage() {
        val developer = mutableStateOf(false)
        val connected = mutableStateOf(false)
        var closed = 0
        compose.setContent {
            ParkingScreen(parking(connected = connected.value,
                diagnostics = sampleDiagnostics.copy(developerEnabled = developer.value)), onToolsClosed = { closed++ }) {}
        }
        compose.onNodeWithText("Режим разработчика").assertDoesNotExist()
        compose.runOnIdle { developer.value = true; connected.value = true }
        compose.onNodeWithText("Подключён").assertIsDisplayed()
        compose.onNodeWithText("Сервис").performClick()
        compose.onNodeWithText("Режим разработчика").performClick()
        compose.runOnIdle { assertEquals(0, closed) }
        compose.onNodeWithText("← Эфир").assertIsDisplayed()
        compose.runOnIdle { developer.value = false }
        compose.onNodeWithText("Режим разработчика").assertDoesNotExist()
        compose.onNodeWithText("test-version").assertIsDisplayed()
        compose.onNodeWithText("← Эфир").performClick()
        assertEquals(1, closed)
    }

    @Test fun longCatalogNameCanBeShortenedWithoutChangingTheStationOrFrequency() {
        val title = "Национальное радио Чувашии - Чăваш Ен"
        val source = CatalogStationView("city-ch", 92000, title)
        val changes = mutableListOf<SelectionEdit>()
        compose.setContent {
            ParkingScreen(parking(stationsView(catalog = listOf(source)))) {
                if (it is RadioAction.Edit && it.change != SelectionEdit.ClearIssue) changes.add(it.change)
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithContentDescription("Добавить $title").performClick()
        assertTrue(changes.isEmpty())
        compose.onNodeWithTag("station-frequency").assertIsNotEnabled()
        compose.onNodeWithTag("station-name").assertTextContains(title).performTextReplacement("Чăваш Ен")
        compose.onNodeWithText("Сохранить Станцию").performClick()
        assertEquals(SelectionEdit.Add(SelectionRef("moskva", "Основной"), station(92000, "Чăваш Ен"), "city-ch"), changes.single())
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText(title).assert(hasAnySibling(hasText("92,0 МГц")))
    }

    @Test fun aboutOpensTheReleaseSourceWhenNoCitySuppliesASource() {
        val urls = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides object : UriHandler {
                override fun openUri(uri: String) { urls.add(uri) }
            }) { AboutScreen("test", null) }
        }
        compose.onNodeWithText("Источник: vcfm.ru ↗").performClick()
        assertEquals(listOf("https://vcfm.ru/"), urls)
    }

    @Test fun dragUsesTheVisibleNeighborBetweenPublicationAndRedraw() {
        val data = stationsView(entries = listOf(90300, 91000, 92000, 93000).map { station(it) })
        val moves = mutableListOf<SelectionEdit.Move>()
        val radio = object : RadioUi {
            override val state = MutableStateFlow(parking(data))
            override suspend fun dispatch(action: RadioAction): Admission {
                ((action as? RadioAction.Edit)?.change as? SelectionEdit.Move)?.let(moves::add)
                return Admission.Accepted
            }
        }
        compose.setContent { RadioContent(radio) }
        compose.onNodeWithText("Подборки").performClick()
        val dragged = compose.onNodeWithTag("station:90300")
        fun startDrag() {
            dragged.performTouchInput {
                down(center)
                advanceEventTime(1000)
                moveBy(Offset(0f, 140.dp.toPx()), delayMillis = 100)
            }
            compose.onNodeWithTag("insertion-after:2").assertIsDisplayed()
        }
        val selection = data.selections.single()
        val afterDeletion = parking(data.copy(selections = listOf(
            selection.copy(entries = selection.entries.filterNot { it.frequencyKhz == 91000 })
        )))
        startDrag()
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle { radio.state.value = afterDeletion }
            compose.onNodeWithTag("station:91000").assertIsDisplayed()
            dragged.performTouchInput { up() }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithTag("station:91000").assertDoesNotExist()
        assertEquals(SelectionEdit.Move(SelectionRef("moskva", "Основной"), 90300, 92000, InsertionSide.After),
            moves.single())

        compose.runOnIdle { radio.state.value = parking(data) }
        startDrag()
        compose.runOnIdle { radio.state.value = afterDeletion }
        compose.onNodeWithTag("station:91000").assertDoesNotExist()
        compose.onNodeWithTag("insertion-after:2").assertDoesNotExist()
        dragged.performTouchInput { up() }
        assertEquals(1, moves.size)
        compose.onNodeWithText("Данные изменились", substring = true).assertDoesNotExist()
    }

    @Test fun editorAddsCatalogCopyAndLongDragRequestsNewOrder() {
        val first = StationView(90300, "Первая")
        val second = StationView(91000, "Вторая")
        val state = stationsView(entries = listOf(first, second), catalog = listOf(CatalogStationView("a", 92000, "Справочная")))
            .let { it.copy(selections = it.selections + SelectionView("Дорога", emptyList())) }
        val ref = SelectionRef("moskva", "Основной")
        val edits = mutableListOf<SelectionEdit>()
        compose.setContent {
            ParkingScreen(parking(state, confirmed = first)) {
                if (it is RadioAction.Edit && it.change != SelectionEdit.ClearIssue) edits.add(it.change)
            }
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("+").assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp).performClick()
        assertEquals(SelectionEdit.Add(ref, station(92000, "Справочная"), "a"), edits.single())
        compose.onNodeWithTag("station:90300").assertHeightIsEqualTo(60.dp)
        compose.onAllNodesWithText("×")[0].assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        val firstRow = compose.onNodeWithTag("station:90300")
        firstRow.performTouchInput {
            down(center)
            advanceEventTime(1000)
            moveBy(Offset(0f, 80.dp.toPx()), delayMillis = 100)
            cancel()
        }
        assertEquals(1, edits.size)
        val switchSelection = compose.onNodeWithText("Дорога").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        firstRow.performTouchInput {
            down(center)
            advanceEventTime(1000)
            moveBy(Offset(0f, 80.dp.toPx()), delayMillis = 100)
        }
        compose.runOnIdle { switchSelection() }
        compose.onNodeWithText("Дорога").assertIsSelected()
        compose.onNodeWithTag("parking-menu").performTouchInput { up() }
        assertEquals(1, edits.size)
        compose.onNodeWithText("Основной").performClick()
        firstRow.performTouchInput {
            down(center)
            advanceEventTime(1000)
            moveBy(Offset(0f, 80.dp.toPx()), delayMillis = 100)
        }
        val targetBounds = compose.onNodeWithTag("station:91000").fetchSemanticsNode().boundsInRoot
        val insertionBounds = compose.onNodeWithTag("insertion-after:1").fetchSemanticsNode().boundsInRoot
        assertEquals(targetBounds.bottom, insertionBounds.bottom, 1f)
        compose.onNodeWithTag("station:90300").performTouchInput { up() }
        assertEquals(SelectionEdit.Move(ref, first.frequencyKhz, second.frequencyKhz, InsertionSide.After), edits[1])

        val secondRow = compose.onNodeWithTag("station:91000")
        secondRow.performTouchInput {
            down(center)
            advanceEventTime(1000)
            moveBy(Offset(0f, -80.dp.toPx()), delayMillis = 100)
        }
        val firstBounds = firstRow.fetchSemanticsNode().boundsInRoot
        val beforeBounds = compose.onNodeWithTag("insertion-before:0").fetchSemanticsNode().boundsInRoot
        assertEquals(firstBounds.top, beforeBounds.top, 1f)
        secondRow.performTouchInput { up() }
        assertEquals(SelectionEdit.Move(ref, second.frequencyKhz, first.frequencyKhz, InsertionSide.Before), edits[2])
    }

    @Test fun drivingClosesEditorAndDoesNotReopenItWhenStopped() {
        val driving = mutableStateOf(false)
        compose.setContent {
            if (!driving.value) ParkingScreen(parking()) {} else EfirScreen(sampleRadio(driving = true), {})
        }
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Сохранить текущую частоту").assertIsNotEnabled()
        compose.runOnIdle { driving.value = true }
        compose.onNodeWithText("Сохранить текущую частоту").assertDoesNotExist()
        compose.onNodeWithTag("efir-topbar").assertExists()
        compose.runOnIdle { driving.value = false }
        compose.onNodeWithText("Подборки").assertIsDisplayed()
    }
}
