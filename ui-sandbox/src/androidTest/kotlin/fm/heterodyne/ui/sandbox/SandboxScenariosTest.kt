package fm.heterodyne.ui.sandbox

import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.provider.Settings
import android.view.WindowInsets
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.performClick as clickNode
import java.io.File
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.json.JSONObject
import fm.heterodyne.testing.UiFailureEvidence
import org.junit.rules.RuleChain
import org.junit.Rule
import kotlin.math.roundToInt
import org.junit.Test

class SandboxScenariosTest {
    private val ui = createAndroidComposeRule<SandboxActivity>()
    private val failureEvidence = UiFailureEvidence(ui, SandboxActivity::class.java)
    @get:Rule val rules: RuleChain = RuleChain.outerRule(ui).around(failureEvidence)

    private fun SemanticsNodeInteraction.performClick() = failureEvidence.record("Нажать элемент") { clickNode() }

    private fun scenario(title: String) {
        failureEvidence.mark("Открыть список сценариев")
        ui.onNodeWithText("Сценарии").clickNode()
        failureEvidence.mark("Открыть сценарий «$title»", title)
        ui.onNodeWithText(title).clickNode()
    }

    private fun next() = ui.onNodeWithTag("next-cue").performClick()
    private fun frequency(text: String) = ui.onNodeWithTag("efir-frequency").assertTextEquals(text)
    private fun text(value: String) = ui.onNodeWithText(value)

    @Test fun workingAndDisconnectedReceiver() {
        frequency("90,3")
        ui.onNodeWithTag("efir-name").assertTextEquals("Маяк стенда")
        text("Старт").performClick()
        text("Стоп").performClick()
        scenario("Нет USB")
        ui.onNodeWithContentDescription("Сохранённая Станция 90,3").assertExists()
        text("Подборка: Первая").performClick()
        text("Вторая").performClick()
        text("Подборка: Вторая").assertExists()
        frequency("90,3")
    }

    @Test fun targetAndConfirmationFollowTheScriptClock() {
        scenario("Переход")
        frequency("90,3")
        ui.onNodeWithContentDescription("Цель 101,2").assertExists()
        ui.onNodeWithContentDescription("Подтверждённая Станция 90,3").assertExists()
        next()
        ui.onNodeWithTag("efir-status").assertTextEquals("ожидание")
        next()
        frequency("101,2")
        ui.onNodeWithContentDescription("Подтверждённая Станция 101,2").assertExists()
        ui.onNodeWithContentDescription("Цель 101,2").assertDoesNotExist()
        scenario("Ошибка Перехода")
        next()
        next()
        frequency("90,3")
        text("Проверить связь").assertIsEnabled().performClick()
    }

    @Test fun recreateKeepsThePendingTransitionAndManualTimeConsumesPassedCues() {
        scenario("Переход")
        next()
        ui.activityRule.scenario.recreate()
        text("301 мс").assertExists()
        ui.onNodeWithTag("efir-status").assertTextEquals("ожидание")
        ui.onNodeWithTag("next-cue").assertTextEquals("Далее · Ответ")
        text("+1 с").performClick()
        frequency("101,2")
        ui.onNodeWithTag("next-cue").assertDoesNotExist()
    }

    @Test fun manualTimeSkipsBothPassedCheckpoints() {
        scenario("Переход")
        text("+1 с").performClick()
        frequency("101,2")
        ui.onNodeWithTag("next-cue").assertDoesNotExist()
    }

    @Test fun searchesWithoutAReplyExpireInBothDirections() {
        for ((name, arrow) in listOf("Идёт Поиск" to "▶", "Станция не найдена в сценарии" to "◀")) {
            scenario(name)
            ui.onNodeWithTag("efir-status").assertTextEquals("идёт поиск…")
            ui.onNodeWithContentDescription("Поиск $arrow").assertIsNotEnabled()
            next()
            ui.onNodeWithTag("efir-status").assertTextEquals("Поиск не завершён")
            frequency("90,3")
        }
    }

    @Test fun focusEffectsKeepPlaybackRunning() {
        scenario("Потерян фокус")
        for (effect in listOf("Без звука", "Обычная громкость", "Тише", "Постоянная потеря")) {
            next()
            text(effect).assertExists()
            text("Стоп").assertIsEnabled()
        }
    }

    @Test fun selectionChangesOrderWithoutTuning() {
        scenario("Изменена Подборка")
        next()
        text("Подборка: Вторая").assertExists()
        text("1 · Орбита стенда").assertExists()
        frequency("90,3")
    }

    @Test fun profileSelectionAndDetachRemoveReceiverCapabilities() {
        scenario("Два профиля")
        text("Приём и звук").performClick()
        ui.onNodeWithContentDescription("Без Поиска").performClick()
        text("← Эфир").performClick()
        ui.onNodeWithContentDescription("Поиск ▶").assertDoesNotExist()
        ui.onNodeWithContentDescription("Подтверждённая Станция 90,3").assertDoesNotExist()
        next()
        text("Приёмник отключён").assertExists()
    }

