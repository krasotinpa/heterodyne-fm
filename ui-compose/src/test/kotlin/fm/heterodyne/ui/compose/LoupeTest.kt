package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1600dp-h800dp-land")
class LoupeTest {
    @get:Rule val compose = createComposeRule()
    private val stations = listOf(87500, 97700, 108000).mapIndexed { i, frequency ->
        CatalogStationView("s$i", frequency, "Станция $i")
    }
    private fun show(confirmed: StationView? = station(87500), selected: (StationRef) -> Unit = {},
                     playing: Boolean = false, play: () -> Unit = {}) {
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = stations), tuning(confirmed = confirmed),
                playing = playing), { action ->
                when (action) {
                    is RadioAction.SelectStation -> selected(action.ref)
                    RadioAction.Start -> play()
                    else -> Unit
                }
            })
        }
    }
    @Test fun currentStationReleaseStartsStoppedAudioWithoutSelecting() {
        var plays = 0
        var selections = 0
        show(selected = { selections++ }, playing = false, play = { plays++ })
        val scale = compose.onNodeWithTag("band-scale")
        scale.performTouchInput { down(Offset(1f, centerY)) }
        compose.runOnIdle { assertEquals(0, plays); assertEquals(0, selections) }
        scale.performTouchInput { up() }
        compose.runOnIdle { assertEquals(1, plays); assertEquals(0, selections) }
    }
    @Test fun currentStationReleaseKeepsPlayingAudioWithoutToggling() {
        var plays = 0
        var selections = 0
        show(selected = { selections++ }, playing = true, play = { plays++ })
        compose.onNodeWithTag("band-scale").performTouchInput { down(Offset(1f, centerY)); up() }
        compose.runOnIdle { assertEquals(0, plays); assertEquals(0, selections) }
    }
    @Test fun cancelledCurrentStationDoesNotStartStoppedAudio() {
        var plays = 0
        var selections = 0
        show(selected = { selections++ }, playing = false, play = { plays++ })
        compose.onNodeWithTag("band-scale").performTouchInput {
            down(Offset(1f, centerY))
            moveTo(Offset(1f, -height.toFloat()))
            up()
        }
        compose.runOnIdle { assertEquals(0, plays); assertEquals(0, selections) }
    }
    @Test fun touchMoveAndReleaseSelectsOnlyOnce() {
        val selections = mutableListOf<StationRef>()
        show(selected = { selections.add(it) })
        val scale = compose.onNodeWithTag("band-scale")
        scale.performTouchInput { down(center) }
        compose.onNodeWithTag("loupe").assertIsDisplayed()
        compose.onNodeWithTag("loupe-selected").assertTextContains("Станция 1", substring = true)
        assertTrue(selections.isEmpty())
        scale.performTouchInput { moveTo(Offset(width.toFloat() - 1, centerY)) }
        compose.onNodeWithTag("loupe-selected").assertTextContains("Станция 2", substring = true)
        scale.performTouchInput { up() }
        compose.onNodeWithTag("loupe").assertDoesNotExist()
        assertEquals(listOf(StationRef.Catalog(stations.last().id)), selections)
    }
    @Test fun receptionUpdatesDoNotCancelAHeldLoupeEvenWithTheIndicatorHidden() {
        val actions = mutableListOf<RadioAction>()
        val clock = TestTimeSource()
        val first = ReceptionView(7, 14.5, 0, clock.markNow() + 1_500.milliseconds)
        val current = mutableStateOf(tuning(confirmed = station(87500)))
        val visible = mutableStateOf(false)
        compose.setContent {
            val state = sampleRadio(stationsView(catalog = stations), current.value,
                features = setOf(Feature.FmQuality), playing = true)
            EfirScreen(state.copy(settings = state.settings.copy(showReception = visible.value)), actions::add)
        }
        val scale = compose.onNodeWithTag("band-scale")
        for (show in listOf(false, true)) {
            compose.runOnIdle { visible.value = show }
            scale.performTouchInput { down(center) }
            compose.onNodeWithTag("loupe").assertIsDisplayed()
            for (reading in listOf(first, first.copy(ageSeconds = 1), null, first,
                first.copy(deadline = clock.markNow() + 2_000.milliseconds))) {
                compose.runOnIdle { current.value = current.value.copy(reception = reading) }
                compose.onNodeWithTag("loupe-selected").assertTextContains("Станция 1", substring = true)
                val indicator = compose.onNodeWithTag("efir-reception")
                if (show && reading != null) indicator.assertIsDisplayed() else indicator.assertDoesNotExist()
                assertTrue(actions.isEmpty())
            }
            scale.performTouchInput { up() }
            compose.onNodeWithTag("loupe").assertDoesNotExist()
            assertEquals(listOf(RadioAction.SelectStation("moskva", StationRef.Catalog("s1"))), actions)
            actions.clear()
        }
    }

    @Test fun confirmedRetuneStillCancelsAHeldLoupe() {
        val actions = mutableListOf<RadioAction>()
        val current = mutableStateOf(tuning(confirmed = station(87500)))
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = stations), current.value, playing = true), actions::add)
        }
        val scale = compose.onNodeWithTag("band-scale")
        scale.performTouchInput { down(center) }
        compose.onNodeWithTag("loupe").assertIsDisplayed()
        compose.runOnIdle { current.value = tuning(confirmed = station(108000)) }
        compose.onNodeWithTag("loupe").assertDoesNotExist()
        scale.performTouchInput { up() }
        assertTrue(actions.isEmpty())
    }

    @Test fun verticalEscapeCancelsAndCurrentStationDoesNotSelect() {
        val selections = mutableListOf<StationRef>()
        show(selected = { selections.add(it) })
        val scale = compose.onNodeWithTag("band-scale")
        scale.performTouchInput { down(center); moveTo(Offset(centerX, -height.toFloat())) }
        compose.onNodeWithText("Отмена — отпустите палец. Частота не изменится").assertIsDisplayed()
        scale.performTouchInput { up() }
        scale.performTouchInput { down(Offset(1f, centerY)); up() }
        assertTrue(selections.isEmpty())
    }
    @Test fun systemCancellationDoesNotSelect() {
        val selections = mutableListOf<StationRef>()
        show(selected = { selections.add(it) })
        val scale = compose.onNodeWithTag("band-scale")
        scale.performTouchInput { down(center) }
        compose.onNodeWithTag("loupe").assertIsDisplayed()
        scale.performTouchInput { cancel() }
        compose.onNodeWithTag("loupe").assertDoesNotExist()
        assertTrue(selections.isEmpty())
    }
    @Test fun unavailableStatesRejectTouch() {
        val snapshot = mutableStateOf(tuning(TuningPhase.Idle, null, station(87500)))
        val connected = mutableStateOf(false)
        val error = mutableStateOf<DataIssue?>(null)
        var calls = 0
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = stations).copy(dataIssue = error.value),
                snapshot.value, connected.value), { calls++ })
        }
        fun rejected() {
            compose.onNodeWithTag("band-scale").performTouchInput { down(center) }
            compose.onNodeWithTag("loupe").assertDoesNotExist()
            compose.onNodeWithTag("band-scale").performTouchInput { up() }
            assertEquals(0, calls)
        }
        rejected()
        compose.runOnIdle { connected.value = true; snapshot.value = snapshot.value.copy(phase = TuningPhase.Waiting) }
        rejected()
        compose.runOnIdle { snapshot.value = snapshot.value.copy(phase = TuningPhase.Unconfirmed) }
        rejected()
        compose.runOnIdle { snapshot.value = snapshot.value.copy(phase = TuningPhase.Idle); error.value = DataIssue.LoadFailed }
        rejected()
    }
    @Test fun keyboardPreviewCommitsOnceAndNeverChangesTheFrequencyWithArrowsOrEscape() {
        val selections = mutableListOf<StationRef>()
        show(selected = { selections.add(it) }, playing = true)
        val scale = compose.onNodeWithTag("band-scale")
        fun key(key: Key) = scale.performKeyInput { pressKey(key) }
        key(Key.Tab)
        scale.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        key(Key.DirectionRight)
        compose.onNodeWithTag("band-scale-preview-target").assertExists()
        compose.onNodeWithTag("efir-frequency").assertTextEquals("87,5")
        assertTrue(selections.isEmpty())
        key(Key.Escape)
        compose.onNodeWithTag("band-scale-preview-target").assertDoesNotExist()
        key(Key.Enter)
        assertTrue(selections.isEmpty())
        key(Key.DirectionRight)
        key(Key.DirectionRight)
        key(Key.Enter)
        key(Key.Enter)
        assertEquals(listOf(StationRef.Catalog("s2")), selections)
    }

    @Test fun keyboardPreviewClearsOnLossOfFocusOrAdmissionAndCannotCommitLater() {
        val transition = mutableStateOf(tuning(confirmed = station(87500)))
        val selections = mutableListOf<StationRef>()
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = stations), transition.value, playing = true), {
                if (it is RadioAction.SelectStation) selections.add(it.ref)
            })
        }
        val scale = compose.onNodeWithTag("band-scale")
        fun key(key: Key) = scale.performKeyInput { pressKey(key) }
        key(Key.Tab)
        scale.performSemanticsAction(SemanticsActions.RequestFocus)
        key(Key.DirectionRight)
        compose.onNodeWithTag("band-scale-preview-target").assertExists()
        compose.onNodeWithText("Стоп").performSemanticsAction(SemanticsActions.RequestFocus)
        scale.assertIsNotFocused()
        compose.onNodeWithTag("band-scale-preview-target").assertDoesNotExist()
        scale.performSemanticsAction(SemanticsActions.RequestFocus)
        key(Key.Enter)
        key(Key.DirectionRight)
        compose.onNodeWithTag("band-scale-preview-target").assertExists()
        compose.runOnIdle { transition.value = transition.value.copy(phase = TuningPhase.Seeking) }
        compose.onNodeWithTag("band-scale-preview-target").assertDoesNotExist()
        scale.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.RequestFocus))
        compose.runOnIdle { transition.value = transition.value.copy(phase = TuningPhase.Idle) }
        scale.performSemanticsAction(SemanticsActions.RequestFocus)
        key(Key.Enter)
        assertTrue(selections.isEmpty())
    }

    @Test fun keyboardDoesNotOfferOppositeDirectionAtEitherEdgeOfTheCatalog() {
        val catalog = listOf(
            CatalogStationView("a", 90300, "Первая"),
            CatalogStationView("b", 104500, "Последняя"),
        )
        val confirmed = mutableStateOf(station(87500))
        val selected = mutableListOf<StationRef>()
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = catalog), tuning(confirmed = confirmed.value), playing = true), {
                if (it is RadioAction.SelectStation) selected.add(it.ref)
            })
        }
        val scale = compose.onNodeWithTag("band-scale")
        fun key(key: Key) = scale.performKeyInput { pressKey(key) }
        key(Key.Tab)
        scale.performSemanticsAction(SemanticsActions.RequestFocus)
        for ((khz, direction) in listOf(87500 to Key.DirectionLeft, 108000 to Key.DirectionRight)) {
            compose.runOnIdle { confirmed.value = station(khz) }
            key(direction)
            compose.onNodeWithTag("band-scale-preview-target").assertDoesNotExist()
            key(Key.Enter)
            assertTrue(selected.isEmpty())
        }
    }

    @Test fun enterOnTheConfirmedStationStartsOnceOnlyAfterAnUncancelledPreview() {
        val transition = mutableStateOf(tuning(confirmed = station(87500)))
        val commands = mutableListOf<RadioAction>()
        compose.setContent {
            EfirScreen(sampleRadio(stationsView(catalog = stations), transition.value), commands::add)
        }
        val scale = compose.onNodeWithTag("band-scale")
        fun key(key: Key) = scale.performKeyInput { pressKey(key) }
        fun previewConfirmed() {
            key(Key.DirectionRight)
            key(Key.DirectionLeft)
            compose.onNodeWithTag("band-scale-preview-target").assertExists()
        }
        key(Key.Tab)
        scale.performSemanticsAction(SemanticsActions.RequestFocus)
        previewConfirmed()
        key(Key.Escape)
        key(Key.Enter)
        assertTrue(commands.isEmpty())
        previewConfirmed()
        compose.runOnIdle { transition.value = transition.value.copy(phase = TuningPhase.Seeking) }
        compose.runOnIdle { transition.value = transition.value.copy(phase = TuningPhase.Idle) }
        scale.performSemanticsAction(SemanticsActions.RequestFocus)
        key(Key.Enter)
        assertTrue(commands.isEmpty())
        previewConfirmed()
        key(Key.Enter)
        key(Key.Enter)
        assertEquals(listOf(RadioAction.Start), commands)
    }

    @Test fun escapeCancelsHeldTouchEvenIfTheFingerMovesBackOntoAStation() {
        val selections = mutableListOf<StationRef>()
        show(selected = { selections.add(it) }, playing = true)
        val scale = compose.onNodeWithTag("band-scale")
        scale.performKeyInput { pressKey(Key.Tab) }
        scale.performSemanticsAction(SemanticsActions.RequestFocus)
        scale.performTouchInput { down(center) }
        compose.onNodeWithTag("loupe").assertIsDisplayed()
        scale.performKeyInput { pressKey(Key.Tab) }
        scale.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        scale.performKeyInput { pressKey(Key.Escape) }
        compose.onNodeWithTag("loupe").assertDoesNotExist()
        scale.performTouchInput { moveBy(Offset(12f, 0f)); up() }
        assertTrue(selections.isEmpty())
    }

    @Test fun missingConfirmedFmHasNoLoupe() {
        show(confirmed = null)
        compose.onNodeWithTag("band-scale").performTouchInput { down(center) }
        compose.onNodeWithTag("loupe").assertDoesNotExist()
        compose.onNodeWithTag("band-scale").performTouchInput { up() }
    }
}

