package fm.heterodyne.ui.sandbox

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asAndroidBitmap
import android.graphics.Bitmap
import android.provider.Settings
import android.view.WindowInsets
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

        shown("Сервис").performClick()
        shown("Диагностика").performClick()
        shown("Версия приложения")
        ui.onNodeWithText("Журнал сохранён: Download/heterodyne-log.txt, 2,0 КБ")
            .performScrollTo().assertIsDisplayed()
        capture("diagnostics")
        ui.onNodeWithText("Инструменты").performScrollTo().assertIsDisplayed().performClick()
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

        shown("Сервис").performClick()
        shown("О приложении").performClick()
        shown("Источник: vcfm.ru ↗").performClick()
        shown("Нет приложения для открытия ссылки")
        capture("about")
    }

    @Test fun lampParkingSectionsKeepTheirActionsAndCanBeCaptured() {
        val args = InstrumentationRegistry.getArguments()
        val dark = args.getString("theme") != "light"
        val initial = initialSnapshot(Scenario.Profiles)
        val state = initial.copy(settings = initial.settings.copy(
            theme = if (dark) ThemeChoice.Dark else ThemeChoice.Light,
            resolvedTheme = if (dark) ResolvedTheme.Dark else ResolvedTheme.Light, palette = Palette.Amber),
            diagnostics = initial.diagnostics.copy(developerEnabled = true,
                detail = DeveloperDetail(emptySet(), emptyList(), null,
                    AudioMetrics(null, null, null, null, null, null, null, null, null),
                    listOf("Синтетическая диагностика"), null, null)),
            enabled = setOf(Control.ExitParking, Control.SelectRegion, Control.Edit, Control.ChangeSetting))
        ui.activityRule.scenario.onActivity { activity ->
            args.getString("scale")?.let { assertEquals(it.toFloat(), activity.resources.configuration.fontScale, 0.01f) }
            activity.setContent {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val viewport = Modifier.testTag("lamp-parking-viewport")
                    Box(if (args.getString("capture") == "true") viewport.requiredSize(1200.dp, 628.dp) else viewport) {
                        RadioSnapshot(state, {})
                    }
                }
            }
        }

        fun awaitKeyboard(visible: Boolean) {
            ui.waitUntil(timeoutMillis = 5_000) {
                ui.runOnIdle {
                    ui.activity.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.ime()) == visible
                }
            }
        }

        fun navigate(title: String) {
            ui.onNode(hasText(title) and hasAnyAncestor(hasTestTag("parking-menu")))
                .assertIsDisplayed().performClick().assertIsSelected()
        }

        shown("Выбрать город")
        capturePanel("parking")
        shown("Выбрать город").performClick()
        ui.onNodeWithTag("city-query").assertIsDisplayed()
        capturePanel("city")
        shown("Назад").performClick()
        navigate("Подборки")
        shown("Добавить Станцию")
        capturePanel("collections")
        shown("Добавить Станцию").performClick()
        ui.onNodeWithTag("station-frequency").assertIsDisplayed()
        shown("Отмена")
        capturePanel("station-form")
        ui.onNodeWithTag("station-name").performTextReplacement("Новая Станция")
        ui.onNodeWithTag("station-frequency").performClick().assertIsFocused().performTextReplacement("200,0")
        val expectsKeyboard = ui.runOnIdle {
            Settings.Secure.getInt(ui.activity.contentResolver, "show_ime_with_hard_keyboard", 0) != 0
        }
        // The IME show request can still be queued when the compose actions complete.
        if (expectsKeyboard) awaitKeyboard(visible = true)
        shown("Сохранить Станцию").performClick()
        shown("Введите FM-частоту 87,5–108,0 МГц с шагом 0,1")
        capturePanel("station-error")
        shown("Отмена").performClick()
        failureEvidence.mark("Дождаться закрытия клавиатуры")
        awaitKeyboard(visible = false)
        navigate("Приём и звук")
        ui.onNodeWithTag("autostart-switch").assertIsDisplayed()
        capturePanel("receive")
        navigate("Вид")
        shown("Тема")
        capturePanel("appearance")
        navigate("Доступ")
        ui.onNodeWithTag("gps-lock").assertIsDisplayed()
        capturePanel("access")
        navigate("Сервис")
        shown("Диагностика")
        capturePanel("service")
        shown("Диагностика").performClick()
        shown("Версия приложения")
        capturePanel("diagnostics")
        ui.onNodeWithText("Инструменты").performScrollTo().assertIsDisplayed().performClick()
        shown("Команды")
        capturePanel("tools")
        shown("Назад").performClick()
        shown("Назад").performClick()
        shown("О приложении").performClick()
        shown("Heterodyne FM")
        capturePanel("about")
        navigate("Стоянка")
        shown("Справочник").performClick()
        shown("Активная версия")
        capturePanel("catalog")
    }

    private fun capturePanel(scene: String) {
        if (InstrumentationRegistry.getArguments().getString("capture") != "true") return
        ui.waitForIdle()
        val visible = CountDownLatch(1)
        ui.runOnIdle {
            val root = ui.activity.window.decorView
            root.postOnAnimation { root.postOnAnimation { visible.countDown() } }
        }
        assertTrue("The updated frame must reach the compositor", visible.await(5, TimeUnit.SECONDS))
        val viewport = ui.onNodeWithTag("lamp-parking-viewport")
        val bitmap = if (scene.startsWith("station-")) {
            val bounds = viewport.getUnclippedBoundsInRoot()
            val position = IntArray(2)
            ui.runOnIdle { ui.activity.findViewById<android.view.View>(android.R.id.content).getLocationOnScreen(position) }
            val screen = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            Bitmap.createBitmap(screen, position[0] + bounds.left.value.toInt(), position[1] + bounds.top.value.toInt(), 1200, 628)
        } else viewport.captureToImage().asAndroidBitmap()
        assertEquals(1200, bitmap.width)
        assertEquals(628, bitmap.height)
        val directory = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        File(directory, "491-$scene.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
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