    @Test fun motionClosesParkingAndDeveloperTools() {
        scenario("Движение и стоянка")
        text("Сервис").performClick()
        text("Режим разработчика").performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Синтетическая диагностика"))
        text("Синтетическая диагностика").assertIsDisplayed()
        next()
        frequency("90,3")
        text("Синтетическая диагностика").assertDoesNotExist()
        ui.onNodeWithContentDescription("Поиск ▶").assertDoesNotExist()
        repeat(6) { ui.onNodeWithContentDescription("Стоянка").performClick() }
        frequency("90,3")
        ui.onNodeWithContentDescription("Стоянка").performClick()
        text("← Эфир").performClick()
        ui.onNodeWithContentDescription("Поиск ▶").assertDoesNotExist()
        next()
        ui.onNodeWithContentDescription("Стоянка").assertIsEnabled()
    }

    @Test fun parkingShowsSelectionsAfterExplicitCityChoiceWithoutRetuning() {
        scenario("Выбор города")
        text("Выбрать город").assertIsDisplayed().performClick()
        ui.onNodeWithTag("city-query").performTextReplacement("старый")
        ui.onNodeWithTag("city:retired").performClick()
        ui.onNodeWithContentDescription("Удалить Регион Саратовская область / Старый город").performClick()
        text("Удалить Регион и Подборки").performClick()
        text("Назад").performClick()
        text("Мои подборки").performClick()
        text("Город не выбран").assertIsDisplayed()
        text("Выбрать город").performClick()
        ui.onNodeWithTag("city-query").performTextReplacement("югра")
        ui.onNodeWithTag("city:svetlyy-north").performClick()
        text("Назад").performClick()
        ui.onNode(hasText("Подборки") and hasAnyAncestor(hasTestTag("parking-menu"))).assertIsSelected()
        text("Добавить Станцию").assertIsDisplayed()
        text("← Эфир").performClick()
        frequency("90,3")
    }

    @Test fun searchDistinguishesLongNamesakesAndMotionClosesThePicker() {
        scenario("Выбор города")
        text("Выбрать город").performScrollTo().performClick()
        text("Светлый ✓").assertIsDisplayed()
        val field = ui.onNodeWithTag("city-query")
        field.performTextReplacement("гггщщщ")
        text("Ничего не найдено").assertIsDisplayed()
        ui.onNodeWithContentDescription("Очистить поиск").performClick()
        text("Светлый ✓").assertIsDisplayed()
        field.assertIsNotFocused().performClick()
        field.performTextInput("свет")
        val north = ui.onNodeWithTag("city:svetlyy-north")
        val south = ui.onNodeWithTag("city:svetlyy-south")
        val area = ui.onNodeWithTag("area:Оренбургская область")
        area.performClick().assertIsSelected()
        north.assertDoesNotExist()
        area.performClick().assertIsNotSelected()
        south.assertIsSelected()
        ui.onNodeWithTag("area:Ханты-Мансийский автономный округ — Югра").performClick()
        south.assertDoesNotExist()
        field.assertIsFocused().performTextReplacement("югра свет")
        north.assertTextEquals("Светлый", "Ханты-Мансийский автономный округ — Югра", "1 станция")
        next() // Simulate one failed write.
        north.performClick()
        text("Не удалось сохранить выбор города «Светлый» · Ханты-Мансийский автономный округ — Югра").assertIsDisplayed()
        field.assertIsFocused()
        north.assertIsNotSelected()
        text("Повторить").performClick()
        field.assertIsNotFocused().assertTextEquals("югра свет")
        north.assertIsSelected()
        ui.onNodeWithContentDescription("Очистить поиск").performClick()
        text("Частые").performClick()
        north.assertIsSelected().performClick()
        text("К городам").assertIsDisplayed()
        text("Назад").performClick()
        text("Выбрать город").performScrollTo().performClick()
        field.performTextReplacement("старый")
        text("Старый город · устарел").assertIsDisplayed()
        ui.onNodeWithContentDescription("Удалить Регион Саратовская область / Старый город").performClick()
        text("Отмена").performClick()
        next()
        ui.onNodeWithTag("settings-regions").assertDoesNotExist()
        ui.onNodeWithTag("efir-status").assertTextEquals("Светлый")
        frequency("90,3")
    }

    @Test fun parkingChangesOnlyThePsLineAndExpiredRdsLeavesTheTitle() {
        scenario("Эфирное имя и RadioText")
        ui.onNodeWithTag("efir-name").assertTextEquals("Маяк стенда")
        ui.onNodeWithTag("efir-rds").assertTextEquals("Концерт")
        ui.onNodeWithContentDescription("Стоянка").performClick()
        text("Приём и звук").performClick()
        text("Скрывать").performScrollTo().assertIsSelected()
        text("При отличии").performScrollTo().performClick()
        text("← Эфир").performClick()
        ui.onNodeWithTag("efir-rds").assertTextEquals("MAYAK FM · Концерт")
        next()
        ui.onNodeWithTag("efir-rds").assertDoesNotExist()
        ui.onNodeWithTag("efir-name").assertTextEquals("Маяк стенда")
    }