/** R21 includes the composited, dimmed neighbours, not just the raw text token. */
class LoupeContrastTest {
    @Test fun textMeetsR21InEveryThemeAndPaletteIncludingDimmedNeighbours() {
        Palette.entries.forEach { palette -> ResolvedTheme.entries.forEach { theme ->
            fun rgb(name: String) = DesignTokens.color(palette, theme, name).drop(1)
                .chunked(2).map { it.toInt(16) / 255.0 }
            fun luminance(rgb: List<Double>) = rgb.map {
                if (it <= .04045) it / 12.92 else Math.pow((it + .055) / 1.055, 2.4)
            }.let { it[0] * .2126 + it[1] * .7152 + it[2] * .0722 }
            fun contrast(fg: List<Double>, bg: List<Double>): Double {
                val a = luminance(fg); val b = luminance(bg)
                return (maxOf(a, b) + .05) / (minOf(a, b) + .05)
            }
            assertTrue("$palette/$theme selected", contrast(rgb("onAccent"), rgb("accent")) >= 4.5)
            val alpha = DesignTokens.number("size.loupe.neighbourAlpha").toDouble()
            val surface = rgb("surface")
            val dimmed = rgb("text").mapIndexed { i, value -> value * alpha + surface[i] * (1 - alpha) }
            assertTrue("$palette/$theme neighbours", contrast(dimmed, surface) >= 4.5)
        } }
    }
}
