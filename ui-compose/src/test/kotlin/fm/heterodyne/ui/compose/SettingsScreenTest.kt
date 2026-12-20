package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1200dp-h580dp-land")
class SettingsScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun textLayout(text: String, excludeMenu: Boolean = false): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        val target = hasText(text) and !hasTestTag("seek-limit") and !hasAnyAncestor(hasTestTag("seek-limit"))
        val matcher = if (excludeMenu) target and !hasAnyAncestor(hasTestTag("parking-menu")) else target
        compose.onAllNodes(matcher, useUnmergedTree = true).onFirst()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    private fun TextLayoutResult.assertFits(text: String) {
        assertFalse(text, didOverflowHeight)
        for (line in 0 until lineCount) {
            assertFalse(text, isLineEllipsized(line))
            val width = getLineRight(line) - getLineLeft(line)
            assertTrue("$text line=$width box=$size paragraph=${multiParagraph.width}", width <= size.width)
        }
    }

    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi")
    fun selectionSafetyActionsFitBothThemesAndScales() {
        val theme = mutableStateOf(ResolvedTheme.Dark)
        val scale = mutableStateOf(1f)
        val selections = listOf(SelectionView("Основной", emptyList()),
            SelectionView("В дороге", listOf(station(90300, "Маяк"))))
        val data = stationsView().copy(selections = selections)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale.value)) {
                RadioSnapshot(parking(data, station(90300), sampleSettings.copy(resolvedTheme = theme.value)), {})
            }
        }
        compose.onNode(hasText("Подборки") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithText("В дороге").performClick()
        for (appearance in ResolvedTheme.entries) for (font in listOf(1f, 1.3f)) {
            compose.runOnIdle { theme.value = appearance; scale.value = font }
            compose.onNodeWithText("Создать").performClick()
            compose.onNodeWithTag("selection-name").assertIsDisplayed()
            compose.onNodeWithText("Отмена").performClick()
            compose.onNodeWithText("Удалить Подборку").assertIsDisplayed().performClick()
            compose.onNodeWithText("Удалить подборку «В дороге»? Станций: 1").assertIsDisplayed()
            compose.onNodeWithText("Подтвердить удаление").assertIsDisplayed()
            compose.onNodeWithText("Отмена").performClick()
            compose.onNodeWithContentDescription("Удалить Станцию Маяк").performClick()
            compose.onNodeWithText("Отменить удаление").assertIsDisplayed().performClick()
            compose.onNodeWithText("Сохранить текущую частоту").performClick()
            compose.onNodeWithText("Сохранить в «Основной»").assertIsDisplayed()
            compose.onNodeWithText("Сохранить Станцию").assertIsDisplayed()
            compose.onNodeWithText("Отмена").performClick()
        }
    }

    @Test fun stationFieldsAndErrorsFitAboveTheKeyboardAtLargeFont() {
        val height = mutableStateOf(416.dp)
        val stations = mutableStateOf(stationsView())
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) {
                Box(Modifier.requiredSize(1024.dp, height.value)) {
                    ParkingScreen(parking(stations.value)) {}
                }
            }
        }
        compose.onNode(hasText("Подборки") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithText("Добавить Станцию").performClick()
        val field = compose.onNodeWithTag("station-frequency")
        field.performClick().performTextReplacement("200,0")
        // Space left by system bars and the API 30 decimal keyboard at 1024 × 600.
        compose.runOnIdle {
            height.value = 192.dp
            stations.value = stations.value.copy(dataIssue = DataIssue.SaveFailed)
        }
        compose.onNodeWithText("Сохранить Станцию").performClick()
        field.assertIsFocused().assertTextEquals("200,0")
        for (text in listOf("Не удалось сохранить состояние", "Сохранить в «Основной»", "Частота, МГц", "Сохранить Станцию", "Отмена",
            "Введите имя Станции: от 1 до 32 символов", "Введите FM-частоту 87,5–108,0 МГц с шагом 0,1")) {
            textLayout(text).assertFits(text)
        }
    }

    @Test fun selectedTabStaysBesideActivationWhenTheKeyboardCloses() {
        val selections = (1..10).map { SelectionView("В дороге $it", emptyList()) }
        val data = stationsView().copy(selections = selections, activeSelectionName = selections.last().name)
        val height = mutableStateOf(416.dp)
        compose.setContent {
            Box(Modifier.requiredSize(1024.dp, height.value)) { ParkingScreen(parking(data)) {} }
        }
        compose.onNode(hasText("Подборки") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithText("Добавить Станцию").performClick()
        compose.runOnIdle { height.value = 192.dp }
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText("Сделать активной").assertIsDisplayed()
        compose.runOnIdle { height.value = 416.dp }
        val selected = compose.onNodeWithText(selections.last().name).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(selected.size.width.toFloat(), selected.boundsInRoot.width, 1f)
    }

    @Test fun longSelectionNameKeepsStationsVisible() {
        val name = "Длинное имя Подборки ".repeat(20)
        val data = stationsView().copy(activeSelectionName = name,
            selections = listOf(SelectionView(name, listOf(station(108000, "Маяк")))))
        compose.setContent { ParkingScreen(parking(data)) {} }
        compose.onNode(hasText("Подборки") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithTag("station:108000").assertIsDisplayed()
    }

    @Test fun catalogStatusIsSecondaryText() {
        val data = stationsView().copy(catalogUpdate = CatalogUpdate.NoUpdate)
        compose.setContent { ParkingScreen(parking(data)) {} }
        compose.onNodeWithText("Справочник").performClick()
        compose.onNodeWithText("Нет обновлений").performScrollTo()
        assertEquals(20f, textLayout("Нет обновлений").layoutInput.style.fontSize.value, 0f)
    }

    @Test fun manualBindingNeedsConfirmationForTheSavedReceiverOnEachConnection() {
        val sdr = ReceiverOption(ReceiverId("sdr6"), "SDR6 V4", ManualBinding.Candidate(17))
        val profile = mutableStateOf(sdr)
        val sent = mutableListOf<RadioAction>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) {
                val state = parking(profiles = listOf(moduleOption, profile.value), selected = sdr.id,
                    settings = sampleSettings.copy(seekLimitSeconds = null, transitionSignal = null))
                ParkingScreen(state.copy(receiver = state.receiver.copy(features = emptySet())), send = sent::add)
            }
        }
        compose.onNode(hasText("Приём и звук") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithText("Предел Поиска").assertDoesNotExist()
        compose.onNodeWithText("Эфирное имя (PS)").assertDoesNotExist()
        compose.onNodeWithText("действующей привязке", substring = true).assertExists()
        compose.onNodeWithText("аудиофокусе", substring = true).assertExists()
        compose.onNodeWithText("после каждого подключения", substring = true).assertIsDisplayed()
        val option = compose.onNodeWithContentDescription(sdr.displayName).assertIsSelected()
        val bind = "Привязать SDR6 V4"
        option.performClick()
        compose.onNodeWithText("ваш SDR6 V4", substring = true).assertIsDisplayed()
        compose.onNodeWithText("только для этого подключения", substring = true).assertIsDisplayed()
        textLayout(bind).assertFits(bind)
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText(bind).assertDoesNotExist()
        option.performClick()
        compose.runOnIdle { profile.value = sdr.copy(binding = ManualBinding.Candidate(18)) }
        compose.onNodeWithText(bind).assertDoesNotExist()
        option.performClick()
        assertTrue(sent.isEmpty())
        compose.onNodeWithText(bind).performClick()
        assertEquals(listOf(RadioAction.ChangeSetting(SettingChange.Receiver(sdr.id, 18))), sent)
        compose.runOnIdle { profile.value = sdr.copy(binding = ManualBinding.Bound) }
        compose.onNodeWithText("SDR6 V4 привязан", substring = true).assertIsDisplayed()
        option.assertIsNotEnabled()
        compose.onNodeWithText(bind).assertDoesNotExist()
        compose.onNodeWithContentDescription("Модуль").performClick()
        assertEquals(RadioAction.ChangeSetting(SettingChange.Receiver(moduleOption.id)), sent.last())
    }

    @Test fun manualBindingClosesWhenUnavailableOrDisabledAndCannotResumeByItself() {
        val sdr = ReceiverOption(ReceiverId("sdr6"), "SDR6 V4", ManualBinding.Candidate(42))
        val ready = parking(profiles = listOf(moduleOption, sdr))
        val state = mutableStateOf(ready)
        val sent = mutableListOf<RadioAction>()
        compose.setContent { ParkingScreen(state.value, send = sent::add) }
        compose.onNode(hasText("Приём и звук") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        val option = compose.onNodeWithContentDescription(sdr.displayName)
        val bind = compose.onNodeWithText("Привязать SDR6 V4")
        val missing = ready.receiver.copy(availableProfiles = listOf(moduleOption, sdr.copy(binding = ManualBinding.Unavailable)))
        for (blocked in listOf(ready.copy(receiver = missing), ready.copy(enabled = ready.enabled - Control.ChangeSetting))) {
            option.performClick()
            bind.assertIsDisplayed()
            compose.runOnIdle { state.value = blocked }
            bind.assertDoesNotExist()
            if (blocked.receiver == missing) compose.onNodeWithText("Привязка недоступна", substring = true).assertIsDisplayed()
            option.assertIsNotEnabled().performTouchInput { click() }
            compose.runOnIdle { state.value = ready }
            bind.assertDoesNotExist()
        }
        assertTrue(sent.isEmpty())
    }

    @Test fun gpsLockRequiresConfirmationAndCanBeDisabledDuringOneVisit() {
        val sent = mutableListOf<RadioAction>()
        val enabled = mutableStateOf(false)
        compose.setContent {
            ParkingScreen(parking(settings = sampleSettings.copy(gpsLock = enabled.value)).copy(moving = true)) {
                sent.add(it)
                enabled.value = ((it as RadioAction.ChangeSetting).change as SettingChange.GpsLock).enabled
            }
        }
        compose.onNode(hasText("Доступ") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        fun toggle() = compose.onNodeWithTag("gps-lock").performScrollTo().performClick()
        toggle()
        compose.onNodeWithText("средств защиты от дронов", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Отмена").performClick()
        assertTrue(sent.isEmpty())
        toggle()
        compose.onNodeWithText("Включить").performClick()
        compose.onNodeWithTag("gps-lock").assertIsSelected()
        toggle()
        compose.onNodeWithTag("gps-lock").assertIsNotSelected()
        assertEquals(listOf(true, false).map { RadioAction.ChangeSetting(SettingChange.GpsLock(it)) }, sent)
    }

    @Test fun parkingOffersCityOnlyOnRequestAndReturnsToMenu() {
        val region = RegionView("test", "Город", false, "Область")
        val stations = mutableStateOf(stationsView().copy(loaded = false, activeRegionId = null, regionIndex = RegionIndex(listOf(region))))
        val mode = mutableStateOf(ScreenMode.Parking)
        val sent = mutableListOf<RadioAction>()
        compose.setContent {
            RadioSnapshot(parking(stations.value).copy(mode = mode.value), { action ->
                sent.add(action)
                if (action is RadioAction.SelectRegion) stations.value = stations.value.copy(activeRegionId = action.id)
            })
        }
        compose.onNodeWithTag("parking-menu").assertIsDisplayed()
        compose.runOnIdle { stations.value = stations.value.copy(loaded = true) }
        compose.onNodeWithText("Пропустить").assertDoesNotExist()
        compose.onNodeWithText("Город не выбран").assertIsDisplayed()
        compose.onNodeWithText("Выбрать город").assertIsDisplayed().performClick()
        compose.onNodeWithTag("settings-regions").assertIsDisplayed()
        compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("Выбрать город").performClick()
        compose.runOnIdle { mode.value = ScreenMode.Efir }
        compose.onNodeWithTag("settings-regions").assertDoesNotExist()
        compose.runOnIdle { mode.value = ScreenMode.Parking }
        compose.onNodeWithTag("settings-regions").assertDoesNotExist()
        assertTrue(sent.isEmpty())
        compose.onNodeWithText("Выбрать город").performClick()
        compose.onNodeWithText("Частые").assertDoesNotExist()
        compose.onNodeWithText("Город").performClick()
        compose.onNodeWithText("Город ✓").assertIsSelected()
        compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("Область / Город").assertIsDisplayed()
        compose.onNodeWithText("Выбрать город").assertIsDisplayed()
        assertEquals(listOf(RadioAction.SelectRegion(region.id)), sent)
    }

    @Test fun deletedCityLeavesAPathBackToTheSelectionEditor() {
        val old = RegionView("old", "Старый", true, "Область")
        val city = RegionView("new", "Новый", false, "Область")
        val data = mutableStateOf(stationsView().copy(activeRegionId = old.id, regionIndex = RegionIndex(listOf(old, city))))
        compose.setContent {
            ParkingScreen(parking(data.value)) { action ->
                when (action) {
                    is RadioAction.DeleteObsoleteRegion -> data.value = data.value.copy(
                        activeRegionId = null, activeSelectionName = null, selections = emptyList(),
                        regionIndex = RegionIndex(listOf(city)))
                    is RadioAction.SelectRegion -> data.value = stationsView().copy(
                        activeRegionId = action.id, regionIndex = data.value.regionIndex)
                    else -> fail("Unexpected action $action")
                }
            }
        }
        compose.onNodeWithText("Выбрать город").performClick()
        compose.onNodeWithContentDescription("Удалить Регион Область / Старый").performClick()
        compose.onNodeWithText("Удалить Регион и Подборки").performClick()
        compose.onNodeWithText("Назад").performClick()
        compose.onNode(hasText("Подборки") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithText("Город не выбран").assertIsDisplayed()
        compose.onNodeWithText("Выбрать город").performClick()
        compose.onNodeWithText("Назад").performClick()
        compose.onNode(hasText("Подборки") and hasAnyAncestor(hasTestTag("parking-menu"))).assertIsSelected()
        compose.onNodeWithText("Выбрать город").performClick()
        compose.onNodeWithTag("city:new").performClick()
        compose.onNodeWithText("Новый ✓").assertIsSelected()
        compose.onNodeWithText("Назад").performClick()
        compose.onNode(hasText("Подборки") and hasAnyAncestor(hasTestTag("parking-menu"))).assertIsSelected()
        compose.onNodeWithText("Добавить Станцию").assertIsDisplayed()
    }

    @Test fun parkingShortcutsExposeCitySelectionsReceiverAndCatalogWithoutScrolling() {
        val state = parking(stationsView().copy(catalogRevision = "2026-11-29"), profiles = listOf(moduleOption, testOption))
        val sent = mutableListOf<RadioAction>()
        compose.setContent { ParkingScreen(state, send = sent::add) }
        compose.onNodeWithText("Выбрать город").assertIsDisplayed()
        compose.onNodeWithText("Приёмник").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Модуль").assertIsDisplayed()
        compose.onNode(hasText("Стоянка") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithText("Справочник").assertIsDisplayed().performClick()
        compose.onNodeWithText("Обновить Справочник").assertIsDisplayed()
        compose.onNode(hasText("Стоянка") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithText("Мои подборки").assertIsDisplayed().performClick()
        compose.onNode(hasText("Подборки") and hasAnyAncestor(hasTestTag("parking-menu"))).assertIsSelected()
        assertTrue(sent.isEmpty())
    }

    @Test fun queuedCityChoiceSurvivesRecreationWithoutBeingSentTwice() {
        val storage = java.util.ArrayDeque<() -> Unit>()
        val regions = listOf(RegionView("moskva", "Москва", false), RegionView("yaroslavl", "Ярославль", false))
        val screen = mutableStateOf(stationsView().copy(regionIndex = RegionIndex(regions)))
        val sends = mutableListOf<String>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            ParkingScreen(parking(screen.value)) { action ->
                if (action is RadioAction.SelectRegion) {
                    sends.add(action.id)
                    storage.add { screen.value = screen.value.copy(activeRegionId = action.id) }
                }
            }
        }
        compose.onNodeWithText("Выбрать город").performScrollTo().performClick()
        compose.onNodeWithTag("city:yaroslavl").performClick()
        assertEquals(1, storage.size)
        compose.onNodeWithTag("city:moskva").assertIsSelected()

        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { storage.removeFirst().invoke() }
        compose.onNodeWithText("Выбрать город").performScrollTo().performClick()
        compose.onNodeWithTag("city:yaroslavl").assertIsSelected()
        assertEquals(listOf("yaroslavl"), sends)
        assertTrue(storage.isEmpty())
    }

    @Test fun restoredActivityKeepsCityChoiceExplicit() {
        val restoration = StateRestorationTester(compose)
        val mode = mutableStateOf(ScreenMode.Parking)
        val stations = stationsView().copy(activeRegionId = null)
        restoration.setContent {
            DisposableEffect(Unit) { onDispose { mode.value = ScreenMode.Efir } }
            RadioSnapshot(parking(stations).copy(mode = mode.value), {})
        }
        compose.onNode(hasText("Подборки") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithText("Выбрать город").performClick()
        compose.onNodeWithTag("city-query").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("efir-topbar").assertIsDisplayed()
        compose.runOnIdle { mode.value = ScreenMode.Parking }
        compose.onNodeWithTag("settings-regions").assertDoesNotExist()
        compose.onNodeWithText("Мои подборки").assertIsDisplayed()
        compose.onNodeWithText("Выбрать город").assertIsDisplayed()
    }

    @Test fun singleProfileLinksToRadioSettings() {
        compose.setContent { ParkingScreen(parking()) {} }
        compose.onNodeWithText("Приёмник").assertDoesNotExist()
        compose.onNodeWithText("Настройки радио").assertIsDisplayed().performClick()
        compose.onNodeWithTag("autostart-switch").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi")
    fun cityNavigationFitsBothThemesAndFontScales() {
        val theme = mutableStateOf(ResolvedTheme.Dark)
        val scale = mutableStateOf(1f)
        val mode = mutableStateOf(ScreenMode.Efir)
        val stations = stationsView().copy(activeRegionId = null, activeSelectionName = null, selections = emptyList(),
            regionIndex = RegionIndex(listOf(RegionView("test", "Город", false, "Область"))))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale.value)) {
                RadioSnapshot(parking(stations, settings = sampleSettings.copy(resolvedTheme = theme.value))
                    .copy(mode = mode.value), {})
            }
        }
        for (appearance in ResolvedTheme.entries) for (font in listOf(1f, 1.3f)) {
            compose.runOnIdle { theme.value = appearance; scale.value = font }
            compose.onNodeWithText("Выберите город на Стоянке").assertIsDisplayed()
            compose.runOnIdle { mode.value = ScreenMode.Parking }
            compose.onNodeWithText("Выбрать город").assertIsDisplayed().performClick()
            compose.onNodeWithTag("city-query").assertIsDisplayed()
            compose.onNodeWithText("Назад").performClick()
            compose.onNodeWithText("Мои подборки").assertIsDisplayed().performClick()
            compose.onNodeWithText("Город не выбран").assertIsDisplayed()
            compose.onNodeWithText("Выбрать город").assertIsDisplayed().performClick()
            compose.onNodeWithTag("city:test").assertIsDisplayed()
            compose.runOnIdle { mode.value = ScreenMode.Efir }
        }
    }

    @Test fun groupsFollowOrderAndHiddenGroupsLeaveNoSpace() {
        val kinds = mutableStateOf(listOf(moduleOption, testOption))
        val receiver = mutableStateOf(moduleOption.id)
        compose.setContent {
            ParkingScreen(parking(profiles = kinds.value, selected = receiver.value, settings = if (receiver.value == moduleOption.id)
                sampleSettings else sampleSettings.copy(transitionSignal = null, seekLimitSeconds = null))) {}
        }
        compose.onNode(hasText("Приём и звук") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        val positions = listOf(compose.onNodeWithContentDescription("Модуль"), compose.onNodeWithTag("autostart-switch"),
            compose.onNodeWithText("Сигнал Перехода")).map { it.getUnclippedBoundsInRoot().top.value }
        assertTrue(positions.zipWithNext().all { (a, b) -> a < b })
        compose.runOnIdle { kinds.value = listOf(testOption); receiver.value = testOption.id }
        compose.onNodeWithText("Приёмник").assertDoesNotExist()
        compose.onNodeWithText("Сигнал Перехода").assertDoesNotExist()
        compose.onNodeWithText("Предел Поиска").assertDoesNotExist()
        compose.onNodeWithTag("autostart-switch").assertIsDisplayed()
        val firstTop = compose.onNodeWithTag("autostart-switch").getUnclippedBoundsInRoot().top.value
        assertTrue(firstTop < positions[1])
        compose.onNode(hasText("Сервис") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithText("О приложении").performClick()
        compose.onNode(hasText("Приём и звук") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        assertEquals(firstTop, compose.onNodeWithTag("autostart-switch").getUnclippedBoundsInRoot().top.value, 0.5f)
    }

    @Test fun settingsTargetsAndGridGapsMatchSpecification() {
        compose.setContent {
            ParkingScreen(parking()) {}
        }
        compose.onNode(hasText("Приём и звук") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithTag("seek-limit").performScrollTo().performClick()
        val targets = listOf( "Выключено", "Тон", "Звук клавиши", "Тишина") +
            (10..60 step 5).map { "$it с" }
        targets.forEach { title ->
            compose.onNode(hasText(title) and !hasTestTag("seek-limit")).performScrollTo().assertHeightIsAtLeast(64.dp).assertWidthIsAtLeast(64.dp)
        }
        fun row(labels: List<String>, width: Int? = null) {
            compose.onNode(hasText(labels.first()) and !hasTestTag("seek-limit")).performScrollTo()
            labels.forEach {
                val bounds = compose.onNode(hasText(it) and !hasTestTag("seek-limit")).getUnclippedBoundsInRoot()
                if (width != null) assertEquals(it, width.toFloat(), (bounds.right - bounds.left).value, 1f)
            }
            labels.zipWithNext().forEach { (a, b) ->
                val left = compose.onNode(hasText(a) and !hasTestTag("seek-limit")).getUnclippedBoundsInRoot()
                val right = compose.onNode(hasText(b) and !hasTestTag("seek-limit")).getUnclippedBoundsInRoot()
                assertEquals(left.top.value, right.top.value, 0.5f)
                assertEquals(12f, (right.left - left.right).value, 0.5f)
            }
        }
        row(listOf("Выключено", "Тон", "Звук клавиши", "Тишина"))
        row((10..35 step 5).map { "$it с" })
        row((40..60 step 5).map { "$it с" })
        val upper = compose.onNodeWithText("10 с").getUnclippedBoundsInRoot()
        val lower = compose.onNodeWithText("40 с").getUnclippedBoundsInRoot()
        assertEquals(12f, (lower.top - upper.bottom).value, 0.5f)
        compose.onNodeWithTag("autostart-switch").performScrollTo().assertWidthIsAtLeast(64.dp).assertHeightIsAtLeast(64.dp)
        compose.onNode(hasText("Вид") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        row(ThemeChoice.entries.map { it.title })
        Palette.entries.chunked(2).forEach { row(it.map(Palette::title)) }
        row(ScaleMarker.entries.map { it.title })
        row(listOf("Вкл", "Выкл"))
        row(listOf("Обычный", "Крупный"))
    }

    @Test @Config(sdk = [30, 35]) fun largeMenuKeepsLongDeveloperLabelAndBackButton() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                ParkingScreen(parking(diagnostics = sampleDiagnostics.copy(developerEnabled = true))) {}
            }
        }
        compose.onNode(hasText("Сервис") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        for (text in listOf("← Эфир", "О приложении", "Режим разработчика")) {
            val layout = textLayout(text)
            assertEquals(if (text == "О приложении") 26f else 24f, layout.layoutInput.style.fontSize.value, 0f)
            assertTrue(layout.lineCount <= 2)
            layout.assertFits(text)
        }
    }

    @Test @Config(sdk = [30, 35]) fun segmentLabelsFitAtNormalAndLargeFontScale() {
        val scale = mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, scale.value)) {
                Box(Modifier.requiredSize(935.dp, 493.dp)) {
                    ParkingScreen(parking(profiles = listOf(moduleOption.copy(displayName = "Приёмник 1"),
                        testOption.copy(displayName = "Приёмник 2")))) {}
                }
            }
        }
        compose.onNode(hasText("Приём и звук") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithTag("seek-limit").performScrollTo().performClick()
        fun labelsFit(labels: List<String>) {
            listOf(1f, 1.3f).forEach { value ->
                compose.runOnIdle { scale.value = value }
                labels.forEach { text ->
                    compose.onNode(hasText(text) and hasClickAction() and !hasTestTag("seek-limit")).performScrollTo()
                    val layout = textLayout(text, excludeMenu = true)
                    assertEquals(text, 24f, layout.layoutInput.style.fontSize.value, 0f)
                    assertEquals(text, 30f, layout.layoutInput.style.lineHeight.value, 0f)
                    layout.assertFits("$text scale=$value")
                }
            }
        }
        labelsFit(listOf("Приёмник 1", "Приёмник 2", "Выключено", "Тон", "Звук клавиши", "Тишина") +
            (10..60 step 5).map { "$it с" })
        compose.onNode(hasText("Вид") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        labelsFit(Palette.entries.map { it.title } + ScaleMarker.entries.map { it.title } +
            ThemeChoice.entries.map { it.title } + listOf("Вкл", "Выкл", "Обычный", "Крупный"))
    }

    @Test fun obsoleteRegionDeletionRequiresConfirmationAndClosesOnExit() {
        val removed = mutableListOf<String>()
        val mode = mutableStateOf(ScreenMode.Parking)
        val state = stationsView().copy(regionIndex = RegionIndex(listOf(RegionView("moskva", "Москва", false), RegionView("retired", "retired", true))))
        compose.setContent {
            ParkingScreen(parking(state).copy(mode = mode.value)) { if (it is RadioAction.DeleteObsoleteRegion) removed.add(it.id) }
        }
        compose.onNodeWithText("Выбрать город").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Удалить Регион Москва").assertDoesNotExist()
        val choice = compose.onNodeWithText("retired · устарел").getUnclippedBoundsInRoot()
        val delete = compose.onNodeWithContentDescription("Удалить Регион retired").getUnclippedBoundsInRoot()
        assertEquals(12f, (delete.left - choice.right).value, 0.5f)
        compose.onNodeWithContentDescription("Удалить Регион retired").performClick()
        assertTrue(removed.isEmpty())
        val cancel = compose.onNodeWithText("Отмена").getUnclippedBoundsInRoot()
        val confirm = compose.onNodeWithText("Удалить Регион и Подборки").getUnclippedBoundsInRoot()
        assertEquals(12f, (confirm.left - cancel.right).value, 0.5f)
        compose.onNodeWithText("Отмена").performClick()
        assertTrue(removed.isEmpty())
        compose.onNodeWithContentDescription("Удалить Регион retired").performClick()
        compose.onNodeWithText("Удалить Регион и Подборки").performClick()
        assertEquals(listOf("retired"), removed)
        compose.runOnIdle { mode.value = ScreenMode.Efir }
        compose.onNodeWithContentDescription("Удалить Регион retired").assertDoesNotExist()
    }

    @Test fun oldCityRowKeepsItsIdAndRecreatingPickerDropsObsoleteCityConfirmation() {
        val regions = listOf(
            RegionView("moskva", "Москва", false),
            RegionView("retired", "retired", true),
        )
        val data = stationsView().copy(regionIndex = RegionIndex(regions))
        val screen = mutableStateOf(data)
        val sent = mutableListOf<RadioAction>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            ParkingScreen(parking(screen.value)) {
                if (it is RadioAction.SelectRegion || it is RadioAction.DeleteObsoleteRegion) sent.add(it)
            }
        }
        compose.onNodeWithText("Выбрать город").performScrollTo().performClick()
        val select = compose.onNodeWithTag("city:retired").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle {
            screen.value = screen.value.copy(regionIndex = RegionIndex(regions.map {
                if (it.id == "retired") it.copy(name = "Другое название") else it
            }))
            select()
        }
        assertEquals(listOf(RadioAction.SelectRegion("retired")), sent)
        compose.onNodeWithContentDescription("Удалить Регион Другое название").performClick()
        val confirm = compose.onNodeWithText("Удалить Регион и Подборки")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle {
            screen.value = data.copy(regionIndex = RegionIndex(regions.map { it.copy(obsolete = false) }))
            confirm()
        }
        compose.onNodeWithText("Удалить Регион и Подборки").assertDoesNotExist()
        val requests = listOf(RadioAction.SelectRegion("retired"), RadioAction.DeleteObsoleteRegion("retired"))
        assertEquals(requests, sent)
        compose.runOnIdle { screen.value = data }
        compose.onNodeWithContentDescription("Удалить Регион retired").performClick()
        compose.onNodeWithText("Удалить Регион и Подборки").assertIsDisplayed()

        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Выбрать город").performScrollTo().performClick()
        compose.onNodeWithText("Удалить Регион и Подборки").assertDoesNotExist()
        assertEquals(requests, sent)
    }

    @Test fun confirmingNamesakeDeletionIdentifiesTheTerritoryAndDeletesOnlyThatId() {
        val regions = listOf(RegionView("one", "Светлый", true, "Первая область"),
            RegionView("two", "Светлый", true, "Вторая область"))
        val sent = mutableListOf<RadioAction>()
        compose.setContent { ParkingScreen(parking(stationsView().copy(regionIndex = RegionIndex(regions), activeRegionId = "one")), send = sent::add) }
        compose.onNodeWithText("Выбрать город").performScrollTo().performClick()
        compose.onNodeWithTag("area:Вторая область").performClick()
        compose.onNodeWithContentDescription("Удалить Регион Вторая область / Светлый").performClick()
        compose.onNodeWithText("Удалить Регион «Вторая область / Светлый» и все его Подборки?").assertIsDisplayed()
        compose.onNodeWithText("Удалить Регион и Подборки").performClick()
        assertEquals(listOf(RadioAction.DeleteObsoleteRegion("two")), sent)
    }

    @Test fun obsoleteRegionRemainsInListAndCanBeSelected() {
        val selected = mutableListOf<String>()
        val state = stationsView().copy(regionIndex = RegionIndex(listOf(RegionView("moskva", "Москва", false), RegionView("retired", "retired", true))))
        compose.setContent {
            ParkingScreen(parking(state)) { if (it is RadioAction.SelectRegion) selected.add(it.id) }
        }
        compose.onNodeWithText("Выбрать город").performScrollTo().performClick()
        compose.onNodeWithText("retired · устарел").assertIsDisplayed().performClick()
        assertEquals(listOf("retired"), selected)
        compose.onNodeWithText("Назад").assertIsDisplayed()
    }

    @Test fun searchKeepsAllMatchingAreasAndOnlyRetainsAFilterWithMatches() {
        val places = listOf("Архангельская область", "Оренбургская область", "Республика Саха (Якутия)", "Югра")
        val cities = places.mapIndexed { i, name -> RegionView("$i", "Светлый", false, name, 1) } +
            RegionView("old", "Светлый", true)
        val sent = mutableListOf<RadioAction>()
        compose.setContent {
            RegionPicker(stationsView().copy(regionIndex = RegionIndex(cities), activeRegionId = "0"),
                setOf(Control.SelectRegion), "← Настройки", sent::add, {})
        }
        val field = compose.onNodeWithTag("city-query")
        val orenburg = compose.onNodeWithTag("area:Оренбургская область")
        val yakutia = compose.onNodeWithTag("area:Республика Саха (Якутия)")
        field.performTextInput("све")
        orenburg.assertTextEquals(places[1], "1").assertIsNotSelected().performClick()
        field.assertIsFocused().performTextInput("тлый")
        orenburg.assertIsSelected()
        compose.onNodeWithTag("city:1").assertIsDisplayed()
        compose.onNodeWithTag("city:2").assertDoesNotExist()
        yakutia.performClick().assertIsSelected()
        orenburg.assertIsNotSelected()
        compose.onNodeWithTag("city:2").assertIsDisplayed()
        compose.onNodeWithTag("city:1").assertDoesNotExist()
        yakutia.performClick().assertIsNotSelected()
        compose.onNodeWithTag("city:1").assertIsDisplayed()
        compose.onNodeWithTag("area:null").performClick().assertIsSelected()
        compose.onNodeWithTag("city:old").assertIsDisplayed()
        compose.onNodeWithTag("city:1").assertDoesNotExist()
        orenburg.performClick()
        field.assertIsFocused().performTextInput(" якут")
        orenburg.assertDoesNotExist()
        compose.onNodeWithTag("city:2").assertIsDisplayed()
        field.performTextReplacement("светлый")
        orenburg.assertIsNotSelected()
        compose.onNodeWithTag("city:0").assertIsSelected()
        compose.onNodeWithTag("city:1").assertIsDisplayed()
        compose.onNodeWithTag("city:2").assertIsDisplayed()
        assertTrue(sent.isEmpty())
    }

    @Test fun editingRevealsTheFilterAndFirstResultWhileSelectionKeepsBothScrollPositions() {
        val cities = (0..20).flatMap { area ->
            (0..20).map { city -> RegionView("$area-$city", "Город $city", false, "Край $area") }
        }
        val state = mutableStateOf(stationsView().copy(regionIndex = RegionIndex(cities)))
        compose.setContent {
            RegionPicker(state.value, setOf(Control.SelectRegion), "← Настройки", {
                state.value = state.value.copy(activeRegionId = (it as RadioAction.SelectRegion).id)
            }, {})
        }
        val field = compose.onNodeWithTag("city-query")
        val left = compose.onNodeWithTag("settings-areas")
        val right = compose.onNodeWithTag("settings-regions")
        val area = compose.onNodeWithTag("area:Край 10")
        field.performTextInput("гор")
        left.performScrollToIndex(10)
        area.performClick()
        right.performScrollToIndex(10)
        left.performScrollToIndex(0)
        field.performTextInput("од")
        area.assertIsSelected().assertIsDisplayed()
        compose.onNodeWithTag("city:10-0").assertIsDisplayed()
        right.performScrollToIndex(10)
        val row = compose.onNodeWithTag("city:10-11")
        val before = listOf(area, row).map { it.getUnclippedBoundsInRoot().top }
        row.performClick().assertIsSelected()
        assertEquals(before, listOf(area, row).map { it.getUnclippedBoundsInRoot().top })
        area.assertIsSelected()
        field.assertTextEquals("город")
    }

    @Test fun filterAndClearKeepTheCurrentCityUntilAnotherRowIsSelected() {
        val cities = (0..45).map { RegionView("r$it", "Город $it", false, "Область") } +
            RegionView("south", "Светлый", false, "Оренбургская область")
        val sent = mutableListOf<RadioAction>()
        val screen = mutableStateOf(stationsView().copy(regionIndex = RegionIndex(cities), activeRegionId = "r40"))
        compose.setContent { ParkingScreen(parking(screen.value), send = sent::add) }
        compose.onNodeWithText("Выбрать город").performScrollTo().performClick()
        compose.onNodeWithText("Город 40 ✓").assertIsDisplayed()
        val field = compose.onNodeWithTag("city-query")
        field.assertIsNotFocused().performTextInput("гггщщщ")
        compose.onNodeWithText("Ничего не найдено").assertIsDisplayed()
        compose.runOnIdle { screen.value = screen.value.copy(regionIndex = RegionIndex(cities.toList()), catalogUpdate = CatalogUpdate.Updated("new")) }
        compose.onNodeWithText("Очистить").assertDoesNotExist()
        val clear = compose.onNodeWithContentDescription("Очистить поиск")
        clear.assertTextEquals("×").assertWidthIsEqualTo(64.dp).performClick()
        field.assertIsNotFocused()
        clear.assertDoesNotExist()
        compose.onNodeWithText("Город 40 ✓").assertIsDisplayed()
        field.performTextInput("све")
        compose.onNodeWithTag("area:Оренбургская область").performClick().assertIsSelected()
        field.performTextClearance()
        field.assertIsFocused()
        compose.onNodeWithTag("area:Область").assertIsSelected()
        compose.onNodeWithText("Город 40 ✓").assertIsDisplayed()
        field.performTextInput("све орен")
        assertTrue(sent.isEmpty())
        compose.onNodeWithText("Светлый").performClick()
        assertEquals(listOf(RadioAction.SelectRegion("south")), sent)
    }

    @Test fun independentColumnsSearchAndFrequentListKeepTheSelectedCityAndScroll() {
        val north = "Ханты-Мансийский автономный округ — Югра"
        val cities = (1..108).map { RegionView("n$it", "Север $it", false, north, it) } +
            RegionView("south", "Юг", false, "Южная", 11)
        val state = mutableStateOf(stationsView().copy(regionIndex = RegionIndex(cities), activeRegionId = "south"))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                Box(Modifier.requiredSize(1100.dp, 580.dp)) {
                    ParkingScreen(parking(state.value)) {
                        if (it is RadioAction.SelectRegion) state.value = state.value.copy(
                            activeRegionId = it.id, frequentIds = listOf("south", "n22"))
                    }
                }
            }
        }
        compose.onNodeWithText("Выбрать город").performScrollTo().performClick()
        compose.onNodeWithTag("parking-menu").assertIsDisplayed()
        assertEquals(28f, textLayout("Регионы · 2").layoutInput.style.fontSize.value, 0f)
        compose.onNodeWithTag("area:$north").assertTextEquals(north, "108").performClick()
        assertEquals("south", state.value.activeRegionId)
        compose.onNodeWithText("Южная / Юг").assertIsDisplayed()
        for (text in listOf(north, "108")) textLayout(text).assertFits(text)
        val list = compose.onNodeWithTag("settings-regions")
        list.performScrollToIndex(19)
        list.performScrollToNode(hasTestTag("city:n22"))
        val top = compose.onNodeWithTag("city:n20").getUnclippedBoundsInRoot().top
        compose.onNodeWithTag("city:n22").assertTextEquals("Север 22", "22 станции").performClick()
        compose.onNodeWithText("Север 22 ✓").assertIsSelected()
        assertEquals(top, compose.onNodeWithTag("city:n20").getUnclippedBoundsInRoot().top)
        val query = compose.onNodeWithTag("city-query")
        query.performTextReplacement("юг")
        compose.onNodeWithTag("city:south").assertTextEquals("Юг", "Южная", "11 станций").performClick()
        query.assertTextEquals("юг")
        compose.onNodeWithText("Юг ✓").assertIsSelected()
        query.performTextClearance()
        compose.onNodeWithTag("area:Южная").assertIsSelected()
        compose.onNodeWithText("Юг ✓").assertIsSelected()
        compose.onNodeWithText("Частые").performClick()
        compose.onNodeWithTag("city:n22").assertTextEquals("Север 22", north, "22 станции").performClick()
        compose.onNodeWithText("К городам").assertIsDisplayed()
        compose.onNodeWithText("Север 22 ✓").assertIsSelected()
        compose.onNodeWithText("К городам").performClick()
        compose.onNodeWithText("Север 22 ✓").assertIsDisplayed()
    }

    @Test fun pressingEitherColumnShowsFeedbackWithoutSelectingOnTouchDown() {
        val city = RegionView("a", "Пугачев", false, "Саратовская область", 1)
        val sent = mutableListOf<RadioAction>()
        compose.setContent {
            RegionPicker(stationsView().copy(regionIndex = RegionIndex(listOf(city))),
                setOf(Control.SelectRegion), "← Настройки", sent::add, {})
        }
        for (text in listOf(city.name, city.areaName!!)) {
            val row = compose.onNode(hasText(text) and hasClickAction())
            val before = row.fetchSemanticsNode().boundsInRoot
            row.performTouchInput { down(center) }
            compose.waitForIdle()
            assertEquals(before.width * .98f, row.fetchSemanticsNode().boundsInRoot.width, 1f)
            row.performTouchInput { cancel() }
            compose.waitForIdle()
            assertEquals(before.width, row.fetchSemanticsNode().boundsInRoot.width, 1f)
        }
        assertTrue(sent.isEmpty())
    }

    @Test @Config(sdk = [30, 35]) fun bothSaratovResultsFitAboveTheKeyboardAtLargeFont() {
        val cities = listOf(RegionView("a", "Пугачев", false, "Саратовская область", 1),
            RegionView("b", "Пугачёв", false, "Саратовская область", 6))
        val height = mutableStateOf(258.dp)
        val active = mutableStateOf("a")
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                // Remaining height measured above the API 30 landscape keyboard at 1280 × 720.
                Box(Modifier.requiredSize(1100.dp, height.value)) {
                    RegionPicker(stationsView().copy(regionIndex = RegionIndex(cities), activeRegionId = active.value),
                        setOf(Control.SelectRegion), "← Настройки", {}, {})
                }
            }
        }
        val field = compose.onNodeWithTag("city-query")
        field.performTextInput("пугачев")
        compose.onNodeWithText("Саратовская область / Пугачев").assertDoesNotExist()
        compose.onNodeWithText("← Настройки").assertIsDisplayed()
        compose.onNodeWithContentDescription("Очистить поиск").assertIsDisplayed()
        val area = compose.onNodeWithTag("area:Саратовская область")
        area.assertTextEquals("Саратовская область", "2").assertIsDisplayed().performClick()
        field.assertIsFocused()
        compose.onNodeWithTag("city:a").assertTextEquals("Пугачев ✓", "Саратовская область", "1 станция")
        compose.onNodeWithTag("city:b").assertTextEquals("Пугачёв", "Саратовская область", "6 станций")
        for ((text, size) in listOf("Пугачёв" to 24, "6 станций" to 20)) {
            val layout = textLayout(text)
            assertEquals(text, size.toFloat(), layout.layoutInput.style.fontSize.value, 0f)
            layout.assertFits(text)
        }
        val list = compose.onNodeWithTag("settings-regions").getUnclippedBoundsInRoot()
        for (city in cities) {
            val row = compose.onNodeWithTag("city:${city.id}").getUnclippedBoundsInRoot()
            assertTrue("$row outside $list", row.top >= list.top && row.bottom <= list.bottom)
        }
        compose.onNodeWithTag("city:b").performClick()
        field.assertIsFocused()
        compose.runOnIdle { active.value = "b" }
        field.assertIsNotFocused().assertTextEquals("пугачев")
        compose.runOnIdle { height.value = 580.dp }
        area.assertIsSelected()
        compose.onNodeWithText("Саратовская область / Пугачёв").assertIsDisplayed()
        compose.onNodeWithText("Найдено · 2").assertIsDisplayed()
    }

    @Test fun regionsPreservePublishedRussianOrder() {
        val catalogs = listOf("Ель", "ель", "ёлка", "Ёлка", "Жуков").mapIndexed { i, name ->
            RegionView("r$i", name, false)
        }
        compose.setContent {
            ParkingScreen(parking(stationsView().copy(regionIndex = RegionIndex(catalogs)))) {}
        }
        compose.onNodeWithText("Выбрать город").performScrollTo().performClick()
        val list = compose.onNodeWithTag("settings-regions")
        val expected = listOf("Ель", "ель", "ёлка", "Ёлка", "Жуков")
        expected.zipWithNext().forEachIndexed { index, (first, second) ->
            list.performScrollToIndex(index)
            val bounds = compose.onNodeWithText(first).getUnclippedBoundsInRoot()
            assertTrue(first, bounds.top < compose.onNodeWithText(second).getUnclippedBoundsInRoot().top)
        }
    }

    @Test fun regionListUsesAllCatalogsSortsAndRevealsSelectionAndKeepsPositionOnChoice() {
        val catalogs = (0 until 52).map { i ->
            RegionView(if (i == 40) "moskva" else "r$i", "Регион %02d".format(i), false)
        }
        val selected = mutableListOf<String>()
        compose.setContent {
            ParkingScreen(parking(stationsView().copy(regionIndex = RegionIndex(catalogs)))) { if (it is RadioAction.SelectRegion) selected.add(it.id) }
        }
        compose.onNodeWithText("Выбрать город").performScrollTo()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(110.dp).performClick()
        compose.onNodeWithText("Назад").assertIsDisplayed()
        compose.onNodeWithText("Регион 40 ✓").assertIsDisplayed().assertIsSelected().assertHeightIsEqualTo(64.dp)
        compose.onNodeWithText("Назад").performClick()
        assertTrue(selected.isEmpty())
        compose.onNodeWithText("Выбрать город").performScrollTo().performClick()
        compose.onNodeWithText("Регион 40 ✓").assertIsDisplayed()
        compose.onNodeWithTag("settings-regions").performScrollToIndex(0)
        val first = compose.onNodeWithText("Регион 00").fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText("Регион 01").fetchSemanticsNode().boundsInRoot
        assertTrue(first.top < second.top)
        compose.onNodeWithTag("settings-regions").performScrollToIndex(51)
        compose.onNodeWithText("Регион 51").performClick()
        assertEquals(listOf("r51"), selected)
        compose.onNodeWithText("Регион 51").assertIsDisplayed()
        compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("Выбрать город").assertIsDisplayed()
        compose.onNodeWithText("Выбрать город").performScrollTo().performClick()
        compose.onNodeWithText("Назад").performClick()
        compose.onNode(hasText("Сервис") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithText("Диагностика").performClick()
        compose.onNode(hasText("Приём и звук") and hasAnyAncestor(hasTestTag("parking-menu"))).performClick()
        compose.onNodeWithText("Назад").assertDoesNotExist()
        compose.onNodeWithTag("autostart-switch").assertIsDisplayed()
    }
}
