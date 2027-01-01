package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*

import android.app.Application
import android.graphics.Bitmap
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.view.drawToBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.time.TestTimeSource
import kotlin.time.Duration.Companion.milliseconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1600dp-h800dp-land")
class EfirScreenTest {

    private val receptionDeadline = TestTimeSource().markNow() + 1_500.milliseconds

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun receptionFitsAboveSeparateCityStatusAtLargeFontInCompactLandscape() {
        val city = "Петропавловск-Камчатский"
        val stations = stationsView().copy(regionIndex = RegionIndex(listOf(RegionView("kam", city, false))),
            activeRegionId = "kam")
        val tune = tuning(confirmed = station(90300, "Радио")).copy(reception = ReceptionView(7, null, 0, receptionDeadline))
        val radio = sampleRadio(stations, tune, features = setOf(Feature.FmQuality), playing = true)
        val theme = mutableStateOf(ResolvedTheme.Dark)
        val features = mutableStateOf(radio.receiver.features)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) {
                RadioSnapshot(radio.copy(receiver = radio.receiver.copy(features = features.value),
                    settings = radio.settings.copy(resolvedTheme = theme.value)),
                    {}, Modifier.requiredSize(935.dp, 493.dp))
            }
        }
        for (mode in ResolvedTheme.entries) for (profile in listOf(setOf(Feature.FmQuality), setOf(Feature.SignalLevel, Feature.Seek))) {
            compose.runOnIdle { theme.value = mode; features.value = profile }
            val scale = compose.onNodeWithTag("efir-reception").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val status = compose.onNodeWithTag("efir-status").assertTextContains(city, substring = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val frequency = compose.onNodeWithTag("efir-frequency").assertTextEquals("90,3")
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("$mode scale=$scale status=$status frequency=$frequency",
                scale.height > 0 && scale.top >= frequency.bottom && scale.bottom <= status.top)
            compose.onNodeWithTag("efir-name").assertTextEquals("Радио").assertIsDisplayed()
            compose.onNodeWithText("МГц").assertIsDisplayed()
            compose.onNodeWithText("Стоп").assertIsDisplayed().assertHasClickAction()
            compose.onNodeWithContentDescription("Стоянка").assertIsDisplayed().assertHasClickAction()
        }
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun receptionIsTenFixedSegmentsIncludingZeroAndNeverAnAction() {
        val tune = tuning(confirmed = station(90300, "Радио")).copy(reception = ReceptionView(6, null, 0, receptionDeadline))
        val radio = sampleRadio(tuning = tune, driving = true, features = setOf(Feature.FmQuality))
        val current = mutableStateOf(radio)
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            Box(Modifier.requiredSize(1200.dp, 628.dp)) {
                EfirScreen(current.value, { error("The indicator must be passive") })
            }
        }
        val scale = compose.onNodeWithTag("efir-reception")
        scale.assertIsDisplayed().assertHasNoClickAction().assertContentDescriptionEquals("Качество приёма · 6 из 10")
        val box = scale.fetchSemanticsNode().boundsInRoot
        val frequency = compose.onNodeWithTag("efir-frequency")
        val name = compose.onNodeWithTag("efir-name").fetchSemanticsNode().boundsInRoot
        assertTrue(box.top >= frequency.fetchSemanticsNode().boundsInRoot.bottom)
        fun segments(): List<Int> = compose.runOnIdle {
            val bitmap = view.drawToBitmap()
            List(10) { i -> bitmap.getPixel((box.left + box.width * (i + .5f) / 10).toInt(), box.center.y.toInt()) }
        }
        val pixels = segments()
        assertTrue(pixels.first() != pixels.last())
        assertEquals(List(6) { pixels.first() } + List(4) { pixels.last() }, pixels)
        compose.runOnIdle {
            current.value = radio.copy(tuning = tune.copy(confirmed = station(108000, "Радио"),
                reception = ReceptionView(0, null, 0, receptionDeadline)))
        }
        scale.assertContentDescriptionEquals("Качество приёма · 0 из 10")
        assertEquals(box, scale.fetchSemanticsNode().boundsInRoot)
        assertEquals(List(10) { pixels.last() }, segments())
        val module = radio.copy(receiver = radio.receiver.copy(features = setOf(Feature.SignalLevel, Feature.Seek)))
        compose.runOnIdle { current.value = module.copy(tuning = tune.copy(reception = ReceptionView(0, null, 0, receptionDeadline, 0))) }
        scale.assertIsDisplayed().assertHasNoClickAction().assertContentDescriptionEquals("Уровень сигнала · 0 из 10")
        assertEquals(box, scale.fetchSemanticsNode().boundsInRoot)
        assertEquals(List(10) { pixels.last() }, segments())
        compose.runOnIdle { current.value = module.copy(tuning = tune.copy(reception = ReceptionView(8, null, 0, receptionDeadline, 6))) }
        scale.assertContentDescriptionEquals("Уровень сигнала · 8 из 10")
        assertEquals(List(8) { pixels.first() } + List(2) { pixels.last() }, segments())
        for (hidden in listOf(
            module.copy(settings = module.settings.copy(showReception = false)),
            module.copy(tuning = tune.copy(reception = null)),
            module.copy(tuning = tune.copy(phase = TuningPhase.Seeking)),
            module.copy(receiver = module.receiver.copy(connection = Connection.Disconnected)),
            radio.copy(settings = radio.settings.copy(showReception = false)),
            radio.copy(tuning = tune.copy(reception = null)),
            radio.copy(tuning = tune.copy(phase = TuningPhase.Seeking)),
            radio.copy(receiver = radio.receiver.copy(connection = Connection.Disconnected)),
            radio.copy(receiver = radio.receiver.copy(features = emptySet())),
        )) {
            compose.runOnIdle { current.value = hidden }
            scale.assertDoesNotExist()
            if (hidden.receiver.connection == Connection.Observing && hidden.tuning.phase == TuningPhase.Idle)
                assertEquals(name, compose.onNodeWithTag("efir-name").fetchSemanticsNode().boundsInRoot)
        }
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun longStationNameRunsRepeatingMarqueeWithPausesAtBothEnds() {
        val title = "Очень длинное название Станции для проверки прокрутки в верхней строке Эфира"
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.requiredSize(935.dp, 493.dp)) {
                EfirScreen(sampleRadio(initial, tuning(confirmed = station(108000, title))), {})
            }
        }
        val name = compose.onNodeWithTag("efir-name")
        fun x() = name.fetchSemanticsNode().positionInRoot.x
        fun advance(ms: Long) = compose.mainClock.advanceTimeBy(ms)
        advance(64)
        name.assertTextEquals(title)
        val layouts = mutableListOf<TextLayoutResult>()
        name.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { getLayout ->
            assertTrue(getLayout(layouts))
        }
        assertEquals(1, layouts.single().lineCount)
        assertTrue("The full name should be laid out without ellipsis", !layouts.single().isLineEllipsized(0))
        val start = x()
        val viewportRight = name.fetchSemanticsNode().boundsInRoot.right
        advance(2800)
        assertEquals(start, x(), 0.5f)
        advance(9200)
        val middle = x()
        assertTrue("The name should move left during the pass: start=$start middle=$middle layoutWidth=${layouts.single().size.width}", middle < start)
        advance(9030)
        val end = x()
        assertEquals(viewportRight, end + layouts.single().size.width, 1f)
        assertEquals(start - 2 * (start - middle), end, 8f)
        advance(2800)
        assertEquals(end, x(), 0.5f)
        advance(250)
        assertEquals(start, x(), 0.5f)
        advance(24000)
        assertEquals(start, x(), 0.5f)
        advance(12000)
        assertEquals(middle, x(), 8f)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun stationNameKeepsItsPhaseForRadioChangesAndRestartsWhenEfirReturns() {
        val title = "Длинное название Станции в верхней строке Эфира"
        fun tuned(khz: Int, name: String? = title, playing: Boolean = true) =
            sampleRadio(initial, tuning(confirmed = station(khz, name)), playing = playing)
        val radio = mutableStateOf(tuned(107800))
        val lifecycleOwner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        compose.runOnIdle { lifecycleOwner.lifecycle.currentState = Lifecycle.State.RESUMED }
        val events = mutableListOf<RadioAction>()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner,
                LocalDensity provides Density(1f, 1.8f)) {
                RadioSnapshot(radio.value, events::add, Modifier.requiredSize(935.dp, 493.dp))
            }
        }
        fun name() = compose.onNodeWithTag("efir-name")
        fun x() = name().fetchSemanticsNode().positionInRoot.x
        fun update(transform: (RadioUiState) -> RadioUiState) {
            changeSnapshot { radio.value = transform(radio.value) }
            compose.mainClock.advanceTimeBy(64)
        }
        compose.mainClock.advanceTimeBy(64)
        val start = x()
        compose.mainClock.advanceTimeBy(7000)
        var prior = x()
        assertTrue(prior < start)
        update { tuned(107900) }
        assertTrue(x() <= prior)
        compose.onNodeWithText("Стоп").performClick()
        assertEquals(listOf(RadioAction.Stop), events)
        prior = x()
        update { tuned(107900, playing = false) }
        assertTrue(x() <= prior)
        prior = x()
        update { it.copy(settings = it.settings.copy(resolvedTheme = ResolvedTheme.Light)) }
        assertTrue(x() <= prior)
        for (moving in listOf(true, false)) {
            prior = x()
            update { it.copy(moving = moving) }
            assertTrue(x() <= prior)
        }
        prior = x()
        update { it.copy(tuning = tuning(TuningPhase.Disconnected, saved = station(107900, title)),
            receiver = it.receiver.copy(connection = Connection.Disconnected)) }
        assertTrue(x() <= prior)
        assertTextColor("efir-name", AppearanceColors(ResolvedTheme.Light)["disabledText"])
        name().assertTextEquals(title)

        update { tuned(107800, name = null) }
        name().assertTextEquals("Частота вне Подборки")
        assertEquals(start, x(), .5f)
        compose.mainClock.advanceTimeBy(7000)
        assertTrue(x() < start)
        for ((khz, display) in listOf(107900 to "107,9", 108000 to "108,0")) {
            prior = x()
            update { tuned(khz, name = null) }
            name().assertTextEquals("Частота вне Подборки")
            compose.onNodeWithTag("efir-frequency").assertTextEquals(display).assertIsDisplayed()
            assertTrue(x() <= prior)
        }

        update { it.copy(mode = ScreenMode.Parking) }
        name().assertDoesNotExist()
        update { it.copy(mode = ScreenMode.Efir) }
        assertEquals(start, x(), .5f)
        compose.mainClock.advanceTimeBy(2500)
        assertEquals(start, x(), .5f)
        compose.mainClock.advanceTimeBy(4500)
        assertTrue(x() < start)

        compose.runOnIdle { lifecycleOwner.lifecycle.currentState = Lifecycle.State.CREATED }
        compose.mainClock.advanceTimeBy(7000)
        assertEquals(start, x(), .5f)
        compose.runOnIdle { lifecycleOwner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.mainClock.advanceTimeBy(2900)
        assertEquals(start, x(), .5f)
        compose.mainClock.advanceTimeBy(4100)
        assertTrue(x() < start)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun stationNameRespondsToAvailableWidthAndFontScale() {
        val window = mutableStateOf(1600.dp)
        val fontScale = mutableStateOf(1f)
        val selected = mutableStateOf<StationView?>(station(107800, "Радио\nМаяк"))
        val theme = mutableStateOf(ResolvedTheme.Light)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val radio = sampleRadio(initial, tuning(confirmed = selected.value))
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale.value)) {
                RadioSnapshot(radio.copy(settings = radio.settings.copy(resolvedTheme = theme.value)),
                    {}, Modifier.requiredSize(window.value, 493.dp))
            }
        }
        fun name() = compose.onNodeWithTag("efir-name")
        fun x() = name().fetchSemanticsNode().positionInRoot.x
        fun advance(ms: Long) = compose.mainClock.advanceTimeBy(ms)
        fun checkFits(label: String) {
            name().assertTextEquals(label).assertIsDisplayed()
            val start = x()
            val node = name().fetchSemanticsNode()
            assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 1f)
            advance(7000)
            assertEquals(start, x(), .5f)
        }
        advance(64)
        checkFits("Радио Маяк")
        changeSnapshot { selected.value = null }
        advance(64)
        checkFits("Частота не выбрана")
        changeSnapshot {
            selected.value = station(107800)
            theme.value = ResolvedTheme.Dark
        }
        advance(64)
        checkFits("Частота вне Подборки")

        changeSnapshot {
            window.value = 935.dp
            fontScale.value = 1.8f
        }
        advance(64)
        val start = x()
        advance(2800)
        assertEquals(start, x(), .5f)
        advance(4200)
        assertTrue(x() < start)
        compose.onNodeWithTag("efir-status").assertIsDisplayed()
        compose.onNodeWithTag("efir-frequency").assertIsDisplayed()
        compose.onNodeWithText("Старт").assertIsDisplayed().assertHasClickAction()

        changeSnapshot {
            window.value = 1600.dp
            fontScale.value = 1f
        }
        advance(64)
        checkFits("Частота вне Подборки")
        changeSnapshot {
            window.value = 935.dp
            fontScale.value = 1.8f
        }
        advance(64)
        assertEquals(start, x(), .5f)
        advance(2800)
        assertEquals(start, x(), .5f)
        advance(4200)
        assertTrue(x() < start)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun stationNameAndRdsMoveIndependently() {
        val title = "Очень длинное название Станции в верхней строке Эфира"
        val firstMessage = "Радиотекст первой программы " + "передаётся в эфире ".repeat(8)
        val secondMessage = "Обновлённый радиотекст " + "передаётся в эфире ".repeat(8)
        val message = mutableStateOf(firstMessage)
        lateinit var view: View
        compose.mainClock.autoAdvance = false
        compose.setContent {
            view = LocalView.current
            Box(Modifier.requiredSize(935.dp, 493.dp)) {
                val snapshot = tuning(confirmed = station(108000, title)).copy(rds = RdsTextView(null, message.value))
                EfirScreen(sampleRadio(initial, snapshot, features = setOf(Feature.Seek, Feature.Rds)), {})
            }
        }
        fun name() = compose.onNodeWithTag("efir-name")
        fun rds() = compose.onNodeWithTag("efir-rds")
        fun x() = name().fetchSemanticsNode().positionInRoot.x
        fun paintRds(): Bitmap {
            val bounds = rds().fetchSemanticsNode().boundsInRoot
            return compose.runOnIdle {
                Bitmap.createBitmap(view.drawToBitmap(), bounds.left.toInt(), bounds.top.toInt(),
                    bounds.width.toInt(), bounds.height.toInt())
            }
        }
        compose.mainClock.advanceTimeBy(64)
        val start = x()
        val rdsStart = paintRds()
        compose.mainClock.advanceTimeBy(2200)
        assertEquals(start, x(), .5f)
        assertTrue("RDS should move during the station name's opening pause", !paintRds().sameAs(rdsStart))
        compose.mainClock.advanceTimeBy(2200)
        val firstPass = x()
        val rdsMoving = paintRds()
        compose.mainClock.advanceTimeBy(900)
        assertTrue(x() < firstPass)
        assertTrue("RDS should keep moving during the station name's pass", !paintRds().sameAs(rdsMoving))

        val beforeUpdate = x()
        compose.runOnIdle { message.value = secondMessage }
        compose.mainClock.advanceTimeBy(64)
        rds().assertTextEquals(secondMessage.trim())
        assertTrue("Updating RDS should leave the title in its current pass", x() <= beforeUpdate)
    }

    private fun changeSnapshot(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
    }

    @Test fun travellerSearchHasTwoTouchTargetsWithNoDeadStrip() {
        val actions = mutableListOf<RadioAction>()
        val window = mutableStateOf(1200.dp to 628.dp)
        compose.setContent {
            Box(Modifier.requiredSize(window.value.first, window.value.second)) {
                EfirScreen(sampleRadio(initial, tuning(confirmed = station(97700))), actions::add)
            }
        }
        for ((width, height) in listOf(1200 to 628, 1024 to 528, 935 to 493)) {
            compose.runOnIdle { window.value = width.dp to height.dp }
            val group = compose.onNodeWithTag("seek-group")
            group.assertWidthIsEqualTo(if (width == 1200) 172.dp else 160.dp)
            group.assertHeightIsEqualTo(if (width == 1200) 80.dp else 76.dp)
            val groupBounds = group.fetchSemanticsNode().boundsInRoot
            val playback = compose.onNodeWithText("Старт")
            val parking = compose.onNodeWithContentDescription("Стоянка")
            for (key in listOf(playback, parking)) {
                val side = if (width == 1200) 80.dp else 76.dp
                key.assertWidthIsEqualTo(side).assertHeightIsEqualTo(side)
            }
            val playbackBounds = playback.fetchSemanticsNode().boundsInRoot
            val parkingBounds = parking.fetchSemanticsNode().boundsInRoot
            assertEquals(6.dp, with(compose.density) { (groupBounds.left - playbackBounds.right).toDp() })
            assertEquals(6.dp, with(compose.density) { (parkingBounds.left - groupBounds.right).toDp() })
            val reserve = compose.onNodeWithTag("traveller-reserve")
            when (width) {
                1200, 1024 -> {
                    reserve.assertWidthIsEqualTo(if (width == 1200) 259.dp else 193.dp)
                    assertEquals(14.dp, with(compose.density) {
                        (playbackBounds.left - reserve.fetchSemanticsNode().boundsInRoot.right).toDp()
                    })
                }
                else -> reserve.assertWidthIsEqualTo(0.dp)
            }
            val down = compose.onNodeWithContentDescription("Поиск ◀").fetchSemanticsNode().boundsInRoot
            val up = compose.onNodeWithContentDescription("Поиск ▶").fetchSemanticsNode().boundsInRoot
            assertEquals(groupBounds.top, down.top)
            assertEquals(groupBounds.bottom, up.bottom)
            assertEquals(groupBounds.left, down.left)
            assertEquals(groupBounds.right, up.right)
            assertEquals(down.right, up.left)
            group.performTouchInput {
                click(Offset(1f, 1f))
                click(Offset(center.x - 1f, 15f))
                click(Offset(center.x, center.y))
                click(Offset(groupBounds.width - 1f, groupBounds.height - 1f))
            }
            compose.runOnIdle {
                assertEquals(listOf(RadioAction.Seek(Direction.Down), RadioAction.Seek(Direction.Down),
                    RadioAction.Seek(Direction.Up), RadioAction.Seek(Direction.Up)), actions)
                actions.clear()
            }
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun travellerNarrowLandscapeKeepsNameRdsAndAllFourTargets() {
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current.density
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density, 1.3f)) {
                Box(Modifier.requiredSize(600.dp, 420.dp)) {
                    val data = sampleRadio(initial, tuning(confirmed = station(108000, "Радио Маяк")).copy(
                        rds = RdsTextView("MAYAK", "Длинное синтетическое сообщение для проверки узкого окна.")),
                        features = setOf(Feature.Seek, Feature.Rds))
                    EfirScreen(data.copy(settings = data.settings.copy(psDisplay = PsDisplay.Always)), {})
                }
            }
        }
        compose.onNodeWithTag("efir-name").assertWidthIsAtLeast(70.dp).assertIsDisplayed()
        compose.onNodeWithTag("efir-rds").assertWidthIsAtLeast(70.dp).assertIsDisplayed()
        compose.onNodeWithText("МГц").assertIsDisplayed()
        val keys = listOf(compose.onNodeWithText("Старт")) + listOf("Поиск ◀", "Поиск ▶", "Стоянка")
            .map { compose.onNodeWithContentDescription(it) }
        keys.forEach { it.assertIsEnabled().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp) }
        keys.zipWithNext().forEach { (left, right) ->
            assertTrue(left.fetchSemanticsNode().boundsInRoot.right <= right.fetchSemanticsNode().boundsInRoot.left)
        }
    }

    @Test fun travellerSearchOffersOneKeyboardActionInEachHalf() {
        val actions = mutableListOf<RadioAction>()
        val enabled = mutableStateOf(true)
        lateinit var input: InputModeManager
        compose.setContent {
            input = LocalInputModeManager.current
            val state = sampleRadio(initial, tuning(confirmed = station(97700)))
            EfirScreen(state.copy(enabled = if (enabled.value) state.enabled else state.enabled - Control.Seek), actions::add)
        }
        compose.runOnIdle { assertTrue(input.requestInputMode(InputMode.Keyboard)) }
        val directions = listOf("Поиск ◀", "Поиск ▶")
        compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("seek-group"))).assertCountEquals(2)
        for (name in directions) {
            val target = compose.onNodeWithContentDescription(name)
            target.performSemanticsAction(SemanticsActions.RequestFocus)
            target.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        }
        compose.runOnIdle {
            assertEquals(listOf(RadioAction.Seek(Direction.Down), RadioAction.Seek(Direction.Up)), actions)
            enabled.value = false
        }
        for (name in directions) compose.onNodeWithContentDescription(name).assertIsNotEnabled()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.RequestFocus)).performClick()
        compose.runOnIdle { assertEquals(listOf(RadioAction.Seek(Direction.Down), RadioAction.Seek(Direction.Up)), actions) }
    }

    @Test fun travellerPlaybackKeepsOneStopActionAcrossStartingAndPlaying() {
        val actions = mutableListOf<RadioAction>()
        val status = mutableStateOf(PlaybackStatus.Stopped)
        compose.setContent {
            val state = sampleRadio(initial, tuning(confirmed = station(97700)))
            EfirScreen(state.copy(playback = state.playback.copy(status = status.value)), actions::add)
        }
        for (playback in listOf(PlaybackStatus.Stopped, PlaybackStatus.Starting, PlaybackStatus.Playing)) {
            compose.runOnIdle { status.value = playback }
            val label = if (playback == PlaybackStatus.Stopped) "Старт" else "Стоп"
            compose.onAllNodesWithText(label, useUnmergedTree = true).assertCountEquals(1)
            compose.onNodeWithText(label, useUnmergedTree = true)
                .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.GetTextLayoutResult))
            compose.onNodeWithTag(if (playback == PlaybackStatus.Playing) "playback-playing" else "playback").assertExists()
            compose.onNodeWithText(label).performClick()
        }
        compose.runOnIdle { assertEquals(listOf(RadioAction.Start, RadioAction.Stop, RadioAction.Stop), actions) }
    }

    @Test fun playbackSitsBetweenStationNameAndSeekInTheTopRow() {
        compose.setContent {
            EfirScreen(sampleRadio(tuning = tuning(confirmed = station(90300))), {})
        }
        fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val playback = compose.onNodeWithText("Старт").fetchSemanticsNode().boundsInRoot
        assertTrue(playback.bottom <= bounds("efir-topbar").bottom)
        assertTrue(bounds("efir-name").right <= playback.left)
        assertTrue(playback.right <= bounds("seek-group").left)
        compose.onNodeWithText("МГц").assertIsDisplayed()
    }

    @Test fun psPreferenceControlsOnlyTheExtraNameAndKeepsTheCatalogTitle() {
        val radio = sampleRadio(stationsView(catalog = listOf(CatalogStationView("mayak", 99000, "Маяк"))),
            tuning(confirmed = station(99000, "Моя запись")), features = setOf(Feature.Rds))
        val ps = mutableStateOf("MAYAK FM")
        val mode = mutableStateOf(PsDisplay.Hidden)
        val enabled = mutableStateOf(true)
        compose.setContent {
            EfirScreen(radio.copy(receiver = radio.receiver.copy(features = if (enabled.value) setOf(Feature.Rds) else emptySet()),
                settings = radio.settings.copy(psDisplay = mode.value),
                tuning = radio.tuning.copy(rds = RdsTextView(ps.value, "Сейчас играет"))), {})
        }
        compose.onNodeWithTag("efir-name").assertTextEquals("Маяк")
        compose.onNodeWithTag("efir-rds").assertTextEquals("Сейчас играет")
        compose.runOnIdle { mode.value = PsDisplay.WhenDifferent }
        compose.onNodeWithTag("efir-rds").assertTextEquals("MAYAK FM · Сейчас играет")
        compose.runOnIdle { ps.value = "Маяк    " }
        compose.onNodeWithTag("efir-rds").assertTextEquals("Сейчас играет")
        compose.runOnIdle { mode.value = PsDisplay.Always }
        compose.onNodeWithTag("efir-rds").assertTextEquals("Маяк · Сейчас играет")
        compose.runOnIdle { enabled.value = false }
        compose.onNodeWithTag("efir-rds").assertDoesNotExist()
        compose.onNodeWithTag("efir-name").assertTextEquals("Маяк")
    }

    @Test fun disconnectedSdrOffersManualRetryWithoutDispatchingOnRender() {
        val radio = sampleRadio(connected = false)
        val sdr = ReceiverOption(ReceiverId("rtl-sdr"), "SDR6 V4", autostartOnReturn = false)
        val actions = mutableListOf<RadioAction>()
        compose.setContent {
            EfirScreen(radio.copy(receiver = radio.receiver.copy(selected = sdr.id,
                availableProfiles = listOf(moduleOption, sdr)), enabled = radio.enabled + Control.RetryPermission), actions::add)
        }
        compose.onNodeWithTag("efir-status").assertTextEquals("Приёмник отключён")
        assertTrue(actions.isEmpty())
        compose.onNodeWithText("Подключить приёмник").performClick()
        assertEquals(listOf(RadioAction.RetryPermission), actions)
    }

    @Test fun savedStationIsMutedUntilConfirmedWithoutSendingCommands() {
        val snapshot = mutableStateOf(tuning(TuningPhase.Disconnected, saved = station(90300, "Справочная")))
        val sent = mutableListOf<RadioAction>()
        var disabled = Color.Unspecified
        var normal = Color.Unspecified
        compose.setContent {
            disabled = LocalAppearanceColors.current["disabledText"]
            normal = LocalAppearanceColors.current["text"]
            EfirScreen(sampleRadio(initial, snapshot.value, connected = false), sent::add)
        }
        compose.onNodeWithTag("efir-frequency").assertTextEquals("90,3")
        compose.onNodeWithTag("efir-name").assertTextEquals("Справочная")
        listOf("efir-frequency", "efir-name").forEach { assertTextColor(it, disabled) }
        compose.runOnIdle {
            snapshot.value = tuning(confirmed = station(87500, "Первая"))
        }
        compose.onNodeWithTag("efir-frequency").assertTextEquals("87,5")
        compose.onNodeWithTag("efir-name").assertTextEquals("Первая")
        assertTextColor("efir-frequency", AppearanceColors(ResolvedTheme.Dark)["readout"])
        assertTextColor("efir-name", normal)
        assertTrue(sent.isEmpty())
    }

    @Test fun savedFmStationKeepsConnectingReasonUntilConfirmed() {
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(saved = station(90300)), true), {})
        }
        compose.onNodeWithTag("efir-status").assertTextEquals("Подключение идёт")
    }

    @Test fun noSavedOrConfirmedStationShowsDash() {
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(TuningPhase.Disconnected, null, null), false), {})
        }
        compose.onNodeWithTag("efir-frequency").assertTextEquals("—")
    }

    private fun assertTextColor(tag: String, expected: Color) {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertEquals(expected, results.single().layoutInput.style.color)
    }

    @Test fun disconnectedReceiverDoesNotDrawPauseRing() {
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(TuningPhase.Seeking, null, station(87500),
                    pause(PauseKind.Seek, Direction.Up, 5000)), false), {})
        }
        compose.onAllNodes(hasTestTag("pause-ring-Up") or hasTestTag("pause-ring-Down")).assertCountEquals(0)
    }

    @Test fun stepIsDisabledDuringSeeking() {
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(TuningPhase.Seeking, null, station(87500)), true), {})
        }
        compose.onNodeWithText("Шаг вниз").assertIsNotEnabled()
        compose.onNodeWithText("Шаг вверх").assertIsNotEnabled()
    }

    @Test fun fmOnlyReceiverReservesBandAndSeekSpaceWithoutControls() {
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(TuningPhase.Idle, null, station(87500)), true, features = emptySet()), {})
        }
        compose.onNodeWithTag("seek-group").assertWidthIsAtLeast(160.dp)
        compose.onNodeWithText("Старт").assertIsDisplayed()
        compose.onNodeWithContentDescription("Поиск ◀").assertDoesNotExist()
        compose.onNodeWithContentDescription("Поиск ▶").assertDoesNotExist()
        compose.onNodeWithContentDescription("FM / AM").assertDoesNotExist()
    }

    @get:Rule val compose = createComposeRule()

    @Test fun operationStatusRemainsVisibleWithEmptySelection() {
        val transition = mutableStateOf(tuning(TuningPhase.Waiting, 90300, station(87500)))
        val seekHint = mutableStateOf<Int?>(null)
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = catalog), transition.value, true,
                driving = true, seekHint = seekHint.value), {})
        }
        compose.onNodeWithTag("efir-status").assertTextEquals("ожидание")
        compose.onNodeWithText("Подборка пуста — добавьте станции в режиме стоянки").assertIsDisplayed()
        compose.runOnIdle { seekHint.value = 4 }
        compose.onNodeWithTag("efir-status").assertTextEquals("ожидание · Поиск доступен через 4 с")
        compose.runOnIdle {
            transition.value = tuning(TuningPhase.CommandPause, confirmed = station(90300))
            seekHint.value = 4
        }
        compose.onNodeWithTag("efir-status").assertTextEquals("Поиск доступен через 4 с")
    }

    @Test fun drivingSeekHintAppearsInStatusAndKeepsControlsEnabled() {
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(TuningPhase.CommandPause, null, station(87500)), true, driving = true, seekHint = 4), {})
        }
        compose.onNodeWithTag("efir-status").assertTextEquals("Поиск доступен через 4 с")
        compose.onNodeWithText("Шаг вверх").assertIsEnabled()
    }

    @Test fun seekingStatusWinsOverStaleSeekHint() {
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(TuningPhase.Seeking, null, station(87500)), true, driving = true, seekHint = 1), {})
        }
        compose.onNodeWithTag("efir-status").assertTextEquals("идёт поиск…")
    }

    @Test @Config(qualifiers = "w935dp-h493dp-land-mdpi")
    fun seekTargetsHaveRoomAndDispatchOnlyTheirDirection() {
        val actions = mutableListOf<RadioAction>()
        val state = sampleRadio(stationsView(listOf(station(99000)), catalog),
            tuning(confirmed = station(99000)))
        compose.setContent { EfirScreen(state, actions::add) }
        val down = compose.onNodeWithContentDescription("Поиск ◀")
        val up = compose.onNodeWithContentDescription("Поиск ▶")
        val parking = compose.onNodeWithContentDescription("Стоянка")
        for (button in listOf(down, up)) {
            button.assertWidthIsAtLeast(56.dp).assertHeightIsAtLeast(56.dp)
            button.performTouchInput { click(centerRight - Offset(2f, 0f)) }
        }
        assertEquals(down.fetchSemanticsNode().boundsInRoot.right, up.fetchSemanticsNode().boundsInRoot.left)
        assertEquals(6f, parking.fetchSemanticsNode().boundsInRoot.left - up.fetchSemanticsNode().boundsInRoot.right)
        assertEquals(listOf(RadioAction.Seek(Direction.Down), RadioAction.Seek(Direction.Up)), actions)
    }

    @Test @Config(qualifiers = "w935dp-h493dp-land-mdpi")
    fun independentStationListsKeepPlaybackAndOnlyATapSelects() {
        val entries = List(12) { station(88000 + it * 100, "Длинное имя станции $it") }
        val stations = stationsView(entries, List(20) { CatalogStationView("$it", 90000 + it * 100, "Ряд $it") })
        val state = sampleRadio(stations, tuning(confirmed = entries.first()), playing = true)
        val actions = mutableListOf<RadioAction>()
        compose.setContent { EfirScreen(state, actions::add) }
        val ribbon = compose.onNodeWithTag("station-ribbon")
        val grid = compose.onNodeWithTag("catalog-grid")
        val fixedControls = listOf("efir-topbar", "band-scale").map { compose.onNodeWithTag(it) } +
            listOf("Подборка: Основной", "Шаг вниз", "Шаг вверх").map { compose.onNodeWithText(it) }
        val firstRibbon = compose.onNodeWithText("1 · Длинное имя станции 0")
        val lastRibbon = compose.onNodeWithText("12 · Длинное имя станции 11")
        val firstCatalog = compose.onNodeWithText("Ряд 0")
        val lastCatalog = compose.onNodeWithText("Ряд 19")
        fun bounds(nodes: List<SemanticsNodeInteraction>) = nodes.map { it.fetchSemanticsNode().boundsInRoot }
        fun assertStillPlaying() {
            compose.onNodeWithTag("efir-frequency").assertTextEquals("88,0")
            compose.onAllNodesWithText("Стоп").onFirst().assertIsDisplayed()
        }
        val beforeRibbon = bounds(fixedControls + firstCatalog)
        val firstRibbonBounds = bounds(listOf(firstRibbon))
        ribbon.performTouchInput { swipeLeft() }
        assertTrue(!firstRibbon.isDisplayed() || bounds(listOf(firstRibbon)) != firstRibbonBounds)
        ribbon.performTouchInput {
            down(center)
            moveBy(Offset(-100f, 0f))
            cancel()
        }
        repeat(entries.size) { ribbon.performTouchInput { swipeLeft() } }
        assertEquals(beforeRibbon, bounds(fixedControls + firstCatalog))
        assertTrue(actions.isEmpty())
        assertStillPlaying()
        lastRibbon.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(listOf(RadioAction.SelectStation("moskva", StationRef.Selection("Основной",
                entries.last().frequencyKhz))), actions)
            actions.clear()
        }

        val beforeCatalog = bounds(fixedControls + lastRibbon)
        val firstCatalogBounds = bounds(listOf(firstCatalog))
        grid.performTouchInput { swipeUp() }
        assertTrue(!firstCatalog.isDisplayed() || bounds(listOf(firstCatalog)) != firstCatalogBounds)
        grid.performTouchInput {
            down(center)
            moveBy(Offset(0f, -height / 2f))
            cancel()
        }
        repeat(stations.catalog.size) { grid.performTouchInput { swipeUp() } }
        assertEquals(beforeCatalog, bounds(fixedControls + lastRibbon))
        assertTrue(actions.isEmpty())
        assertStillPlaying()
        lastCatalog.performTouchInput { click() }
        assertEquals(listOf(RadioAction.SelectStation("moskva", StationRef.Catalog("19"))), actions)
        repeat(stations.catalog.size) { grid.performTouchInput { swipeDown() } }
        assertEquals(firstCatalogBounds, bounds(listOf(firstCatalog)))
        assertEquals(beforeCatalog, bounds(fixedControls + lastRibbon))
        repeat(entries.size) { ribbon.performTouchInput { swipeRight() } }
        assertEquals(firstRibbonBounds, bounds(listOf(firstRibbon)))
        assertEquals(beforeRibbon, bounds(fixedControls + firstCatalog))
        assertEquals(1, actions.size)
        assertStillPlaying()
    }

    @Test @Config(qualifiers = "w935dp-h493dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun menuShowsTheDistinguishingEndOfLongSelectionNames() {
        val names = listOf("Одинаковое начало длинного названия для Москвы", "Одинаковое начало длинного названия для Казани")
        val stations = initial.copy(selections = initial.selections + names.map { SelectionView(it, emptyList()) })
        val state = sampleRadio(stations, tuning(confirmed = station(87500)))
        val actions = mutableListOf<RadioAction>()
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.3f)
            ) { EfirScreen(state, actions::add) }
        }
        compose.onNodeWithText("Подборка: Основной").performClick()
        for (name in names) {
            val label = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("selection-menu")),
                useUnmergedTree = true)
            val layout = mutableListOf<TextLayoutResult>()
            label.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
            val text = layout.single()
            assertTrue("$name: ${text.size}, ${text.lineCount} lines", !text.hasVisualOverflow)
            assertEquals(name.length, text.getLineEnd(text.lineCount - 1, visibleEnd = true))
        }
        compose.onNodeWithText(names.last()).performScrollTo().performClick()
        assertEquals(listOf(RadioAction.ActivateSelection("moskva", names.last())), actions)
    }

    @Test fun seekGroupKeepsFixedWidthInParkingPauseAndDriving() {
        val driving = mutableStateOf(false)
        val state = mutableStateOf(TuningPhase.Idle)
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(state.value, null, station(87500)), true, driving = driving.value), {})
        }
        val initialSize = compose.onNodeWithTag("seek-group").fetchSemanticsNode().size
        listOf(false to TuningPhase.Idle, false to TuningPhase.CommandPause,
            true to TuningPhase.CommandPause, true to TuningPhase.Idle).forEach { (moving, transition) ->
            compose.runOnIdle { driving.value = moving; state.value = transition }
            assertEquals(initialSize, compose.onNodeWithTag("seek-group").fetchSemanticsNode().size)
        }
    }

    @Test fun seekLabelSpansBothDirectionalButtonsAndHasNoAction() {
        val state = mutableStateOf(TuningPhase.Idle)
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(state.value, null, station(87500)), true), {})
        }
        listOf(TuningPhase.Idle to "Поиск", TuningPhase.CommandPause to "Поиск").forEach { (transition, text) ->
            compose.runOnIdle { state.value = transition }
            val label = compose.onNodeWithText(text).assertIsDisplayed()
            val bounds = label.fetchSemanticsNode().boundsInRoot
            val left = compose.onNodeWithContentDescription("Поиск ◀").fetchSemanticsNode().boundsInRoot
            val right = compose.onNodeWithContentDescription("Поиск ▶").fetchSemanticsNode().boundsInRoot
            assertTrue(left.left <= bounds.left && bounds.right <= right.right)
            label.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            assertEquals((left.center.x + right.center.x) / 2, bounds.center.x, .5f)
            val results = mutableListOf<TextLayoutResult>()
            label.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            val layout = results.single()
            assertTrue(layout.layoutInput.style.fontSize.value >= 20f)
            assertEquals(TextAlign.Center, layout.layoutInput.style.textAlign)
            assertEquals(1, layout.layoutInput.maxLines)
            assertEquals(1, layout.lineCount)
            assertTrue(!layout.hasVisualOverflow)
        }
    }

    @Test fun stepPauseIsGreyWithoutRingOrPauseText() {
        val pause = pause(PauseKind.Step, Direction.Up, 500)
        var clicks = 0
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(TuningPhase.CommandPause, null, station(87500), pause), true), { clicks++ })
        }
        listOf("Шаг вниз", "Шаг вверх").forEach { compose.onNodeWithText(it).assertIsNotEnabled().performTouchInput { click() } }
        listOf("Поиск ◀", "Поиск ▶").forEach { compose.onNodeWithContentDescription(it).assertIsEnabled() }
        compose.onAllNodesWithText("пауза", substring = true).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("pause-ring-Up") or hasTestTag("pause-ring-Down")).assertCountEquals(0)
        assertEquals(0, clicks)
    }

    @Test fun seekPauseDescriptionTracksPressedDirection() {
        compose.mainClock.autoAdvance = false
        val direction = mutableStateOf(Direction.Down)
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(TuningPhase.Idle, null, station(87500),
                    pause(PauseKind.Seek, direction.value, 5000)), true), {})
        }
        compose.onNodeWithContentDescription("Поиск ◀, пауза, осталось 5 с").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Поиск ▶").assertIsNotEnabled()
        compose.runOnIdle { direction.value = Direction.Up }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithContentDescription("Поиск ▶, пауза, осталось 5 с").assertIsNotEnabled()
        compose.onAllNodesWithText("пауза", substring = true).assertCountEquals(0)
    }

    @Test fun disabledParkingBackgroundDiffersFromEnabledAndUsesSurface() {
        val disabledBackground = controlBackgroundToken(enabled = false)
        val enabledBackground = controlBackgroundToken(enabled = true)
        assertEquals("surface", disabledBackground)
        assertEquals("surface2", enabledBackground)
        assertTrue("Disabled background must differ from enabled", disabledBackground != enabledBackground)
    }

    @Test fun parkIconOnlyKeepsSizeCenterAccessibilityAndDrivingGuard() {
        val label = mutableStateOf(true)
        val large = mutableStateOf(false)
        val driving = mutableStateOf(false)
        var clicks = 0
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(TuningPhase.Idle, null, station(87500)), true, driving = driving.value, parkShowLabel = label.value, parkLargeIcon = large.value), { if (it == RadioAction.EnterParking) clicks++ })
        }
        val original = compose.onNodeWithContentDescription("Стоянка").fetchSemanticsNode().boundsInRoot
        for (show in listOf(false, true)) {
            for (big in listOf(false, true)) {
                compose.runOnIdle { label.value = show; large.value = big }
                compose.onNodeWithText("Стоянка", useUnmergedTree = true).assertDoesNotExist()
                val button = compose.onNodeWithContentDescription("Стоянка")
                assertEquals(original, button.fetchSemanticsNode().boundsInRoot)
                val icon = compose.onNodeWithTag("park-icon", useUnmergedTree = true)
                    .assertWidthIsAtLeast(44.dp)
                assertTrue((original.center - icon.fetchSemanticsNode().boundsInRoot.center).getDistance() <= 1f)
            }
        }
        compose.onNodeWithContentDescription("Стоянка").performClick()
        assertEquals(1, clicks)
        compose.runOnIdle { driving.value = true }
        compose.onNodeWithContentDescription("Стоянка").assertIsEnabled().performTouchInput { click() }
        assertEquals(2, clicks)
        compose.runOnIdle { driving.value = false; label.value = true }
        compose.onNodeWithText("Стоянка", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun deniedAutostartShowsExactStatusAndKeepsManualStartAvailable() {
        var starts = 0
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = catalog), tuning(TuningPhase.Idle, null, null), true, noFocus = true), { if (it == RadioAction.Start) starts++ })
        }
        compose.onNodeWithTag("efir-status").assertTextEquals("Нет фокуса, нажмите Старт")
        compose.onNodeWithText("Старт").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, starts) }
    }

    @Test fun compactCatalogKeepsOnePlateVisibleWithAllActionMessages() {
        val screen = mutableStateOf(stationsView(catalog = catalog).copy(dataIssue = DataIssue.Recovered))
        compose.setContent {
            Box(Modifier.requiredSize(935.dp, 493.dp)) {
                EfirScreen(sampleRadio(screen.value, tuning(TuningPhase.Unconfirmed, null, null), false), {})
            }
        }
        compose.onNodeWithTag("catalog-grid").assertHeightIsAtLeast(64.dp)
        compose.onNodeWithText("Справочная", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Проверить связь").assertHeightIsEqualTo(tokenDp("size.touch.min"))
        compose.onNodeWithText("Подключить приёмник").assertHeightIsEqualTo(tokenDp("size.touch.min"))
        val bodyHeight = compose.onNodeWithTag("efir-body").fetchSemanticsNode().boundsInRoot.height
        compose.runOnIdle { screen.value = screen.value.copy(loaded = false, catalog = emptyList()) }
        // Loading has no catalog yet; its extra message must not take more body space.
        assertEquals(bodyHeight, compose.onNodeWithTag("efir-body").fetchSemanticsNode().boundsInRoot.height, .5f)
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun longestReasonFitsCompactStatusWithoutVisualOverflow() {
        compose.setContent {
            Box(Modifier.requiredSize(935.dp, 493.dp)) {
                EfirScreen(sampleRadio(stationsView(catalog = catalog), tuning(TuningPhase.Unresponsive, null, null), true), {})
            }
        }
        compose.onNodeWithTag("efir-name").assertTextEquals("Частота не выбрана")
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("efir-status").assertTextEquals("Модуль не отвечает, переподключите USB")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        assertTrue(layout.getLineRight(0) <= layout.size.width)
        assertTrue(layout.getLineBottom(0) <= layout.size.height)
        assertEquals(1, layout.lineCount)
        assertTrue("Reason must not be ellipsized", !layout.isLineEllipsized(0))
        val status = compose.onNodeWithTag("efir-status").fetchSemanticsNode().boundsInRoot
        val topBar = compose.onNodeWithTag("efir-topbar").fetchSemanticsNode().boundsInRoot
        assertTrue("Status $status must fit inside top bar $topBar",
            status.left >= topBar.left && status.top >= topBar.top &&
                status.right <= topBar.right && status.bottom <= topBar.bottom)
        assertEquals(24f, results.single().layoutInput.style.fontSize.value)
    }

    @Test fun disconnectedConnectButtonHasLargeTargetAndDoesNotCoverCatalog() {
        val many = (0 until 20).map {
            CatalogStationView("s$it", 88000 + it * 100, "Станция $it")
        }
        compose.setContent {
            Box(Modifier.requiredSize(935.dp, 493.dp)) {
                EfirScreen(sampleRadio(stationsView(catalog = many), tuning(TuningPhase.Disconnected, null, null), false), {})
            }
        }
        val button = compose.onNodeWithText("Подключить приёмник")
        button.assertHeightIsAtLeast(tokenDp("size.touch.min")).assertWidthIsAtLeast(tokenDp("size.touch.min"))
        val bounds = button.fetchSemanticsNode().boundsInRoot
        compose.onAllNodesWithText("Станция ", substring = true).fetchSemanticsNodes()
            .forEach { assertTrue("Connect overlaps catalog plate", !bounds.overlaps(it.boundsInRoot)) }
        assertTrue(!bounds.overlaps(compose.onNodeWithTag("catalog-grid").fetchSemanticsNode().boundsInRoot))
    }

    @Test fun connectionAndRegionStatusesShowWithoutRds() {
        val connection = mutableStateOf(Connection.Disconnected)
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = catalog), tuning(TuningPhase.Idle, null, station(87500)), connection.value == Connection.Observing, connectionState = connection.value), {})
        }
        listOf(Connection.Disconnected, Connection.PermissionPending, Connection.DeviceFound,
            Connection.Observing).forEach { state ->
            compose.runOnIdle { connection.value = state }
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithTag("efir-status").performSemanticsAction(
                SemanticsActions.GetTextLayoutResult) { it(results) }
            assertTrue(results.single().layoutInput.style.fontSize.value >= if (state == Connection.Observing) 21f else 24f)
            compose.onNodeWithTag("efir-topbar").assertHeightIsAtLeast(92.dp)
            compose.onNodeWithTag("efir-rds").assertDoesNotExist()
        }
    }

    @Test fun emptySelectionKeepsCatalogAvailableAndExplainsDisabledNavigation() {
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = catalog), tuning(TuningPhase.Idle, null, station(87500)), true), {})
        }
        compose.onAllNodesWithText("Подборка пуста — добавьте станции в режиме стоянки").assertCountEquals(1)
        compose.onNodeWithText("Подборка пуста — добавьте станции в режиме стоянки")
            .assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("Подборка пуста — добавьте станции в режиме стоянки")
            .onParent().onChildren().assertCountEquals(1)
        compose.onNodeWithText("Предыдущая станция").assertIsNotEnabled()
        compose.onNodeWithText("Следующая станция").assertIsNotEnabled()
        compose.onNodeWithText("Справочная", substring = true).assertIsEnabled()
        compose.onNodeWithTag("efir-rds").assertDoesNotExist()
        compose.onNodeWithTag("spectrum-reserved").assertIsDisplayed()
    }

    @Test fun seekingWithEmptySelectionShowsSearchInsteadOfEmptySelectionReason() {
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = catalog), tuning(TuningPhase.Seeking, null, station(87500)), true), {})
        }
        compose.onNodeWithTag("efir-status").assertTextEquals("идёт поиск…").assertIsDisplayed()
        compose.onNodeWithText("Предыдущая станция").assertIsNotEnabled()
        compose.onNodeWithText("Поиск", substring = false).assertIsDisplayed()
    }

    @Test fun expiredSeekShowsIncompleteAndKeepsCommandsAvailable() {
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = catalog), tuning(TuningPhase.SeekIncomplete, null, station(87500)), true), {})
        }
        compose.onNodeWithTag("efir-status").assertTextEquals("Поиск не завершён").assertIsDisplayed()
        compose.onNodeWithText("идёт поиск…").assertDoesNotExist()
        compose.onNodeWithText("Шаг вниз").assertIsEnabled()
        compose.onNodeWithText("Справочная", substring = true).assertIsEnabled()
    }

    @Test fun nonEmptyActiveSelectionDoesNotShowEmptySelectionLabel() {
        val state = initial
        compose.setContent {
            EfirScreen(sampleRadio(state, tuning(TuningPhase.Idle, null, station(87500)), true), {})
        }
        compose.onNodeWithText("Подборка пуста — добавьте станции в режиме стоянки").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w1200dp-h628dp-land-mdpi")
    fun referenceCatalogHasTwoCompleteRowsAtRestAndAfterFollowingConfirmation() {
        val actions = mutableListOf<RadioAction>()
        val stations = List(16) {
            CatalogStationView("$it", 106500 + it * 100, if (it == 15) "Очень длинное название радиостанции" else "Запись $it")
        }
        val transition = mutableStateOf(tuning(confirmed = station(106500)))
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = stations), transition.value), actions::add)
        }
        fun card(name: String) = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("catalog-grid")))
        fun bounds(name: String) = compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("catalog-grid").assertHeightIsEqualTo(144.dp)
        val first = card("Запись 0").fetchSemanticsNode().boundsInRoot
        assertEquals(first.top, bounds("Запись 3").top)
        assertEquals(76f, bounds("Запись 4").top - first.top)
        compose.onNodeWithText("Запись 7").assertHeightIsEqualTo(68.dp)
        compose.onNodeWithText("Запись 8").assertIsNotDisplayed()
        assertTrue(bounds("Москва · FM").left > bounds("Справочник").right)
        compose.runOnIdle { transition.value = tuning(confirmed = station(108000)) }
        val last = card("Очень длинное название радиостанции")
        last.assertIsSelected().assertHeightIsEqualTo(68.dp)
        compose.onNodeWithText("Запись 8").assertHeightIsEqualTo(68.dp)
        assertTrue(actions.isEmpty())
        last.performClick()
        assertEquals(listOf(RadioAction.SelectStation("moskva", StationRef.Catalog("15"))), actions)
    }

    @Test fun referenceLayoutAndCompactBreakpointKeepGridScrollable() {
        val window = mutableStateOf(1100.dp to 580.dp)
        val many = (0 until 20).map {
            CatalogStationView("s$it", 88000 + it * 100, "Станция $it")
        }
        compose.setContent {
            Box(Modifier.requiredSize(window.value.first, window.value.second)) {
                EfirScreen(sampleRadio(stationsView(catalog = many), tuning(TuningPhase.Idle, null, station(87500)), true), {})
            }
        }
        fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val density = compose.density.density
        assertTrue(bounds("efir-topbar").height / density >= 92f)
        assertEquals(828f, bounds("efir-center").width / density, 1f)
        assertTrue(bounds("efir-center").top >= bounds("efir-topbar").bottom)
        compose.onNodeWithTag("band-scale").assertHeightIsEqualTo(133.dp)
        val first = compose.onNodeWithText("Станция 0").fetchSemanticsNode().boundsInRoot
        val secondRow = compose.onNodeWithText("Станция 3").fetchSemanticsNode().boundsInRoot
        assertEquals(271f, first.width / density, 1f)
        assertEquals(64f, first.height / density, 1f)
        assertEquals(71f, (secondRow.top - first.top) / density, 1f)
        compose.onNodeWithTag("catalog-grid").performScrollToIndex(19)
        compose.onNodeWithText("Станция 19").assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle { window.value = 935.dp to 493.dp }
        compose.onNodeWithTag("spectrum-reserved").assertIsDisplayed()
        compose.onNodeWithText("Предыдущая станция").assertHeightIsAtLeast(84.dp)
        compose.onNodeWithText("Шаг вниз").assertHeightIsAtLeast(84.dp)
        assertEquals(695f, bounds("efir-center").width / density, 1f)
        compose.runOnIdle { window.value = 1265.dp to 667.dp }
        compose.onNodeWithTag("spectrum-reserved").assertIsDisplayed()
        assertTrue(bounds("catalog-grid").height / density >= 136f)
    }

    @Test @Config(qualifiers = "w1920dp-h1008dp-land-mdpi")
    fun wideTopRowScalesSeekKeysAndCentersTheParkingIcon() {
        compose.setContent {
            EfirScreen(sampleRadio(tuning = tuning(confirmed = station(90300)), playing = true), {})
        }
        compose.onNodeWithContentDescription("Поиск ◀").assertWidthIsAtLeast(118.dp).assertHeightIsAtLeast(125.dp)
        compose.onNodeWithContentDescription("Поиск ▶").assertWidthIsAtLeast(118.dp).assertHeightIsAtLeast(125.dp)
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("МГц").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertTrue(results.single().layoutInput.style.fontSize.value >= 34f)
        val park = compose.onNodeWithContentDescription("Стоянка").fetchSemanticsNode().boundsInRoot
        val icon = compose.onNodeWithTag("park-icon", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(park.center.x, icon.center.x, 1f)
    }

    @Test @Config(qualifiers = "w1920dp-h1008dp-land-mdpi")
    fun wideEfirScalesThePresetKeysAndKeepsFourCatalogColumns() {
        val entries = List(12) { station(87500 + it * 100, "Кнопка $it") }
        val catalog = List(53) { CatalogStationView("$it", 87500 + it * 300, "Ряд $it") }
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(entries, catalog), tuning(confirmed = entries.first())), {})
        }
        compose.onNodeWithTag("efir-topbar").assertHeightIsAtLeast(180.dp)
        compose.onNodeWithText("МГц").assertIsDisplayed()
        compose.onNodeWithText("3 · Кнопка 2").assertWidthIsEqualTo(296.dp).assertHeightIsEqualTo(155.dp)
        fun bounds(name: String) = compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot
        assertTrue(bounds("4 · Кнопка 3").width < 296f)
        val first = compose.onNode(hasText("Ряд 0") and hasAnyAncestor(hasTestTag("catalog-grid")))
            .fetchSemanticsNode().boundsInRoot
        assertEquals(first.top, bounds("Ряд 3").top)
        assertEquals(122f, bounds("Ряд 4").top - first.top)
        compose.onNodeWithText("Ряд 7").assertHeightIsEqualTo(109.dp)
        compose.onNodeWithText("Ряд 8").assertIsNotDisplayed()
        compose.onNodeWithTag("catalog-grid").performScrollToIndex(52)
        compose.onNodeWithText("Ряд 52").assertIsDisplayed().assertHeightIsEqualTo(109.dp)
    }

    @Test fun ribbonRecentersConfirmedStationAndTargetOnResize() {
        val entries = List(20) { station(87500 + it * 100, "Запись $it") }
        val window = mutableStateOf(1500.dp)
        val snapshot = mutableStateOf(tuning(confirmed = entries[9]))
        compose.setContent {
            Box(Modifier.requiredSize(window.value, 600.dp)) {
                EfirScreen(sampleRadio(stationsView(entries, catalog), snapshot.value), {})
            }
        }
        fun checkCenter(label: String) {
            val ribbon = compose.onNodeWithTag("station-ribbon").fetchSemanticsNode().boundsInRoot
            val plate = compose.onNodeWithText(label).assertIsDisplayed()
            assertEquals(ribbon.center.x, plate.fetchSemanticsNode().boundsInRoot.center.x, 1.5f)
        }
        checkCenter("10 · Запись 9")
        compose.runOnIdle { window.value = 1024.dp }
        checkCenter("10 · Запись 9")
        compose.runOnIdle { snapshot.value = tuning(TuningPhase.Waiting, entries[14].frequencyKhz, entries[9]) }
        checkCenter("15 · Запись 14")
        compose.onNodeWithTag("efir-status").assertTextEquals("ожидание")
        compose.runOnIdle { window.value = 1400.dp }
        checkCenter("15 · Запись 14")
        compose.runOnIdle { snapshot.value = tuning(confirmed = entries.last()) }
        compose.onNodeWithText("20 · Запись 19").assertWidthIsEqualTo(177.dp).assertIsSelected()
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun compactEmptySelectionKeepsRdsAndOneFullRowWithAndWithoutActions() {
        val issue = mutableStateOf<DataIssue?>(null)
        val state = sampleRadio(stationsView(catalog = catalog),
            tuning(confirmed = station(90300)).copy(rds = RdsTextView(null, "Концерт")), features = setOf(Feature.Rds))
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.3f)) {
                Box(Modifier.requiredSize(935.dp, 493.dp)) {
                    RadioSnapshot(state.copy(diagnostics = sampleDiagnostics.copy(developerEnabled = true),
                        stations = state.stations.copy(dataIssue = issue.value)), {})
                }
            }
        }
        for (error in listOf(null, DataIssue.Recovered)) {
            compose.runOnIdle { issue.value = error }
            compose.onNodeWithTag("efir-rds").assertTextEquals("Концерт").assertHeightIsAtLeast(28.dp)
            compose.onNodeWithText("Поиск").assertDoesNotExist()
            compose.onNodeWithText("РАЗРАБОТЧИК").assertIsDisplayed()
            compose.onNodeWithTag("efir-status").assertTextEquals("Москва")
            compose.onNodeWithTag("catalog-grid").assertHeightIsAtLeast(84.dp)
            val layout = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText("Подборка пуста — добавьте станции в режиме стоянки")
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
            val label = layout.single()
            assertTrue(label.lineCount <= 2 && label.getLineBottom(label.lineCount - 1) <= label.size.height)
            assertEquals(label.layoutInput.text.length, label.getLineEnd(label.lineCount - 1, visibleEnd = true))
        }
    }

    @Test @Config(qualifiers = "w935dp-h493dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun compactDisconnectKeepsTheActionErrorAndACompleteRow() {
        val rejection = mutableStateOf<RejectReason?>(null)
        val state = sampleRadio(initial, tuning(TuningPhase.Disconnected), connected = false).copy(
            actionIssue = ActionIssue(Control.Step, RejectReason.TransportError),
            diagnostics = sampleDiagnostics.copy(developerEnabled = true))
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.3f)) {
                RadioSnapshot(state, {}, rejected = rejection.value)
            }
        }
        for (error in listOf(null, RejectReason.Busy)) {
            compose.runOnIdle { rejection.value = error }
            compose.onNodeWithTag("efir-status").assertTextEquals("Приёмник отключён")
            compose.onNodeWithText((error ?: RejectReason.TransportError).text()).assertIsDisplayed()
            compose.onNodeWithTag("catalog-grid").assertHeightIsAtLeast(84.dp)
            compose.onNodeWithText("Справочная").assertHeightIsEqualTo(84.dp)
        }
    }

    @Test fun confirmedDuplicateUsesQuieterCatalogColorsAndOneSelectedPlate() {
        val entry = station(90300, "Одинаковое имя")
        val data = stationsView(listOf(entry), listOf(CatalogStationView("confirmed", 90300, "Одинаковое имя"),
            CatalogStationView("other", 90500, "Одинаковое имя")))
        val colors = AppearanceColors(ResolvedTheme.Dark)
        compose.setContent { EfirScreen(sampleRadio(data, tuning(confirmed = entry)), {}) }

        compose.onNodeWithText("1 · Одинаковое имя").assertIsSelected()
        compose.onNode(hasText("90,3") and hasAnyAncestor(hasTestTag("catalog-grid"))).assertIsNotSelected()
        compose.onNode(hasText("90,5") and hasAnyAncestor(hasTestTag("catalog-grid"))).assertIsNotSelected()
        for ((tag, text, expected) in listOf(
            Triple("station-ribbon", "01 · 90,3", colors["onAccent"]),
            Triple("catalog-grid", "90,3", colors["text"])
        )) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag(tag)) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(expected, layouts.single().layoutInput.style.color)
        }
    }

    @Test fun pressedTargetAndOrdinaryPlateKeepTheirDigitsInThePrimaryTextColor() {
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(listOf(station(87500), station(90300))),
                tuning(TuningPhase.Waiting, 90300, station(88000))), {})
        }
        for (frequency in listOf("01 · 87,5", "02 · 90,3")) {
            val label = compose.onNodeWithText(frequency, useUnmergedTree = true)
            label.performTouchInput { down(center) }
            val layouts = mutableListOf<TextLayoutResult>()
            label.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            label.performTouchInput { cancel() }
            assertEquals(AppearanceColors(ResolvedTheme.Dark)["text"], layouts.single().layoutInput.style.color)
        }
    }

    @Test fun pressFeedbackAppearsWhileHeldAndReleasesWithoutDispatchOnCancel() {
        var clicks = 0
        compose.setContent {
            Control("Нажать", true, { clicks++ }, Modifier.requiredSize(160.dp, 64.dp))
        }
        val button = compose.onNodeWithText("Нажать")
        val before = button.fetchSemanticsNode().boundsInRoot
        button.performTouchInput { down(center) }
        compose.waitForIdle()
        val held = button.fetchSemanticsNode().boundsInRoot
        assertEquals(before.width * .98f, held.width, 1f)
        assertEquals(0, clicks)
        button.performTouchInput { cancel() }
        compose.waitForIdle()
        assertEquals(before.width, button.fetchSemanticsNode().boundsInRoot.width, 1f)
        assertEquals(0, clicks)
    }

    @Test fun blockedParkingStillAcceptsPressesWithoutAReceiver() {
        compose.setContent {
            EfirScreen(sampleRadio(stationsView().copy(loaded = false), tuning(TuningPhase.Disconnected, null, null), false, driving = true), {})
        }
        compose.onNodeWithContentDescription("Стоянка").assertIsEnabled()
    }

    @Test fun touchingDisabledPlaybackInterruptsTheParkingTapSeriesWhileDriving() {
        val actions = mutableListOf<RadioAction>()
        compose.setContent {
            EfirScreen(sampleRadio(connected = false, driving = true), actions::add)
        }
        compose.onNodeWithText("Старт").assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(RadioAction.CancelParkingTaps), actions) }
    }

    @Test fun drivingHidesSeekWithoutMovingNeighborsAndParkingRestoresActions() {
        val driving = mutableStateOf(false)
        val transition = mutableStateOf(TuningPhase.Idle)
        val seeks = mutableListOf<Direction>()
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(transition.value, null, station(87500, "Первая")), true, driving = driving.value), { if (it is RadioAction.Seek) seeks.add(it.direction) })
        }
        fun neighborBounds() = listOf(
            compose.onAllNodesWithText("87,5").onFirst(),
            compose.onNodeWithText("Первая"),
            compose.onNodeWithText("Старт"),
            compose.onNodeWithContentDescription("Стоянка"),
        ).map { it.fetchSemanticsNode().boundsInRoot }
        val parkedBounds = neighborBounds()
        compose.onNodeWithText("Поиск").assertIsDisplayed()
        compose.runOnIdle { driving.value = true }
        // Merged tree is what accessibility sees; the hidden group stays composed only to keep its width.
        compose.onNodeWithContentDescription("Поиск ◀").assertDoesNotExist()
        compose.onNodeWithContentDescription("Поиск ▶").assertDoesNotExist()
        compose.onNodeWithText("Поиск").assertDoesNotExist()
        assertEquals(parkedBounds, neighborBounds())
        compose.onNodeWithTag("seek-group").performTouchInput {
            val inset = tokenDp("size.seekButton.width").toPx() / 2
            click(Offset(inset, center.y))
            click(Offset(width - inset, center.y))
        }
        compose.runOnIdle { assertTrue(seeks.isEmpty()) }
        compose.runOnIdle { driving.value = false }
        compose.onNodeWithContentDescription("Поиск ◀").assertIsEnabled().performClick()
        compose.onNodeWithContentDescription("Поиск ▶").assertIsEnabled().performClick()
        assertEquals(listOf(Direction.Down, Direction.Up), seeks)
        compose.runOnIdle { transition.value = TuningPhase.CommandPause }
        compose.onNodeWithText("Поиск").assertIsDisplayed()
        assertEquals(parkedBounds, neighborBounds())
        compose.runOnIdle { driving.value = true }
        compose.onNodeWithText("Поиск").assertDoesNotExist()
        assertEquals(parkedBounds, neighborBounds())
    }

    @Test fun drivingKeepsOngoingSeekStatus() {
        val driving = mutableStateOf(false)
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = catalog), tuning(TuningPhase.Seeking, null, station(87500)), true, driving = driving.value), {})
        }
        compose.onNodeWithTag("efir-status").assertTextEquals("идёт поиск…")
        compose.runOnIdle { driving.value = true }
        compose.onNodeWithTag("efir-status").assertTextEquals("идёт поиск…").assertIsDisplayed()
        compose.onNodeWithContentDescription("Поиск ◀").assertDoesNotExist()
        compose.onNodeWithContentDescription("Поиск ▶").assertDoesNotExist()
    }

    @Test fun drivingKeepsDisabledReasonWhenSeekIsHidden() {
        val connection = mutableStateOf(Connection.Disconnected)
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = catalog), tuning(TuningPhase.Idle, null, station(87500)), connection.value == Connection.Observing, driving = true, connectionState = connection.value), {})
        }
        listOf(
            Connection.Disconnected to "Приёмник отключён",
            Connection.PermissionPending to "Нужно разрешение USB",
            Connection.DeviceFound to "Подключение идёт",
            Connection.Observing to "Москва",
        ).forEach { (state, reason) ->
            compose.runOnIdle { connection.value = state }
            compose.onNodeWithTag("efir-status").assertTextEquals(reason).assertIsDisplayed()
            compose.onNodeWithContentDescription("Поиск ◀").assertDoesNotExist()
            compose.onNodeWithContentDescription("Поиск ▶").assertDoesNotExist()
        }
    }

    @Test fun catalogStationsSharingFrequencyDispatchTheirOwnIds() {
        val stations = stationsView(catalog = listOf(CatalogStationView("a", 90300, "Первая запись"),
            CatalogStationView("b", 90300, "Вторая запись")))
        val actions = mutableListOf<RadioAction>()
        compose.setContent { EfirScreen(sampleRadio(stations), actions::add) }
        listOf("Первая запись", "Вторая запись").forEach { compose.onNodeWithText(it, substring = true).performClick() }
        assertEquals(listOf(RadioAction.SelectStation("moskva", StationRef.Catalog("a")),
            RadioAction.SelectStation("moskva", StationRef.Catalog("b"))), actions)
    }

    @Test fun catalogSelectionRequestsStationWithoutChangingConfirmedFrequency() {
        val selected = mutableListOf<RadioAction>()
        val catalog = listOf(CatalogStationView("a", 90300, "Авторадио"))
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = catalog), tuning(TuningPhase.Idle, null, station(87500)), connected = true), selected::add)
        }
        compose.onNodeWithText("Авторадио", substring = true).performClick()
        assertEquals(listOf(RadioAction.SelectStation("moskva", StationRef.Catalog("a"))), selected)
        compose.onAllNodesWithText("87,5").onFirst().assertIsDisplayed()
    }

    @Test fun statusLineShowsHighestReasonThenRegionWithoutDuplicatingBottomText() {
        val connection = mutableStateOf(Connection.Disconnected)
        val screen = mutableStateOf(stationsView(catalog = catalog))
        compose.setContent {
            EfirScreen(sampleRadio(screen.value, tuning(TuningPhase.Idle, null, station(87500)), connection.value == Connection.Observing, connectionState = connection.value), {})
        }
        compose.onNodeWithTag("efir-status").assertTextEquals("Приёмник отключён").assertIsDisplayed()
        compose.onAllNodesWithText("Приёмник отключён").assertCountEquals(1)
        // Table: command buttons and both types of plate share the visible receiver reason.
        listOf("Старт", "Предыдущая станция", "Следующая станция", "Шаг вниз", "Шаг вверх").forEach {
            compose.onNodeWithText(it).assertIsNotEnabled()
        }
        listOf("Поиск ◀", "Поиск ▶").forEach {
            compose.onNodeWithContentDescription(it).assertIsNotEnabled()
        }
        compose.onNodeWithText("Справочная", substring = true).assertIsNotEnabled()
        compose.onNodeWithText("Подключить приёмник").assertIsEnabled()
        listOf(
            Connection.PermissionPending to "Нужно разрешение USB",
            Connection.DeviceFound to "Подключение идёт",
            Connection.Open to "Подключение идёт",
        ).forEach { (state, text) ->
            compose.runOnIdle { connection.value = state }
            compose.onNodeWithTag("efir-status").assertTextEquals(text).assertIsDisplayed()
            compose.onAllNodesWithText(text).assertCountEquals(1)
            compose.onNodeWithText("Старт").assertIsNotEnabled()
        }
        compose.runOnIdle { connection.value = Connection.Observing }
        compose.onNodeWithTag("efir-status").assertTextEquals("Москва")
        compose.onNodeWithText("Предыдущая станция").assertIsNotEnabled()
        compose.onNodeWithText("Следующая станция").assertIsNotEnabled()
        listOf("Старт", "Шаг вниз", "Шаг вверх").forEach { compose.onNodeWithText(it).assertIsEnabled() }
        compose.onNodeWithText("Справочная", substring = true).assertIsEnabled()
        compose.runOnIdle { screen.value = initial }
        compose.onNodeWithTag("efir-status").assertTextEquals("Москва")
        compose.runOnIdle { connection.value = Connection.Disconnected }
        compose.onNodeWithText("1 · Первая", substring = true).assertIsNotEnabled()
    }

    private val catalog = listOf(CatalogStationView("b", 90300, "Справочная"))
    private val initial = stationsView(entries = listOf(station(87500, "Первая")), catalog = catalog)
        .let { it.copy(selections = it.selections + SelectionView("Дорога", emptyList())) }

    @Test fun driverControlsDispatchBothDirectionsAndOpenParking() {
        val events = mutableListOf<RadioAction>()
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(TuningPhase.Idle, null, station(87500)), true), events::add)
        }
        listOf("Предыдущая станция", "Следующая станция", "Шаг вниз", "Шаг вверх", "Поиск ◀", "Поиск ▶",
            "Дорога", "Старт", "Стоянка").forEach {
            if (it == "Дорога") compose.onNodeWithText("Подборка: Основной").performClick()
            val node = if (it.startsWith("Поиск") || it == "Стоянка") compose.onNodeWithContentDescription(it) else compose.onNodeWithText(it)
            node.assertWidthIsAtLeast(tokenDp("size.touch.min")).assertHeightIsAtLeast(tokenDp("size.touch.min")).performClick()
        }
        assertEquals(listOf(RadioAction.MoveInSelection(Direction.Down), RadioAction.MoveInSelection(Direction.Up),
            RadioAction.Step(Direction.Down), RadioAction.Step(Direction.Up), RadioAction.Seek(Direction.Down),
            RadioAction.Seek(Direction.Up), RadioAction.ActivateSelection("moskva", "Дорога"), RadioAction.Start, RadioAction.EnterParking), events)
        compose.onNodeWithText("Сохранить текущую частоту").assertDoesNotExist()
        compose.onNodeWithText("Отменить поиск").assertDoesNotExist()
    }

    @Test fun disconnectedModuleDisablesStationCardsAndCommands() {
        compose.setContent {
            EfirScreen(sampleRadio(initial, tuning(TuningPhase.Disconnected, null, station(87500)), false), {})
        }
        compose.onNodeWithText("Приёмник отключён").assertIsDisplayed()
        listOf("Следующая станция", "Шаг вниз", "Поиск ▶", "Старт").forEach {
            val node = if (it.startsWith("Поиск") || it == "Стоянка") compose.onNodeWithContentDescription(it) else compose.onNodeWithText(it)
            node.assertIsNotEnabled()
        }
        compose.onNodeWithText("Справочная", substring = true).assertIsNotEnabled()
        compose.onNodeWithText("Подборка: Основной").assertIsEnabled()
        compose.onNodeWithContentDescription("Стоянка").assertIsEnabled()
    }

    @Test fun onlyOneCatalogPlateIsSelectedWhenAConfirmedFrequencyHasTwoEntries() {
        val data = stationsView(catalog = listOf(
            CatalogStationView("a", 90300, "Первая запись"), CatalogStationView("b", 90300, "Вторая запись")))
        compose.setContent { EfirScreen(sampleRadio(data, tuning(confirmed = station(90300))), {}) }
        val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        compose.onAllNodes(selected and hasAnyAncestor(hasTestTag("catalog-grid"))).assertCountEquals(1)
    }

    @Test fun stationSemanticsDistinguishConfirmedAndPendingAcrossBothLists() {
        val old = station(90300, "Первая")
        val next = station(101200, "Вторая")
        val data = stationsView(listOf(old, next), listOf(
            CatalogStationView("old", 90300, "Первая"), CatalogStationView("next", 101200, "Вторая")))
        val transition = mutableStateOf(tuning(TuningPhase.Waiting, 101200, old))
        compose.setContent { EfirScreen(sampleRadio(data, transition.value), {}) }

        val confirmed = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Подтверждена")
        val pending = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Ожидаем ответ")
        val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        compose.onAllNodes(selected and confirmed).assertCountEquals(1)
        compose.onAllNodes(pending).assertCountEquals(2)
        compose.onAllNodes(selected and pending).assertCountEquals(0)
        compose.runOnIdle { transition.value = tuning(confirmed = next) }
        compose.onAllNodes(pending).assertCountEquals(0)
        compose.onAllNodes(selected and confirmed).assertCountEquals(1)
        compose.onNodeWithText("2 · Вторая").assertIsSelected()
    }

    @Test fun transitionBannersFollowControllerSnapshotAndKeepLastConfirmedFrequency() {
        val snapshot = mutableStateOf(tuning(TuningPhase.Waiting,
            90300, station(87500)))
        var checks = 0
        compose.setContent {
            EfirScreen(sampleRadio(initial, snapshot.value, true), { if (it == RadioAction.CheckConnection) checks++ })
        }
        compose.onNodeWithText("ожидание").assertIsDisplayed()
        compose.onNodeWithText("Справочная", substring = true).assertIsNotSelected()
        compose.onAllNodesWithText("87,5").onFirst().assertIsDisplayed()
        listOf(
            TuningPhase.Unconfirmed to "Нет ответа от приёмника",
            TuningPhase.Unresponsive to "Модуль не отвечает, переподключите USB",
            TuningPhase.CommandPause to "Москва",
            TuningPhase.Seeking to "идёт поиск…",
        ).forEach { (state, banner) ->
            compose.runOnIdle { snapshot.value = snapshot.value.copy(phase = state, targetKhz = null) }
            compose.onNodeWithText(banner).assertIsDisplayed()
            if (state == TuningPhase.Unconfirmed) compose.onNodeWithText("Проверить связь").performClick()
        }
        assertEquals(1, checks)
        compose.runOnIdle { snapshot.value = snapshot.value.copy(phase = TuningPhase.Idle) }
        compose.onNodeWithText("идёт поиск…").assertDoesNotExist()
    }
}
