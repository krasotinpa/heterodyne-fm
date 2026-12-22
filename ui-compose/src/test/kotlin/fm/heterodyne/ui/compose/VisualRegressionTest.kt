package fm.heterodyne.ui.compose

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import fm.heterodyne.ui.contract.CatalogStationView
import fm.heterodyne.ui.contract.ExportState
import fm.heterodyne.ui.contract.Palette
import fm.heterodyne.ui.contract.RadioUiState
import fm.heterodyne.ui.contract.SelectionView
import fm.heterodyne.ui.contract.ResolvedTheme
import fm.heterodyne.ui.contract.ScaleMarker
import fm.heterodyne.ui.contract.TuningPhase
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

private const val COMPACT = "ru-rRU-w1024dp-h600dp-land-mdpi"
private const val DESIGN_A = "ru-rRU-w1200dp-h628dp-land-mdpi"
private const val STANDARD = "ru-rRU-w1280dp-h720dp-land-mdpi"
private const val WIDE = "ru-rRU-w1920dp-h1080dp-land-mdpi"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = STANDARD)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class VisualRegressionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var focus: FocusManager
    private val confirmed = station(97700, "Радио Маяк")
    private val stations = stationsView(
        entries = listOf(station(87500, "Первая"), confirmed),
        catalog = listOf(CatalogStationView("mayak", 97700, "Радио Маяк"),
            CatalogStationView("vesna", 101700, "Радио Весна")),
    )

    @Before fun startFromFixedTime() {
        assertTrue(SystemClock.setCurrentTimeMillis(1_000L))
    }

    @Test fun lightEfirMatchesReference() = emptyEfir(ResolvedTheme.Light, "efir-light")
    @Test fun darkEfirMatchesReference() = emptyEfir(ResolvedTheme.Dark, "efir-dark")

    @Test @Config(qualifiers = COMPACT)
    fun compactLightEfir() = efir(ResolvedTheme.Light, 1f)

    @Test @Config(qualifiers = COMPACT)
    fun compactDarkLargeFontEfir() = efir(ResolvedTheme.Dark, 1.3f)

    @Test @Config(qualifiers = COMPACT)
    fun compactLightDisconnectedEfir() {
        val state = sampleRadio(stations, tuning(TuningPhase.Disconnected, saved = confirmed), connected = false)
        render(state, ResolvedTheme.Light, 1.3f)
        checkReference("efir-disconnected", ResolvedTheme.Light) {
            compose.onNodeWithTag("efir-status").assertTextEquals("Приёмник отключён")
            compose.onNodeWithText("Подключить приёмник").assertIsEnabled()
        }
    }

    @Test @Config(qualifiers = COMPACT)
    fun compactDarkParking() = parkingMenu(ResolvedTheme.Dark, 1f)

    @Test @Config(qualifiers = COMPACT)
    fun compactLightParkingWithoutCity() = parkingWithoutCity(ResolvedTheme.Light, 1f)

    @Test @Config(qualifiers = COMPACT)
    fun compactDarkLargeFontParkingWithoutCity() = parkingWithoutCity(ResolvedTheme.Dark, 1.3f)

    @Test @Config(qualifiers = COMPACT)
    fun compactLightFrequencyErrorMatchesReference() = frequencyError(ResolvedTheme.Light, 1.3f)

    @Test @Config(qualifiers = COMPACT)
    fun compactLightDefaultFontFrequencyError() = frequencyError(ResolvedTheme.Light, 1f)

    @Test @Config(qualifiers = COMPACT)
    fun compactDarkFrequencyErrorMatchesReference() = frequencyError(ResolvedTheme.Dark, 1.3f)

    @Test @Config(qualifiers = COMPACT)
    fun compactDarkDefaultFontFrequencyError() = frequencyError(ResolvedTheme.Dark, 1f)

    @Test fun standardDarkLargeFontEfir() = efir(ResolvedTheme.Dark, 1.3f)
    @Test fun standardLightLargeFontDiagnostics() = diagnostics(ResolvedTheme.Light, 1.3f)

    @Test @Config(qualifiers = WIDE)
    fun wideLightEditor() {
        render(parkedState(), ResolvedTheme.Light, 1f)
        checkReference("editor", ResolvedTheme.Light) { openEditor() }
    }

    @Test @Config(qualifiers = WIDE)
    fun wideDarkDiagnostics() = diagnostics(ResolvedTheme.Dark, 1f)

    @Test @Config(qualifiers = WIDE)
    fun wideLightLargeFontParking() = parkingMenu(ResolvedTheme.Light, 1.3f)

    @Test @Config(qualifiers = WIDE)
    fun wideDarkLargeFontEfir() = efir(ResolvedTheme.Dark, 1.3f)

    @Test @Config(qualifiers = COMPACT)
    fun compactDarkEfir() = efir(ResolvedTheme.Dark, 1f)

    @Test fun standardLightLargeFontEfir() = efir(ResolvedTheme.Light, 1.3f)

    @Test @Config(qualifiers = WIDE)
    fun wideLightEfir() = efir(ResolvedTheme.Light, 1f)

    @Test @Config(qualifiers = WIDE)
    fun wideDarkEfir() = efir(ResolvedTheme.Dark, 1f)

    @Test @Config(qualifiers = WIDE)
    fun wideLightLargeFontEfir() = efir(ResolvedTheme.Light, 1.3f)

    private fun SemanticsNodeInteraction.checkStyle(size: Int, line: Int, ellipsis: Boolean = false) =
        checkStyle(size.toFloat(), line.toFloat(), ellipsis)

    private fun SemanticsNodeInteraction.checkStyle(size: Float, line: Float, ellipsis: Boolean = false) {
        val layouts = mutableListOf<TextLayoutResult>()
        assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertEquals(size, layout.layoutInput.style.fontSize.value, .01f)
        assertEquals(line, layout.layoutInput.style.lineHeight.value, .01f)

        assertEquals(ellipsis, layout.isLineEllipsized(0))
        assertEquals(1, layout.lineCount)
        if (!ellipsis) assertEquals(layout.layoutInput.text.length, layout.getLineEnd(0, visibleEnd = true))
        assertTrue("${layout.layoutInput.text} must fit in ${layout.size}",
            layout.getLineBottom(0) <= layout.size.height && layout.getLineRight(0) <= layout.size.width)
    }

    @Test @Config(qualifiers = "ru-rRU-w935dp-h493dp-land-mdpi")
    fun smallestEfirKeepsWarningButtonsAndFirstRow() {
        val state = sampleRadio(stations.copy(dataIssue = fm.heterodyne.ui.contract.DataIssue.Recovered),
            tuning(TuningPhase.Unresponsive, confirmed = station(108000)), connected = false, parkLargeIcon = true)
        render(state.copy(diagnostics = sampleDiagnostics.copy(developerEnabled = true)), ResolvedTheme.Dark, 1.3f)
        checkReference("efir-warning", ResolvedTheme.Dark) {
            compose.onNodeWithTag("efir-status").assertTextEquals("Модуль не отвечает, переподключите USB").assertIsDisplayed()
            compose.onNodeWithTag("efir-frequency").assertTextEquals("108,0").assertIsDisplayed()
            compose.onNodeWithTag("catalog-grid").assertHeightIsAtLeast(84.dp)
            compose.onNodeWithText("Подключить приёмник").assertHeightIsAtLeast(48.dp)
            val badge = compose.onNodeWithText("РАЗРАБОТЧИК").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            for (tag in listOf("seek-group", "band-scale")) {
                assertFalse(badge.overlaps(compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot))
            }
            assertFalse(badge.overlaps(compose.onNodeWithText("Шаг вверх").fetchSemanticsNode().boundsInRoot))
        }
    }

    @Test @Config(qualifiers = COMPACT)
    fun closeEfirFlagsAndPendingPlate() {
        val state = sampleRadio(stations.copy(catalog = stations.catalog.take(1) +
            CatalogStationView("next", 98000, "Следующая")), tuning(TuningPhase.Waiting, 98000, confirmed))
        render(state.copy(settings = state.settings.copy(scaleMarker = fm.heterodyne.ui.contract.ScaleMarker.Flag)),
            ResolvedTheme.Light, 1.3f)
        checkReference("efir-target", ResolvedTheme.Light) {
            compose.onNodeWithTag("efir-status").assertTextEquals("ожидание")
            compose.onNodeWithTag("efir-frequency").assertTextEquals("97,7")
        }
    }

    @Test @Config(qualifiers = DESIGN_A)
    fun lampDayMatchesApprovedStationData() = lampCards(ResolvedTheme.Light, 1f)

    @Test @Config(qualifiers = DESIGN_A)
    fun lampNightMatchesApprovedStationData() = lampCards(ResolvedTheme.Dark, 1f)

    @Test @Config(qualifiers = DESIGN_A)
    fun lampDayAtLargeText() = lampCards(ResolvedTheme.Light, 1.3f)

    @Test @Config(qualifiers = DESIGN_A)
    fun lampNightAtLargeText() = lampCards(ResolvedTheme.Dark, 1.3f)

    @Test @Config(qualifiers = DESIGN_A)
    fun travellerDayWithRestoredPalettes() = travellerWithRestoredPalettes(ResolvedTheme.Light)

    @Test @Config(qualifiers = DESIGN_A)
    fun travellerNightWithRestoredPalettes() = travellerWithRestoredPalettes(ResolvedTheme.Dark)

    private fun travellerScene(): RadioUiState {
        val catalog = listOf(
            97700 to "Радио Маяк", 90300 to "Авторадио", 92000 to "Москва FM", 101200 to "Орбита",
            87500 to "Бизнес FM", 87900 to "Like FM", 88300 to "Ретро FM", 88700 to "Юмор FM",
            89100 to "Радио Джаз", 89900 to "Рекорд", 90800 to "Relax FM", 91200 to "Спутник",
            93400 to "Мегаполис", 95800 to "Рок FM", 99500 to "Эхо", 104500 to "Волна",
        ).map { (khz, name) -> CatalogStationView("$khz", khz, name) }
        val selection = listOf(97700, 90300, 92000, 104500, 87500, 88700, 90800, 101200, 89100, 88300)
            .map { khz -> station(khz, catalog.first { it.frequencyKhz == khz }.name) }
        return sampleRadio(stationsView(selection, catalog), tuning(confirmed = selection.first()), playing = true)
    }

    private fun travellerWithRestoredPalettes(theme: ResolvedTheme) {
        val scene = travellerScene()
        val state = mutableStateOf(scene.settings.copy(resolvedTheme = theme))
        compose.setContent {
            // Simulate leaving and reopening the screen after restoring each legacy value.
            key(state.value.palette) {
                RadioSnapshot(scene.copy(settings = state.value), {})
            }
        }
        checkReference("traveller-r2-on-air", theme) {
            compose.onNodeWithTag("efir-frequency").assertTextEquals("97,7")
        }
        val reference = renderedBitmap().readPixels()
        for (palette in Palette.entries) {
            compose.runOnIdle { state.value = state.value.copy(palette = palette) }
            assertTrue("$theme/$palette changed the rendered palette",
                reference.contentEquals(renderedBitmap().readPixels()))
        }
    }

    @Test @Config(qualifiers = DESIGN_A)
    fun edgeShadeKeepsPartlyScrolledStationTextLegible() {
        val scene = travellerScene()
        val theme = mutableStateOf(ResolvedTheme.Dark)
        compose.setContent { RadioSnapshot(scene.copy(settings = scene.settings.copy(resolvedTheme = theme.value)), {}) }
        val ribbon = compose.onNodeWithTag("station-ribbon")
        ribbon.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> assertTrue(scroll(26f, 0f)) }
        val bounds = ribbon.fetchSemanticsNode().boundsInRoot
        val left = bounds.left.roundToInt()
        val top = bounds.top.roundToInt()
        for (mode in ResolvedTheme.entries) {
            compose.runOnIdle { theme.value = mode }
            val bitmap = renderedBitmap()
            var contrast = 1f
            for (x in left + 6..left + 14) {
                val bg = androidx.compose.ui.graphics.Color(bitmap.getPixel(x, top + 19)).luminance()
                for (y in top + 25..top + 42) {
                    val fg = androidx.compose.ui.graphics.Color(bitmap.getPixel(x, y)).luminance()
                    contrast = maxOf(contrast, (maxOf(bg, fg) + .05f) / (minOf(bg, fg) + .05f))
                }
            }
            println("$mode частично прокрученная карточка $contrast")
            assertTrue("$mode: contrast inside the scrolling edge was $contrast", contrast >= 4.5f)
        }
    }

    @Test @Config(qualifiers = "w1024dp-h528dp-land-mdpi")
    fun stripeAndOutlineLeaveThePaintedRulerDigitsClear() {
        val transition = mutableStateOf(tuning())
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.3f)) {
                BandScale(emptyList(), emptyList(), transition.value, marker = ScaleMarker.Stripe, height = 112.dp)
            }
        }
        val rulerDigits = listOf(87500 to "87,5", 98000 to "98", 108000 to "108").map { (khz, text) ->
            khz to (compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot)
        }
        val unmarked = renderedBitmap()
        for ((current, target) in listOf(87500 to 98000, 98000 to 108000, 108000 to 87500)) {
            compose.runOnIdle { transition.value = tuning(TuningPhase.Waiting, target, station(current)) }
            val marked = renderedBitmap()
            for ((khz, bounds) in rulerDigits) {
                for (y in bounds.top.toInt() until bounds.bottom.toInt()) {
                    for (x in bounds.left.toInt() until bounds.right.toInt()) {
                        assertEquals("Ruler digits at $khz changed at ($x, $y), confirmed $current, target $target",
                            unmarked.getPixel(x, y), marked.getPixel(x, y))
                    }
                }
            }
        }
    }

    @Test fun keyboardFocusHasItsOwnVisibleStrokeOnWaitingAndConfirmedCards() {
        val theme = mutableStateOf(ResolvedTheme.Light)
        val waiting = mutableStateOf(true)
        lateinit var input: InputModeManager
        compose.setContent {
            input = LocalInputModeManager.current
            HeterodyneTheme(theme.value) {
                Column {
                    Control("Другое действие", true, {})
                    Control("Радио Маяк", true, {}, selected = true, waiting = waiting.value,
                        label = EfirLabel.Plate("97,7", 1, false), panelScale = 1f)
                }
            }
        }
        compose.runOnIdle { assertTrue(input.requestInputMode(InputMode.Keyboard)) }
        val card = compose.onNodeWithText("1 · Радио Маяк")
        for (mode in ResolvedTheme.entries) {
            for (pending in listOf(true, false)) {
                compose.runOnIdle {
                    theme.value = mode
                    waiting.value = pending
                }
                compose.onNodeWithText("Другое действие").performSemanticsAction(SemanticsActions.RequestFocus)
                val bounds = card.assertIsNotFocused().fetchSemanticsNode().boundsInRoot
                val x = bounds.left.roundToInt() + 4
                val y = bounds.center.y.roundToInt()
                val ink = AppearanceColors(mode)[if (pending) "text" else "onAccent"].toArgb()
                assertFalse(renderedBitmap().getPixel(x, y) == ink)
                card.performSemanticsAction(SemanticsActions.RequestFocus)
                card.assertIsFocused()
                assertEquals(ink, renderedBitmap().getPixel(x, y))
            }
        }
    }

    private fun lampCards(theme: ResolvedTheme, fontScale: Float) {
        // Station data and order from the approved option A, with no live receiver.
        val catalog = listOf(
            87500 to "Бизнес FM", 87900 to "Like FM", 88300 to "Ретро FM", 88700 to "Юмор FM",
            89100 to "Радио Джаз", 89900 to "Рекорд", 90300 to "Авторадио", 90800 to "Relax FM",
            91200 to "Спутник", 92000 to "Москва FM", 93400 to "Мегаполис", 95800 to "Рок FM",
            97700 to "Радио Маяк", 99500 to "Эхо", 101200 to "Орбита", 104500 to "Волна",
        ).map { (khz, name) -> CatalogStationView("$khz", khz, name) }
        fun entries(vararg frequencies: Int) = frequencies.map { frequency ->
            station(frequency, catalog.single { it.frequencyKhz == frequency }.name)
        }
        val main = entries(97700, 90300, 92000, 104500, 87500, 88700, 90800, 101200, 89100, 88300)
        val data = stationsView(main, catalog).copy(selections = listOf(
            SelectionView("Основной", main), SelectionView("В дороге", entries(87500, 88300, 89100, 90800)),
            SelectionView("Новая поездка", emptyList()),
        ))
        val state = sampleRadio(data, tuning(confirmed = main.first()), playing = true)
        render(state.copy(settings = state.settings.copy(palette = Palette.Amber)), theme, fontScale)
        val grid = compose.onNodeWithTag("catalog-grid")
        val rowHeight = if (fontScale > 1f) 84.dp else 68.dp
        checkReference("efir-a-auto", theme) {
            grid.assertHeightIsEqualTo(rowHeight * 2 + 8.dp)
            compose.onNodeWithText("Волна").assertHeightIsEqualTo(rowHeight)
        }
        checkReference("efir-a-first", theme) {
            grid.performScrollToIndex(0)
            compose.onNodeWithText("Бизнес FM").assertHeightIsEqualTo(rowHeight)
            compose.onNodeWithText("Relax FM").assertHeightIsEqualTo(rowHeight)
            compose.onNodeWithTag("efir-frequency").assertTextEquals("97,7")
        }
    }

    private fun emptyEfir(theme: ResolvedTheme, reference: String) {
        render(sampleRadio(tuning = tuning(confirmed = station(97700))), theme, 1f)
        checkReference("efir-empty", theme, reference) {
            compose.onNodeWithTag("efir-frequency").assertTextEquals("97,7")
        }
    }

    private fun efir(theme: ResolvedTheme, fontScale: Float) {
        val longName = "Радио Комсомольская правда"
        val data = stationsView(listOf(station(108000, longName), station(87500, "Первая")), stations.catalog)
        render(sampleRadio(data, tuning(confirmed = confirmed)), theme, fontScale)
        checkReference("efir", theme) {
            compose.onNodeWithTag("efir-name").assertTextEquals("Радио Маяк")
            val large = fontScale > 1f
            val configuration = compose.activity.resources.configuration
            val scale = minOf(configuration.screenWidthDp / 1200f, configuration.screenHeightDp / 628f)
            val keyScale = scale.coerceAtLeast(1f)
            val titleScale = scale.coerceAtLeast(.82f)
            val titleSize = (if (configuration.screenWidthDp < 1200) 29 else 34) * keyScale
            compose.onNodeWithTag("efir-name").checkStyle(titleSize, titleSize * 1.16f)
            compose.onNodeWithTag("efir-status").checkStyle(21 * keyScale, 21 * keyScale * 1.16f)
            compose.onNodeWithTag("efir-topbar").assertHeightIsAtLeast(if (large) 100.dp else 88.dp)
            compose.onNodeWithText("МГц").assertIsDisplayed()
            compose.onNodeWithText("Поиск").checkStyle(
                (if (large) 18.5f else 21f) * keyScale, (if (large) 19.2f else 22f) * keyScale)
            val memoryHeight = (104 * scale).coerceAtLeast(if (large) 86f else 64f)
            compose.onNodeWithText("1 · $longName").assertHeightIsEqualTo((memoryHeight - 7 * scale).roundToInt().dp)
                .assertWidthIsEqualTo((185 * scale).roundToInt().dp)
            val name = compose.onNodeWithText(longName, useUnmergedTree = true)
            name.checkStyle(23 * titleScale, 23 * 1.14f * titleScale, ellipsis = true)
            val frequency = compose.onNodeWithText("01 · 108,0", useUnmergedTree = true)
            frequency.checkStyle(19 * titleScale, 19 * 1.14f * titleScale)
            assertTrue(name.fetchSemanticsNode().boundsInRoot.bottom <= frequency.fetchSemanticsNode().boundsInRoot.top)
            compose.onNodeWithText("101,7", useUnmergedTree = true).checkStyle(19 * titleScale, 19 * 1.14f * titleScale)
            val edgeSize = if (configuration.screenWidthDp < 1200) {
                if (large) 19 else 16
            } else {
                if (large) 22 else 19
            }
            val edgeFont = with(compose.density) { (edgeSize * keyScale).dp.toSp().value }
            for (text in listOf("Станция", "Шаг")) {
                val labels = compose.onAllNodesWithText(text, useUnmergedTree = true).assertCountEquals(2)
                repeat(2) { labels[it].checkStyle(edgeFont, edgeFont * 1.12f) }
            }
            compose.onNodeWithText("Старт").assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithTag("start-icon", useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test @Config(qualifiers = COMPACT)
    fun parkingKeepsFullFrequenciesBelowLongNamesInBothColumns() {
        val title = "Длинное название радиостанции"
        val data = stationsView(entries = listOf(station(108000, title)),
            catalog = listOf(CatalogStationView("long", 108000, title)))
        render(parking(data), ResolvedTheme.Light, 1.3f)
        compose.onNodeWithText("Подборки", useUnmergedTree = true).checkStyle(24, 30)
        openEditor()
        for (action in listOf("Сделать активной", "Создать", "Переименовать", "Удалить Подборку",
            "Добавить Станцию", "Сохранить текущую частоту")) {
            val node = compose.onNodeWithText(action).assertIsDisplayed().fetchSemanticsNode()
            assertEquals(action, node.size.width.toFloat(), node.boundsInRoot.width, 1f)
        }
        compose.onNodeWithText("Справочник →").checkStyle(28, 34)
        val names = compose.onAllNodesWithText(title, useUnmergedTree = true).assertCountEquals(2)
        val frequencies = compose.onAllNodesWithText("108,0 МГц", useUnmergedTree = true).assertCountEquals(2)
        repeat(2) { i ->
            names[i].checkStyle(21, 23, ellipsis = true)
            frequencies[i].checkStyle(20, 23)
            val name = names[i].fetchSemanticsNode().boundsInRoot
            val frequency = frequencies[i].fetchSemanticsNode().boundsInRoot
            assertTrue(name.bottom <= frequency.top)
        }
    }

    private fun parkedState() = parking(stations, confirmed, connected = true)

    private fun parkingMenu(theme: ResolvedTheme, fontScale: Float) {
        render(parkedState(), theme, fontScale)
        checkReference("parking", theme) {
            compose.onNodeWithTag("parking-menu").assertExists()
            compose.onNodeWithText("Выбрать город").assertIsDisplayed()
            compose.onNodeWithText("Москва").assertIsDisplayed()
        }
    }

    private fun parkingWithoutCity(theme: ResolvedTheme, fontScale: Float) {
        val noCity = stations.copy(activeRegionId = null, activeSelectionName = null, selections = emptyList(), catalog = emptyList())
        render(parking(noCity), theme, fontScale)
        checkReference("parking-no-city", theme) {
            compose.onNodeWithText("Город не выбран").assertIsDisplayed()
            compose.onNodeWithText("Выбрать город").assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithText("Мои подборки").assertIsDisplayed()
            compose.onNodeWithText("Справочник").assertIsDisplayed()
        }
    }

    private fun openEditor() {
        compose.onNodeWithText("Подборки").performClick()
        compose.onNodeWithText("Справочник →").assertExists()
    }

    private fun frequencyError(theme: ResolvedTheme, fontScale: Float) {
        render(parkedState(), theme, fontScale)
        checkReference("frequency-error", theme) {
            openEditor()
            compose.onNodeWithText("Добавить Станцию").performClick()
            assertStationEditorRow()
            compose.onNodeWithTag("station-name").performTextReplacement("Новая")
            compose.onNodeWithTag("station-frequency").performClick().performTextReplacement("200,0")
            compose.onNodeWithText("Сохранить Станцию").performClick()
            compose.runOnIdle { focus.clearFocus() }
            compose.onNodeWithTag("station-frequency").assertIsNotFocused()
            assertStationEditorRow()
            val layouts = mutableListOf<TextLayoutResult>()
            val hint = compose.onNodeWithText("Введите FM-частоту 87,5–108,0 МГц с шагом 0,1")
            hint
                .assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val field = compose.onNodeWithTag("station-frequency").fetchSemanticsNode().boundsInRoot
            assertTrue("Frequency hint must be below the field", hint.fetchSemanticsNode().boundsInRoot.top >= field.bottom)
            assertFalse("Frequency hint must be fully visible", layouts.single().hasVisualOverflow)
        }
    }

    private fun assertStationEditorRow() {
        val name = compose.onNodeWithTag("station-name").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val frequency = compose.onNodeWithTag("station-frequency").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals("Fields must share their top edge", name.top, frequency.top, 0f)
        val labelsBottom = listOf("Имя Станции", "Частота, МГц").maxOf {
            compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.bottom
        }
        assertTrue("Labels must be above both inputs", labelsBottom <= name.top)
        for (action in listOf("Сохранить Станцию", "Отмена")) {
            val button = compose.onNodeWithText(action).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("$action must be below the labels", labelsBottom <= button.top)
            assertTrue("$action must be in the input row",
                button.top <= name.top && button.bottom >= maxOf(name.bottom, frequency.bottom))
        }
    }

    private fun diagnostics(theme: ResolvedTheme, fontScale: Float) {
        val state = parkedState().copy(diagnostics = sampleDiagnostics.copy(
            buildVersion = "0.1.0-test",
            export = ExportState.Exported("Download/heterodyne-log.txt", 2048),
        ))
        render(state, theme, fontScale)
        checkReference("diagnostics", theme) {
            compose.onNodeWithText("Сервис").performClick()
            compose.onNodeWithText("Диагностика").performClick()
            compose.onNodeWithTag("diagnostics-version").assertExists()
            compose.onNodeWithText("Журнал сохранён: Download/heterodyne-log.txt, 2,0 КБ").checkStyle(20, 26)
        }
    }

    private fun render(state: RadioUiState, theme: ResolvedTheme, fontScale: Float) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.setContent {
            focus = LocalFocusManager.current
            assertEquals(fontScale, LocalDensity.current.fontScale)
            assertEquals(1f, LocalDensity.current.density)
            RadioSnapshot(state.copy(settings = state.settings.copy(resolvedTheme = theme)), {})
        }
    }

    private fun checkReference(
        scenario: String,
        theme: ResolvedTheme,
        legacyReference: String? = null,
        exercise: () -> Unit,
    ) {
        val scenarioFailure = try {
            exercise()
            null
        } catch (failure: AssertionError) {
            // Preserve the last rendered frame when a Compose assertion fails.
            failure
        }
        val configuration = compose.activity.resources.configuration
        val width = configuration.screenWidthDp
        val height = configuration.screenHeightDp
        val actual = renderedBitmap()
        val pixels = actual.readPixels()
        val name = "$scenario-${width}x$height-${theme.name.lowercase()}-${configuration.fontScale}"
        val hasRenderedUi = pixels.any { it != pixels[0] }
        val reference = legacyReference ?: name
        if (System.getenv("HETERODYNE_RECORD_SCREENSHOTS") == "1") {
            check(System.getenv("CI") != "true") { "Recording references is disabled on CI" }
            if (scenarioFailure != null) throw scenarioFailure
            assertTrue("$name must contain rendered UI", hasRenderedUi)
            assertEquals(width, actual.width)
            assertEquals(height, actual.height)
            write(actual, File("src/test/resources/screenshots/$reference.png"))
            return
        }
        val expected = javaClass.getResourceAsStream("/screenshots/$reference.png")?.use(BitmapFactory::decodeStream)
        val report = "build/reports/screenshots/$name-api${Build.VERSION.SDK_INT}"
        if (expected == null) {
            write(actual, File("$report-actual.png"))
            throw AssertionError("Missing reference $reference.png; captured $report-actual.png", scenarioFailure)
        }
        val matches = hasRenderedUi && actual.width == width && actual.height == height && expected.sameAs(actual)
        if (matches && scenarioFailure == null) return

        write(actual, File("$report-actual.png"))
        write(pixelDiff(expected, actual), File("$report-diff.png"))
        val outcome = if (matches) "failed a Compose assertion" else "differs"
        throw AssertionError(
            "Screenshot $name $outcome on API ${Build.VERSION.SDK_INT} (ru-RU, mdpi). " +
                "Reference: $reference.png (${expected.width}x${expected.height}), " +
                "actual: ${actual.width}x${actual.height}. Inspect $report-actual.png and $report-diff.png.",
            scenarioFailure,
        )
    }

    private fun renderedBitmap(): Bitmap = compose.runOnIdle {
        val view = compose.activity.findViewById<View>(android.R.id.content)
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
            view.draw(Canvas(it))
        }
    }

    private fun pixelDiff(expected: Bitmap, actual: Bitmap): Bitmap {
        val before = expected.readPixels()
        val after = actual.readPixels()
        val width = maxOf(expected.width, actual.width)
        val height = maxOf(expected.height, actual.height)
        val diff = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val old = if (x < expected.width && y < expected.height) before[y * expected.width + x] else null
                val new = if (x < actual.width && y < actual.height) after[y * actual.width + x] else null
                if (old != new) diff[y * width + x] = Color.MAGENTA
            }
        }
        return Bitmap.createBitmap(diff, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun Bitmap.readPixels() = IntArray(width * height).also {
        getPixels(it, 0, width, 0, 0, width, height)
    }

    private fun write(bitmap: Bitmap, file: File) {
        file.parentFile?.mkdirs()
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