    @Test fun bothThemesRenderTheSameConfirmedStation() {
        scenario("Светлая и тёмная Темы")
        text("Светлая").assertExists()
        frequency("90,3")
        checkImage("light")
        next()
        text("Тёмная").assertExists()
        frequency("90,3")
        checkImage("dark")
    }

    private fun checkImage(theme: String) {
        val radio = ui.onNodeWithTag("sandbox-radio")
        val bounds = radio.fetchSemanticsNode().boundsInWindow
        verifyReferenceProfile(bounds)
        val actual = radio.captureToImage().asAndroidBitmap()
        val directory = ui.activity.cacheDir
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val expected = assets.open("sandbox-$theme.png").use(BitmapFactory::decodeStream)
        actual.save(File(directory, "sandbox-$theme.png"))
        if (expected.sameAs(actual)) return
        actual.save(File(directory, "sandbox-$theme-actual.png"))
        val diff = Bitmap.createBitmap(maxOf(actual.width, expected.width),
            maxOf(actual.height, expected.height), Bitmap.Config.ARGB_8888)
        for (y in 0 until diff.height) for (x in 0 until diff.width) {
            if (x >= actual.width || y >= actual.height || x >= expected.width || y >= expected.height ||
                actual.getPixel(x, y) != expected.getPixel(x, y)) diff.setPixel(x, y, Color.RED)
        }
        diff.save(File(directory, "sandbox-$theme-diff.png"))
        throw AssertionError("Different $theme reference. See cache/sandbox-$theme{,-actual,-diff}.png")
    }

    private fun verifyReferenceProfile(bounds: Rect) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val catalog = instrumentation.context.assets.open("profiles.json").bufferedReader().use {
            JSONObject(it.readText())
        }
        val name = "sandbox-reference"
        val profile = catalog.getJSONObject("profiles").getJSONObject(name)
        fun dimensions(key: String) = profile.getJSONArray(key).let { "${it.getInt(0)}x${it.getInt(1)}" }
        val image = catalog.getString("image").split(';')
        val expected = mapOf(
            "API" to image[1].removePrefix("android-").toInt(),
            "ABI" to image[3],
            "imageFingerprint" to catalog.getString("imageFingerprint"),
            "physicalDisplay" to dimensions("display"),
            "window" to dimensions("display"),
            "locale" to catalog.getString("locale"),
            "systemInsets" to profile.getJSONArray("systemInsets").let { values ->
                (0 until values.length()).joinToString(",") { values.getInt(it).toString() }
            },
            "densityDpi" to catalog.getInt("densityDpi"),
            "fontScale" to profile.getDouble("fontScale").toFloat(),
            "landscape" to (catalog.getString("orientation") == "landscape"),
            "hardwareKeyboard" to catalog.getBoolean("hardwareKeyboard"),
            "showImeWithHardwareKeyboard" to profile.getBoolean("showImeWithHardwareKeyboard"),
            "IME visible" to false,
            "radioArea" to dimensions("radioArea"),
        )
        val actual = ui.runOnIdle {
            val activity = ui.activity
            val configuration = activity.resources.configuration
            val display = requireNotNull(activity.display).mode
            val metrics = activity.windowManager.currentWindowMetrics
            val window = metrics.bounds
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val insets = requireNotNull(activity.window.decorView.rootWindowInsets)
            mapOf(
                "API" to Build.VERSION.SDK_INT,
                "ABI" to Build.SUPPORTED_ABIS.first(),
                "imageFingerprint" to Build.FINGERPRINT,
                "physicalDisplay" to "${display.physicalWidth}x${display.physicalHeight}",
                "window" to "${window.width()}x${window.height()}",
                "locale" to configuration.locales[0].toLanguageTag(),
                "systemInsets" to "${bars.left},${bars.top},${bars.right},${bars.bottom}",
                "densityDpi" to configuration.densityDpi,
                "fontScale" to configuration.fontScale,
                "landscape" to (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE),
                "hardwareKeyboard" to (configuration.keyboard == Configuration.KEYBOARD_QWERTY),
                "showImeWithHardwareKeyboard" to (Settings.Secure.getInt(
                    activity.contentResolver, "show_ime_with_hard_keyboard", 0
                ) == 1),
                "IME visible" to insets.isVisible(WindowInsets.Type.ime()),
                "radioArea" to "${bounds.width.roundToInt()}x${bounds.height.roundToInt()}",
            )
        }
        val differences = expected.entries.filter { actual[it.key] != it.value }.joinToString {
            "${it.key}: expected ${it.value}, got ${actual[it.key]}"
        }
        check(differences.isEmpty()) { "Emulator configuration mismatch ($name): $differences" }
    }

    private fun Bitmap.save(file: File) = file.outputStream().use {
        check(compress(Bitmap.CompressFormat.PNG, 100, it))
    }
}
