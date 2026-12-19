package fm.heterodyne.ui.sandbox

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.performClick as clickNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import fm.heterodyne.ui.compose.RadioSnapshot
import fm.heterodyne.ui.contract.*
import org.junit.Assert.*
import fm.heterodyne.testing.UiFailureEvidence
import org.junit.rules.RuleChain
import org.junit.Rule
import org.junit.Test

class ParkingRecoveryMatrixTest {
    private val ui = createAndroidComposeRule<SandboxActivity>()
    private val failureEvidence = UiFailureEvidence(ui, SandboxActivity::class.java)
    @get:Rule val rules: RuleChain = RuleChain.outerRule(ui).around(failureEvidence)

    private fun SemanticsNodeInteraction.performClick() = failureEvidence.record("Нажать элемент") { clickNode() }

    @Test fun recoveryAndServiceScreensFitAndKeepTheirActions() {
        failureEvidence.mark("Подготовить сценарии восстановления", "Стоянка")
        val args = InstrumentationRegistry.getArguments()
        val theme = if (args.getString("theme") == "light") ResolvedTheme.Light else ResolvedTheme.Dark
        val width = args.getString("width", "935").toInt()
        val height = args.getString("height", "493").toInt()
        val initial = initialSnapshot(Scenario.Working)
        val state = mutableStateOf(initial.copy(mode = ScreenMode.Parking,
            settings = initial.settings.copy(resolvedTheme = theme),
            stations = initial.stations.copy(
                regionIndex = RegionIndex(listOf(RegionView("moskva", "Москва", false),
                    RegionView("yaroslavl", "Ярославль", false))),
                activeRegionId = "moskva", dataIssue = DataIssue.SaveFailed, regionSaveFailedId = "yaroslavl"),
            diagnostics = initial.diagnostics.copy(developerEnabled = true,
                detail = DeveloperDetail(setOf(DiagnosticAction.StepFrequencyUp), listOf("RX · пример"),
                    "Запись журнала", AudioMetrics(null, null, null, null, null, null, null, null, null),
                    listOf("Параметры модели"), null, null),
                export = ExportState.Exported("Download/heterodyne-log.txt", 2048)),
            enabled = setOf(Control.SelectRegion, Control.ExitParking, Control.ConfirmCatalog, Control.RunDiagnostic)))
        val sent = mutableListOf<RadioAction>()
        val noBrowser = object : UriHandler {
            override fun openUri(uri: String) = error("No browser in the model")
        }
        ui.activityRule.scenario.onActivity { activity ->
            args.getString("scale")?.let { assertEquals(it.toFloat(), activity.resources.configuration.fontScale, 0.01f) }
            activity.setContent {
                CompositionLocalProvider(LocalUriHandler provides noBrowser) {
                    Box(Modifier.requiredSize(width.dp, height.dp)) {
                        RadioSnapshot(state.value, sent::add)
                    }
                }
            }
        }

        shown("Выбрать город").performClick()
        shown("Не удалось сохранить выбор города «Ярославль»")
        ui.onNodeWithTag("city:moskva").assertIsSelected()
        capture("city")
        shown("Повторить").performClick()
        ui.runOnIdle {
            assertEquals(RadioAction.SelectRegion("yaroslavl"), sent.last())
            state.value = state.value.copy(stations = state.value.stations.copy(activeRegionId = "yaroslavl",
                dataIssue = null, regionSaveFailedId = null))
        }
        ui.onNodeWithTag("city:yaroslavl").assertIsSelected()
        ui.onNodeWithText("Повторить").assertDoesNotExist()
        shown("Назад").performClick()

        showZip(CatalogUpdate.ZipReady(7, "2026-12-01"), state)
        shown("Установить Справочник от 2026-12-01?")
        shown("Подборки сохранятся. Устанавливайте ZIP только из доверенного источника.")
        capture("zip-ready")
        shown("Установить").performClick()
        ui.runOnIdle { assertEquals(RadioAction.ConfirmCatalog(7), sent.last()) }
        for ((outcome, text) in listOf(
            CatalogUpdate.ZipFailure.Read to "Не удалось открыть ZIP. Выберите доступный файл и снова поделитесь им.",
            CatalogUpdate.ZipFailure.TooLarge to "Файл ZIP слишком большой. Скачайте ZIP меньшего размера и снова поделитесь им.",
            CatalogUpdate.ZipFailure.Incompatible to "ZIP не прошёл проверку. Скачайте совместимый ZIP и снова поделитесь им.",
            CatalogUpdate.NoUpdate to "Ревизия ZIP не новее текущей. Поделитесь более свежим ZIP.",
            CatalogUpdate.ZipFailure.Install to "Не удалось установить Справочник. Снова поделитесь ZIP и повторите установку.",
        )) {
            showZip(CatalogUpdate.ZipResult(outcome), state)
            shown(text)
        }
        capture("zip-failed")
        shown("Закрыть").performClick()
        ui.runOnIdle { assertEquals(RadioAction.DismissCatalogResult, sent.last()) }
        showZip(CatalogUpdate.Idle, state)

        shown("Диагностика").performClick()
        shown("Показания")
        ui.onNodeWithText("Журнал сохранён: Download/heterodyne-log.txt, 2048 байт")
            .performScrollTo().assertIsDisplayed()
        capture("diagnostics")
        shown("Режим разработчика").performClick()
        shown("Команды")
        shown("Повысить частоту · TUNEDOWN").assertIsEnabled().performClick()
        ui.runOnIdle { assertEquals(RadioAction.RunDiagnostic(DiagnosticAction.StepFrequencyUp), sent.last()) }
        shown("Понизить частоту · TUNEUP").assertIsNotEnabled()
        capture("commands")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Журнал"))
        shown("Журнал")
        ui.runOnIdle { state.value = state.value.copy(diagnostics = state.value.diagnostics.copy(developerEnabled = false)) }
        ui.onNodeWithText("Режим разработчика").assertDoesNotExist()
        ui.onNodeWithText("Команды").assertDoesNotExist()

        shown("О приложении").performClick()
        shown("Источник: vcfm.ru ↗").performClick()
        shown("Нет приложения для открытия ссылки")
        capture("about")
    }

    private fun shown(text: String) = ui.onNodeWithText(text).assertIsDisplayed()

    private fun showZip(update: CatalogUpdate, state: androidx.compose.runtime.MutableState<RadioUiState>) =
        ui.runOnIdle { state.value = state.value.copy(stations = state.value.stations.copy(catalogUpdate = update)) }

    private fun capture(scene: String) {
        if (InstrumentationRegistry.getArguments().getString("capture") != "true") return
        failureEvidence.mark("Снять кадр сценария", scene)
        ui.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("screencap -p /data/local/tmp/447-$scene.png").use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it.dup()).readBytes()
            }
    }
}
