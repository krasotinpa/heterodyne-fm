package fm.heterodyne.app.test

import android.content.ContentUris
import android.os.Bundle
import android.provider.MediaStore
import android.os.SystemClock
import android.view.ViewTreeObserver
import android.view.WindowInsets
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.util.concurrent.atomic.AtomicLong
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.*
import androidx.compose.ui.test.performClick as clickNode
import androidx.compose.ui.test.performScrollTo as scrollToNode
import androidx.compose.ui.test.performScrollToKey as scrollToKey
import androidx.compose.ui.test.performScrollToNode as scrollToMatch
import androidx.compose.ui.test.performTextInput as inputText
import androidx.compose.ui.test.performTextReplacement as replaceText
import androidx.compose.ui.test.performTextClearance as clearText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fm.heterodyne.app.BuildConfig
import fm.heterodyne.app.MainActivity
import fm.heterodyne.app.audio.AudioState
import fm.heterodyne.app.preflight.PreflightApplication
import fm.heterodyne.testing.UiFailureEvidence
import fm.heterodyne.ui.contract.Admission
import fm.heterodyne.ui.contract.RadioAction
import fm.heterodyne.ui.contract.ExportState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest
import java.util.Locale

/** Phases are selected explicitly by preflight.py, with ordinary process restarts between them. */
@RunWith(AndroidJUnit4::class)
class Run4UiTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val failureEvidence = UiFailureEvidence(compose, MainActivity::class.java)
    @get:Rule val rules: RuleChain = RuleChain.outerRule(compose).around(failureEvidence)
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as PreflightApplication
    private val selectionName = "Проверка 4"
    private fun note(text: String) = instrumentation.sendStatus(0, Bundle().apply { putString("stream", "$text\n") })
    private fun waitFor(test: () -> Boolean) = compose.waitUntil(15000, test)
    private fun click(text: String) = failureEvidence.record("Нажать «$text»") {
        compose.onNode(hasText(text) and hasClickAction() and !hasSetTextAction()).clickNode()
    }
    private fun setting(text: String) = failureEvidence.record("Прокрутить к настройке «$text»") {
        compose.onNodeWithText(text).scrollToNode()
    }
    private fun SemanticsNodeInteraction.performClick() = failureEvidence.record("Нажать элемент") { clickNode() }
    private fun SemanticsNodeInteraction.performScrollTo() = failureEvidence.record("Прокрутить к элементу") { scrollToNode() }
    private fun SemanticsNodeInteraction.performScrollToKey(key: String) =
        failureEvidence.record("Прокрутить список к строке $key") { scrollToKey(key) }
    private fun SemanticsNodeInteraction.performScrollToNode(matcher: SemanticsMatcher) =
        failureEvidence.record("Прокрутить список к условию ${matcher.description}") { scrollToMatch(matcher) }
    private fun SemanticsNodeInteraction.performTextInput(text: String) =
        failureEvidence.record("Ввести текст") { inputText(text) }
    private fun SemanticsNodeInteraction.performTextReplacement(text: String) =
        failureEvidence.record("Заменить текст") { replaceText(text) }
    private fun SemanticsNodeInteraction.performTextClearance() =
        failureEvidence.record("Очистить текст") { clearText() }

    private fun parked() {
        failureEvidence.mark("Открыть Стоянку", "Стоянка")
        waitFor { app.session.screen.state != null }
        compose.onNodeWithContentDescription("Стоянка").clickNode()
        compose.onNodeWithText("Выбрать город").assertIsDisplayed()
    }
    private val moscow = "Москва / Москва"
    private val yaroslavl = "Ярославская область / Ярославль"

    private fun regionButton() = compose.onNodeWithText("Выбрать город").performScrollTo()

    private fun openCities() {
        val button = regionButton()
        failureEvidence.mark("Открыть список городов", "Выбор города")
        button.clickNode()
    }

    private fun cityRow(id: String, label: String): SemanticsNodeInteraction {
        val area = label.substringBefore(" / ")
        val areas = app.radio.state.value.stations.regionIndex.areas
        failureEvidence.mark("Прокрутить список областей к «$area»")
        compose.onNodeWithTag("settings-areas").performScrollToIndex(areas.keys.indexOf(area))
        compose.onNodeWithTag("area:$area").performClick()
        compose.onNodeWithTag("settings-regions").performScrollToKey(id)
        return compose.onNodeWithTag("city:$id").assert(hasText(label.substringAfter(" / ")))
    }

    private fun selectCity(id: String, label: String) {
        openCities()
        cityRow(id, label).performClick()
        waitFor { app.radio.state.value.stations.activeRegionId == id }
        click("Назад")
    }

    private fun SemanticsNode.containsNode(matches: (SemanticsNode) -> Boolean): Boolean =
        matches(this) || children.any { it.containsNode(matches) }

    /** Time the actual action and draw passes; instrumentation lookup, scroll, idle and assertions are outside. */
    private fun drawTimes(control: SemanticsNodeInteraction, visibleResponse: (SemanticsNode) -> Boolean,
        text: String? = null, dataShown: (SemanticsNode) -> Boolean = visibleResponse): Pair<Long, Long> {
        failureEvidence.mark("Измерить отклик на действие в выборе города", "Выбор города")
        val root = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val observer = compose.activity.window.decorView.viewTreeObserver
        val response = AtomicLong()
        val data = AtomicLong()
        var start = 0L
        val draw = ViewTreeObserver.OnDrawListener {
            val now = SystemClock.elapsedRealtimeNanos()
            if (start > 0 && data.get() == 0L && visibleResponse(root)) {
                response.compareAndSet(0, now)
                if (dataShown(root)) data.compareAndSet(0, now)
            }
        }
        try {
            fun startTiming() {
                observer.addOnDrawListener(draw)
                start = SystemClock.elapsedRealtimeNanos()
            }
            if (text == null) control.performSemanticsAction(SemanticsActions.OnClick) { action ->
                startTiming()
                action()
            } else control.performSemanticsAction(SemanticsActions.SetText) { action ->
                startTiming()
                action(AnnotatedString(text))
            }
            compose.waitUntil(10000) { data.get() > 0 }
        } finally {
            instrumentation.runOnMainSync { observer.removeOnDrawListener(draw) }
        }
        return (response.get() - start) / 1_000_000 to (data.get() - start) / 1_000_000
    }

    @Test fun offlineFullCatalog() {
        parked()
        assertNull(app.session.screen.state!!.selectedRegion)
        val index = app.radio.state.value.stations.regionIndex
        assertEquals(2506, index.cities.size)
        assertEquals(85, index.areas.size)
        assertEquals(8937, index.cities.sumOf { it.stationCount!! })
        fun listVisible(root: SemanticsNode) = root.containsNode {
            it.config.getOrNull(SemanticsProperties.TestTag) == "settings-regions" && !it.boundsInRoot.isEmpty
        }
        val (opened, _) = drawTimes(regionButton(), ::listVisible)
        note("FULL_DIRECTORY_DRAW_MS=$opened")
        val places = listOf(
            Triple("krasnogvardeyskoe-1", "Республика Адыгея / Красногвардейское", 1),
            Triple("krasnogvardeyskoe-29", "Ставропольский край / Красногвардейское", 3)
        )
        for ((index, place) in places.withIndex()) {
            val (id, label, count) = place
            if (index > 0) openCities()
            val (response, data) = drawTimes(cityRow(id, label), { root ->
                app.radio.state.value.stations.activeRegionId == id && root.containsNode { node ->
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
            })
            compose.onNodeWithTag("city:$id").assertIsSelected()
            click("Назад")
            compose.onNodeWithText(label).assertIsDisplayed()
            val screen = app.radio.state.value.stations
            assertEquals(count, screen.catalog.size)
            assertTrue(screen.catalog.all { it.id.startsWith("$id-") && it.name.isNotBlank() && it.frequencyKhz in 87500..108000 })
            assertTrue(screen.catalogSource!!.url.contains("vcfm.ru"))
            note("FULL_CITY_RESPONSE_DRAW_MS=$response FULL_CITY_DATA_DRAW_MS=$data ID=$id STATIONS=$count")
        }
    }

    private fun waitForKeyboard(visible: Boolean) {
        failureEvidence.mark(if (visible) "Дождаться открытия клавиатуры" else "Дождаться закрытия клавиатуры")
        val window = compose.activity.window
        waitFor { compose.runOnUiThread { window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.ime()) == visible } }
    }

    private fun assertAboveKeyboard(vararg tags: String) {
        waitForKeyboard(true)
        val window = compose.activity.window
        val top = compose.runOnUiThread {
            window.decorView.height - window.decorView.rootWindowInsets.getInsets(WindowInsets.Type.ime()).bottom
        }
        val root = compose.onRoot().fetchSemanticsNode()
        if (top - root.boundsInWindow.top < 320 * root.layoutInfo.density.density) {
            compose.onNodeWithText("Найдено · 2").assertDoesNotExist()
        }
        for (tag in tags) {
            val node = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
            val bounds = node.boundsInWindow
            assertEquals(tag, node.size.height.toFloat(), bounds.height, 1f)
            assertTrue("$tag $bounds outside keyboard top $top", bounds.bottom <= top)
        }
    }

    @Test fun filterCitiesWithoutChangingTheConfirmedFrequency() {
        parked()
        waitFor { app.radio.state.value.tuning.confirmed != null }
        val frequency = app.radio.state.value.tuning.confirmed!!.frequencyKhz
        val sends = app.fakeTransport.sendCount
        val field = compose.onNodeWithTag("city-query")
        val samples = listOf(
            Triple("ПУГАЧЁВ", "Саратовская область / Пугачев", "pugachev-65"),
            Triple("пугачев", "Саратовская область / Пугачёв", "pugachyov-65"),
            Triple("светлый", "Архангельская область / Светлый", "svetlyy-32"),
            Triple("све орен", "Оренбургская область / Светлый", "svetlyy-58"),
            Triple("светлый", "Республика Саха (Якутия) / Светлый", "svetlyy-14"),
            Triple("Югра светлый", "Ханты-Мансийский автономный округ — Югра / Светлый", "svetlyy-81"),
        )
        for ((query, label, id) in samples) {
            openCities()
            field.assertIsNotFocused()
            if (id == "pugachev-65") {
                field.performClick()
                val area = "area:Саратовская область"
                val firstRows = mutableSetOf<String>()
                var countShown = false
                fun collectRows(node: SemanticsNode) {
                    val tag = node.config.getOrNull(SemanticsProperties.TestTag).orEmpty()
                    if (!node.boundsInRoot.isEmpty && (tag.startsWith("area:") || tag.startsWith("city:"))) {
                        firstRows.add(tag)
                        if (tag == area) countShown = node.containsNode { child ->
                            child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "2" }
                        }
                    }
                    node.children.forEach(::collectRows)
                }
                // Stop at the first draw of the new query, even if a column still shows old rows.
                val (filtered, _) = drawTimes(field, { root ->
                    val entered = root.containsNode { it.config.getOrNull(SemanticsProperties.EditableText)?.text == query }
                    if (entered) collectRows(root)
                    entered
                }, text = query)
                assertEquals("First search frame", setOf(area, "city:pugachev-65", "city:pugachyov-65"), firstRows)
                assertTrue("First search frame is missing the city count", countShown)
                compose.onNodeWithTag("city:pugachev-65").assertTextEquals("Пугачев", "Саратовская область", "1 станция")
                compose.onNodeWithTag("city:pugachyov-65").assertTextEquals("Пугачёв", "Саратовская область", "6 станций")
                compose.onNodeWithTag(area).assertTextEquals("Саратовская область", "2")
                assertAboveKeyboard(area, "city:pugachev-65", "city:pugachyov-65")
                compose.onNodeWithTag(area).performClick().assertIsSelected()
                waitForKeyboard(true)
                val before = app.radio.state.value.stations
                val block = java.io.File(app.filesDir, "stations.json.tmp")
                assertTrue(block.mkdir())
                try {
                    compose.onNodeWithTag("city:$id").performClick()
                    waitFor { app.radio.state.value.stations.dataIssue == fm.heterodyne.ui.contract.DataIssue.SaveFailed }
                    compose.onNodeWithText("Не удалось сохранить выбор города «${label.substringAfterLast(" / ")}» · ${label.substringBefore(" / ")}").assertIsDisplayed()
                    compose.onNodeWithText("Повторить").assertIsDisplayed()
                    assertEquals(before.activeRegionId, app.radio.state.value.stations.activeRegionId)
                    assertEquals(before.frequentIds, app.radio.state.value.stations.frequentIds)
                } finally { block.delete() }
                note("FILTER_CITY_DRAW_MS=$filtered")
            } else field.performTextReplacement(query)
            compose.onNodeWithTag("settings-regions").performScrollToKey(id)
            val row = compose.onNodeWithTag("city:$id")
            row.performClick().performClick()
            waitFor { app.radio.state.value.stations.activeRegionId == id }
            row.assertIsSelected()
            if (id == "pugachev-65") {
                waitForKeyboard(false)
                compose.onNodeWithTag("area:Саратовская область").assertIsSelected()
                compose.onNodeWithText(label).assertIsDisplayed()
            }
            field.assertTextEquals(query)
            click("Назад")
            compose.onNodeWithText(label).assertIsDisplayed()
            val screen = app.radio.state.value.stations
            assertEquals(when (id) { "pugachyov-65" -> 6; "svetlyy-81" -> 2; else -> 1 }, screen.catalog.size)
            assertTrue(screen.catalog.all { it.id.startsWith("$id-") })
            assertEquals(frequency, app.radio.state.value.tuning.confirmed!!.frequencyKhz)
        }
        openCities()
        field.performClick()
        field.performTextInput("све")
        val orenburg = compose.onNodeWithTag("area:Оренбургская область")
        compose.onNodeWithTag("settings-areas").performScrollToNode(hasTestTag("area:Оренбургская область"))
        orenburg.performClick()
        field.performTextInput("тлый")
        orenburg.assertIsSelected().assertIsDisplayed()
        compose.onNodeWithTag("city:svetlyy-58").assertIsDisplayed()
        compose.onNodeWithTag("city:svetlyy-32").assertDoesNotExist()
        field.performTextInput(" якут")
        orenburg.assertDoesNotExist()
        compose.onNodeWithTag("city:svetlyy-14").assertIsDisplayed()
        field.performTextReplacement("светлый")
        orenburg.assertIsNotSelected()
        compose.onNodeWithTag("city:svetlyy-32").assertIsDisplayed()
        field.performTextClearance()
        waitForKeyboard(true)
        compose.onNodeWithTag("city:svetlyy-81").assertIsSelected().assertIsDisplayed()
        field.performTextReplacement("гггщщщ")
        compose.onNodeWithText("Ничего не найдено").assertIsDisplayed()
        compose.onNodeWithContentDescription("Очистить поиск").performClick()
        waitForKeyboard(false)
        compose.onNodeWithTag("city:svetlyy-81").assertIsSelected().assertIsDisplayed()
        click("Частые")
        compose.onNodeWithTag("city:svetlyy-81").performClick().assertIsSelected()
        compose.onNodeWithText("К городам").assertIsDisplayed()
        field.performTextReplacement("саратовская")
        instrumentation.runOnMainSync {
            val enable = RadioAction.ChangeSetting(fm.heterodyne.ui.contract.SettingChange.GpsLock(true))
            assertEquals(Admission.Accepted, app.radio.submit(enable))
            app.module.updateDriving(true)
        }
        compose.onNodeWithTag("settings-regions").assertDoesNotExist()
        compose.onNodeWithContentDescription("Стоянка").assertIsEnabled().performClick()
        compose.onNodeWithTag("efir-topbar").assertIsDisplayed()
        instrumentation.runOnMainSync {
            app.module.updateDriving(false)
            app.radio.submit(RadioAction.EnterParking)
            val disable = RadioAction.ChangeSetting(fm.heterodyne.ui.contract.SettingChange.GpsLock(false))
            assertEquals(Admission.Accepted, app.radio.submit(disable))
            app.radio.submit(RadioAction.ExitParking)
        }
        assertEquals("svetlyy-81", app.radio.state.value.stations.activeRegionId)
        assertEquals(sends, app.fakeTransport.sendCount)
        assertEquals(frequency, app.radio.state.value.tuning.confirmed!!.frequencyKhz)
    }

    private fun verifyEntry() {
        compose.onNodeWithText("Подборка: $selectionName").assertIsDisplayed()
        compose.onNodeWithTag("station:90500").assertIsDisplayed()
            .assertTextContains("Тест FM 2").assertTextContains("90,5 МГц")
        assertEquals(1, app.session.activeEntries.size)
    }

    @Test fun visualScreens() {
        val args = InstrumentationRegistry.getArguments()
        val theme = requireNotNull(args.getString("theme"))
        require(theme in setOf("Light", "Dark"))
        val configuration = compose.activity.resources.configuration
        assertEquals(args.getString("font")!!.toFloat(), configuration.fontScale, 0.01f)
        assertEquals(160, configuration.densityDpi)
        val automation = instrumentation.uiAutomation
        fun shell(command: String) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
                .use { it.readBytes() }
        }
        val capture = requireNotNull(args.getString("capture"))
        require(capture.matches(Regex("[0-9a-f]{32}-[0-9]+x[0-9]+-1\\.[03]-(light|dark)")))
        val folder = "/data/local/tmp/run4-visual-$capture"
        shell("mkdir $folder")
        fun snap(screen: String) {
            failureEvidence.mark("Снять эталонный кадр", screen)
            compose.waitForIdle()
            // Capture the compositor through Android's shell screencap while this screen is open.
            shell("screencap -p $folder/$screen.png")
        }
        fun activate(text: String) = failureEvidence.record("Вызвать действие «$text»") {
            compose.onNode(hasText(text) and hasClickAction() and !hasSetTextAction())
                .performSemanticsAction(SemanticsActions.OnClick)
        }

        parked()
        if (app.session.screen.state!!.selectedRegion != "moskva") selectCity("moskva", moscow)
        click("Вид")
        setting(if (theme == "Light") "Светлая" else "Тёмная").performClick().assertIsSelected()
        assertEquals(theme, app.getSharedPreferences("appearance", 0).getString("theme", null))
        click("← Эфир")
        waitFor { app.module.transition.confirmed != null }
        snap("efir")
        parked()
        compose.onNodeWithTag("parking-menu").assertIsDisplayed()
        snap("parking")
        click("Приём и звук")
        compose.onNodeWithTag("autostart-switch").assertIsDisplayed()
        snap("settings")
        click("Стоянка")
        openCities()
        cityRow("moskva", "$moscow ✓").assertIsDisplayed()
        snap("regions")
        click("Назад")
        click("Подборки")
        compose.onNodeWithText("Справочник →").assertIsDisplayed()
        snap("stations")
        click("Добавить Станцию")
        compose.onNodeWithTag("station-name").performTextInput("Проверка")
        compose.onNodeWithTag("station-frequency").performTextInput("200,0")
        // Invoke the action without moving the viewport, so clipping remains visible in the PNG.
        activate("Сохранить Станцию")
        compose.onNodeWithText("Введите FM-частоту 87,5–108,0 МГц с шагом 0,1").assertExists()
        snap("station-error")
        click("Отмена")
        waitForKeyboard(false)
        click("Стоянка")
        click("Справочник")
        assertTrue(app.getSharedPreferences("preflight", 0).edit().putString("catalog", "failure").commit())
        updateCatalog()
        setting("Не удалось обновить Справочник").assertIsDisplayed()
        snap("catalog-error")
        click("Сервис")
        click("Диагностика")
        compose.onNodeWithTag("diagnostics-version").assertIsDisplayed()
        snap("diagnostics")
        click("Сервис")
        click("О приложении")
        compose.onNodeWithText("Версия ${BuildConfig.VERSION_NAME}").assertIsDisplayed()
        snap("about")
    }

    @Test fun prepareData() {
        parked()
        click("Сервис")
        click("О приложении")
        compose.onNodeWithText("Версия ${BuildConfig.VERSION_NAME}").assertIsDisplayed()
        assertFalse(BuildConfig.VERSION_NAME.contains("dirty"))
        click("Вид")
        setting("Тёмная").performClick()
        click("Приём и звук")
        setting("Тон").performClick()
        compose.onNodeWithTag("seek-limit").performScrollTo().performClick()
        setting("25 с").performClick()
        compose.onNodeWithTag("autostart-switch").performScrollTo().assertIsOn()
        click("Стоянка")
        selectCity("yaroslavl", yaroslavl)
        selectCity("moskva", moscow)
        click("Подборки")
        failureEvidence.mark("Создать Подборку", "Подборки")
        click("Создать")
        compose.onNodeWithTag("selection-name").performTextReplacement(selectionName)
        click("Создать подборку")
        waitFor { app.session.screen.state?.regionSelections("moskva")?.selections?.any { it.name == selectionName } == true }
        compose.onNodeWithText(selectionName).assertIsSelected()
        compose.onNodeWithText("Сделать активной").assertIsDisplayed().performClick()
        waitFor { app.session.screen.state?.regionSelections("moskva")?.activeName == selectionName }
        click("Добавить Станцию")
        failureEvidence.mark("Ввести название и частоту", "Редактор Станции")
        compose.onNodeWithTag("station-name").performTextInput("Тест FM")
        compose.onNodeWithTag("station-frequency").performTextInput("90,5")
        click("Сохранить Станцию")
        waitFor { app.session.activeEntries.singleOrNull()?.frequencyKhz == 90500 }
        // Storage and IME state can both update before the list has been laid out.
        waitForKeyboard(false)
        val savedRow = compose.onNodeWithTag("station:90500")
        failureEvidence.mark("Дождаться строки сохранённой Станции", "Редактор Подборки")
        waitFor { savedRow.isDisplayed() }
        savedRow.assertTextContains("Тест FM").performClick()
        compose.onNodeWithTag("station-frequency").assertIsNotEnabled()
        compose.onNodeWithTag("station-name").performTextReplacement("Тест FM 2")
        click("Сохранить Станцию")
        waitFor { app.session.activeEntries.singleOrNull()?.name == "Тест FM 2" }
        click("Добавить Станцию")
        compose.onNodeWithTag("station-name").performTextInput("Ошибка FM")
        compose.onNodeWithTag("station-frequency").performTextInput("200,0")
        click("Сохранить Станцию")
        compose.onNodeWithText("Введите FM-частоту 87,5–108,0 МГц с шагом 0,1").assertIsDisplayed()
        click("Отмена")
        waitForKeyboard(false)
        failureEvidence.mark("Дождаться строки после отмены", "Редактор Подборки")
        waitFor { savedRow.isDisplayed() }
        verifyEntry()
        // Explicit Stop persists lastPlayed=false before the host starts a fresh process.
        click("← Эфир")
        click("Старт")
        waitFor { app.module.audioState == AudioState.Playing }
        click("Стоп")
        waitFor { app.module.audioState == AudioState.Stopped }
        // The public callback queues behind pending storage writes; no private-file polling.
        val stored = java.util.concurrent.atomic.AtomicBoolean(false)
        app.session.readLaunchStation { stored.set(true) }
        waitFor { stored.get() }
        note("PREPARE_PID=${android.os.Process.myPid()}")
        note("A/B prepared: version, settings, regions, create/edit/invalid station, explicit Stop")
    }

    @Test fun verifyPersistence() {
        parked()
        click("Вид")
        setting("Тёмная").assertIsSelected()
        click("Приём и звук")
        setting("Тон").assertIsSelected()
        compose.onNodeWithTag("seek-limit").performScrollTo().assert(hasText("25 с"))
        compose.onNodeWithTag("autostart-switch").performScrollTo().assertIsOn()
        click("Стоянка")
        compose.onNodeWithText(moscow).assertIsDisplayed()
        click("Подборки")
        verifyEntry()
        assertEquals(AudioState.Stopped, app.module.audioState)
        note("PERSISTENCE_PID=${android.os.Process.myPid()}")
        note("B6 passed in new process: settings, active selection, renamed 90500, stopped")
    }

    private fun updateCatalog(timeout: Long = 15000) {
        setting("Обновить Справочник").performClick()
        val queued = java.util.concurrent.atomic.AtomicBoolean(false)
        app.session.readLaunchStation { queued.set(true) }
        waitFor { queued.get() }
        compose.waitForIdle()
        compose.waitUntil(timeout) { app.session.screen.catalogUpdateResult != null && !app.session.screen.catalogUpdateBusy }
    }

    @Test fun realHttps() {
        assertTrue(app.getSharedPreferences("preflight", 0).edit().putString("catalog", "https").commit())
        parked()
        click("Справочник")
        updateCatalog(150000)
        val result = app.session.screen.catalogUpdateResult!!
        note("REAL_HTTPS outcome=$result")
        assertTrue("Actual HTTPS failed: $result", result == "Нет обновлений" || result.startsWith("Справочник обновлён: Ревизия "))
        // A repeated successful real request must not reinstall the same release.
        updateCatalog(150000)
        setting("Нет обновлений").assertIsDisplayed()
        click("Подборки")
        verifyEntry()
    }

    @Test fun catalogFixtures() {
        parked()
        click("Стоянка")
        click("Справочник")
        assertTrue(app.getSharedPreferences("preflight", 0).edit().putString("catalog", "failure").commit())
        updateCatalog()
        setting("Не удалось обновить Справочник").assertIsDisplayed()
        click("Стоянка")
        openCities()
        cityRow("moskva", "$moscow ✓").assertIsDisplayed()
        cityRow("yaroslavl", yaroslavl).assertIsDisplayed()
        cityRow("moskva", "$moscow ✓").performClick()
        click("Назад")
        click("Подборки")
        verifyEntry()
        click("Стоянка")
        click("Справочник")
        assertTrue(app.getSharedPreferences("preflight", 0).edit().putString("catalog", "fixture").commit())
        updateCatalog()
        setting("Справочник обновлён: Ревизия 9999-01-01").assertIsDisplayed()
        updateCatalog()
        assertEquals("Нет обновлений", app.session.screen.catalogUpdateResult)
        setting("Нет обновлений").assertIsDisplayed()
        click("Подборки")
        verifyEntry()
        note("CATALOG_FIXTURES passed: synthetic failure, atomic install 9999-01-01, no update, selection unchanged")
    }

    @Test fun verifyCatalogAndExport() {
        parked()
        click("Подборки")
        verifyEntry()
        click("Стоянка")
        click("Справочник")
        assertTrue(app.getSharedPreferences("preflight", 0).edit().putString("catalog", "fixture").commit())
        updateCatalog()
        assertEquals("Нет обновлений", app.session.screen.catalogUpdateResult)
        exportJournals()
    }

    @Test fun exportRebootJournals() {
        parked()
        exportJournals()
    }

    @Test fun exportWhilePlaying() {
        waitFor { app.session.screen.state != null && app.module.transition.confirmed != null }
        compose.runOnIdle { assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.TuneFrequency(97700)) }) }
        waitFor { app.module.audioCounters.state == AudioState.Playing && app.module.transition.confirmed?.frequencyKhz == 97700 }
        val starts = app.syntheticPcm.starts.get()
        parked()
        exportJournals(count = 1, beforeExport = {
            assertEquals(AudioState.Playing, app.module.audioCounters.state)
            assertEquals(starts, app.syntheticPcm.starts.get())
        })
        assertEquals(AudioState.Playing, app.module.audioCounters.state)
        val publishedBytes = app.module.audioCounters.bytes
        waitFor { app.module.audioCounters.bytes > publishedBytes }
        assertEquals(AudioState.Playing, app.module.audioCounters.state)
        assertEquals(starts, app.syntheticPcm.starts.get())
    }

    private fun exportJournals(count: Int = 2, beforeExport: () -> Unit = {}) {
        click("Сервис")
        click("Диагностика")
        compose.onNodeWithTag("developer-switch").performClick()
        compose.onNodeWithText("Режим разработчика: Вкл").assertIsDisplayed()
        val downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        fun names(): Set<String> = app.contentResolver.query(downloads, arrayOf(MediaStore.Downloads.DISPLAY_NAME),
            null, null, null)!!.use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        val exported = mutableSetOf<String>()
        repeat(count) {
            val before = names()
            beforeExport()
            click("Экспорт Журнала")
            waitFor { app.radio.state.value.diagnostics.export is ExportState.Exported }
            val export = app.radio.state.value.diagnostics.export as ExportState.Exported
            val tenthsOfKb = export.sizeBytes / 100 + (export.sizeBytes % 100 + 50) / 100
            val wholeKb = String.format(Locale.ROOT, "%,d", tenthsOfKb / 10).replace(',', ' ')
            val message = "Журнал сохранён: ${export.path}, $wholeKb,${tenthsOfKb % 10} КБ"
            waitFor { compose.onNodeWithText(message).isDisplayed() }
            assertTrue(export.path.startsWith("Download/"))
            val added = names() - before
            assertEquals(1, added.size)
            val name = added.single()
            assertTrue(exported.add(name))
            app.contentResolver.query(downloads, arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.SIZE,
                MediaStore.Downloads.IS_PENDING, MediaStore.Downloads.RELATIVE_PATH),
                "${MediaStore.Downloads.DISPLAY_NAME}=?", arrayOf(name), null)!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(2))
                assertEquals("Download/", cursor.getString(3))
                val bytes = app.contentResolver.openInputStream(ContentUris.withAppendedId(downloads, cursor.getLong(0)))!!.use { it.readBytes() }
                assertEquals(cursor.getLong(1), bytes.size.toLong())
                assertEquals(bytes.size.toLong(), export.sizeBytes)
                assertTrue(bytes.toString(Charsets.UTF_8).contains("PREFLIGHT"))
                val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                note("MEDIASTORE name=$name bytes=${bytes.size} sha256=$sha pending=0 path=Download/")
                assertFalse(cursor.moveToNext())
            }
        }
        note("X passed: $count unique published MediaStore exports, bytes readable, UI size matches")
    }
}
