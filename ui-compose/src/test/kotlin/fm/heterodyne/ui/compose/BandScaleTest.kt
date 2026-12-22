package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1600dp-h800dp-land")
class BandScaleTest {
    @get:Rule val compose = createComposeRule()

    @Test @Config(qualifiers = "w1200dp-h628dp-land-mdpi")
    fun efirShowsEveryPrototypeLabelAndAlignsScaleWithSideControls() {
        compose.setContent {
            val catalog = (0 until 12).map { CatalogStationView("station-$it", 87500 + it * 100, "Станция $it") }
            EfirScreen(sampleRadio(stationsView(catalog = catalog), tuning(confirmed = station(97700))), {})
        }
        val grid = compose.onNodeWithTag("catalog-grid").assertHeightIsEqualTo(144.dp)
            .fetchSemanticsNode().boundsInRoot
        val tiles = (0 until 8).map { index ->
            compose.onNodeWithText("Станция $index").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        assertTrue(tiles.all { it.top >= grid.top && it.bottom <= grid.bottom && it.height == 68f })
        assertTrue(tiles.take(4).all { it.top == tiles.first().top })
        assertTrue(tiles.drop(4).all { it.top == tiles[4].top })
        assertTrue(tiles[4].top > tiles.first().bottom)
        val scale = compose.onNodeWithTag("band-scale").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(145f, scale.height, 1f)
        val labels = listOf("87,5", "90", "92", "94", "96", "98", "100", "102", "104", "106", "108")
        val bounds = labels.map { label ->
            compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("band-scale")), useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        assertTrue(bounds.zipWithNext().all { (left, right) -> left.right < right.left })
        val side = compose.onNodeWithText("Предыдущая станция").fetchSemanticsNode().boundsInRoot
        assertEquals(side.top, scale.top, 1f)
    }

    @Test @Config(qualifiers = "w400dp-h300dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun narrowScaleKeepsBandEdgesAndAvoidsLabelOverlapsWithLargerText() {
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.3f)) {
                BandScale(emptyList(), emptyList(), tuning(confirmed = station(97700)))
            }
        }
        val labels = listOf("87,5", "90", "92", "94", "96", "98", "100", "102", "104", "106", "108")
        val visible = labels.mapNotNull { label ->
            compose.onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()
        }
        assertTrue(visible.size < labels.size)
        compose.onNodeWithText("87,5").assertIsDisplayed()
        compose.onNodeWithText("108").assertIsDisplayed()
        assertTrue(visible.zipWithNext().all { (left, right) -> left.boundsInRoot.right < right.boundsInRoot.left })
    }

    @Test fun cursorMovesOnlyForNewConfirmationAndRetargetsFromItsCurrentPosition() {
        val snap = mutableStateOf(tuning(confirmed = station(90300)))
        compose.setContent { BandScale(emptyList(), emptyList(), snap.value) }
        fun position() = compose.onNodeWithTag("band-scale-marker").fetchSemanticsNode().boundsInRoot.center.x
        val start = position()
        compose.runOnIdle { snap.value = tuning(TuningPhase.Waiting, 105000, station(90300)) }
        compose.onNodeWithTag("band-scale-preview-target").assertIsDisplayed()
        assertEquals(start, position(), 1f)
        compose.runOnIdle { snap.value = tuning(TuningPhase.Unconfirmed, null, station(90300)) }
        compose.onNodeWithTag("band-scale-preview-target").assertDoesNotExist()
        assertEquals(start, position(), 1f)
        compose.runOnIdle { snap.value = tuning(TuningPhase.Waiting, 105000, station(90300)) }
        compose.onNodeWithTag("band-scale-preview-target").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        fun publish(value: TuningView) {
            compose.runOnIdle { snap.value = value }
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(48)
        }
        publish(tuning(confirmed = station(105000)))
        val afterConfirmation = position()
        val scale = compose.onNodeWithTag("band-scale").fetchSemanticsNode().boundsInRoot
        val inset = with(compose.density) { 45.dp.toPx() }
        val destination = scale.left + inset + bandFraction(105000) * (scale.width - 2 * inset)
        assertTrue("cursor jumped to confirmation", afterConfirmation < destination - 1f)
        compose.onNodeWithTag("band-scale-marker").assertContentDescriptionContains("105,0", substring = true)
        compose.mainClock.advanceTimeBy(64)
        val inFlight = position()
        assertTrue(inFlight > start && inFlight < destination)
        publish(tuning(confirmed = station(90300)))
        assertTrue(position() > start + 1f)
        compose.mainClock.advanceTimeBy(300)
        assertEquals(start, position(), 1f)
    }

    @Test fun movingStripeLeavesCatalogMarksAndTargetOutlineVisible() {
        val snap = mutableStateOf(tuning(confirmed = station(90300)))
        val catalog = (91000..104900 step 100).map {
            CatalogStationView("station-$it", it, "Станция")
        }
        compose.setContent {
            BandScale(catalog, emptyList(), snap.value, marker = ScaleMarker.Stripe)
        }
        val stripe = compose.onNodeWithTag("band-scale-confirmed-stripe")
        val scale = compose.onNodeWithTag("band-scale")
        fun height() = stripe.fetchSemanticsNode().boundsInRoot.height
        val initialHeight = height()
        val initialCenter = stripe.fetchSemanticsNode().boundsInRoot.center.x
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { snap.value = tuning(confirmed = station(105000)) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(48)
        assertTrue("stripe did not move", stripe.fetchSemanticsNode().boundsInRoot.center.x > initialCenter)
        assertTrue("stripe covers a catalog mark", height() < initialHeight)
        assertEquals(scale.fetchSemanticsNode().boundsInRoot.bottom, stripe.fetchSemanticsNode().boundsInRoot.bottom, 1f)

        compose.runOnIdle { snap.value = tuning(TuningPhase.Waiting, 104500, station(105000)) }
        compose.mainClock.advanceTimeBy(16)
        compose.onNodeWithTag("band-scale-preview-target").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(300)
        assertEquals(initialHeight, height(), 1f)
    }

    @Test fun savedCursorMovesToConfirmedFrequencyForEveryShape() {
        val shape = mutableStateOf(ScaleMarker.Pin)
        val snapshot = mutableStateOf(tuning(TuningPhase.Disconnected, null, null))
        compose.setContent {
            BandScale(emptyList(), emptyList(), snapshot.value.copy(saved = station(87500)), marker = shape.value)
        }
        fun assertCursor(frequency: String, fraction: Float) {
            val node = compose.onNodeWithTag("band-scale-marker").assertIsDisplayed()
            node.assertContentDescriptionContains(frequency, substring = true)
            val scale = compose.onNodeWithTag("band-scale").fetchSemanticsNode().boundsInRoot
            val inset = with(compose.density) { 45.dp.toPx() }
            assertEquals(scale.left + inset + fraction * (scale.width - 2 * inset),
                node.fetchSemanticsNode().boundsInRoot.center.x, 1f)
        }
        ScaleMarker.entries.forEach { marker ->
            compose.runOnIdle {
                shape.value = marker
                snapshot.value = tuning(TuningPhase.Disconnected, null, null)
            }
            assertCursor("87,5", 0f)
            compose.runOnIdle {
                snapshot.value = tuning(TuningPhase.Idle, null, station(108000))
            }
            assertCursor("108,0", 1f)
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun largeFlagFitsAtBothBandEdges() {
        val frequency = mutableStateOf(108000)
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.3f)) {
                BandScale(emptyList(), emptyList(), tuning(confirmed = station(frequency.value)), marker = ScaleMarker.Flag)
            }
        }
        for (khz in listOf(108000, 87500)) {
            compose.runOnIdle { frequency.value = khz }
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            val label = compose.onNode(hasText(frequencyText(khz)) and hasAnyAncestor(hasTestTag("band-scale-marker")),
                useUnmergedTree = true)
            label.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertEquals(frequencyText(khz).length, layout.getLineEnd(0, visibleEnd = true))
            assertTrue(layout.getLineRight(0) <= layout.size.width)
            assertTrue(layout.getLineBottom(0) <= layout.size.height)
            val scale = compose.onNodeWithTag("band-scale").fetchSemanticsNode().boundsInRoot
            val text = label.fetchSemanticsNode().boundsInRoot
            assertTrue(text.left >= scale.left && text.right <= scale.right)
        }
    }

    @Test @Config(qualifiers = "w728dp-h300dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun closeFlagsKeepBothFrequenciesInsideScaleWithoutMovingTheTargetStem() {
        val pair = mutableStateOf(97700 to 98000)
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.3f)) {
                BandScale(emptyList(), emptyList(), tuning(TuningPhase.Waiting, pair.value.second,
                    station(pair.value.first)), marker = ScaleMarker.Flag)
            }
        }
        val scale = compose.onNodeWithTag("band-scale").fetchSemanticsNode().boundsInRoot
        val inset = 45f
        fun label(khz: Int, tag: String) = compose.onNode(hasText(frequencyText(khz)) and
            hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        for ((current, target) in listOf(97700 to 98000, 107900 to 108000, 87600 to 87500, 108000 to 107900)) {
            compose.runOnIdle { pair.value = current to target }
            val confirmed = label(current, "band-scale-marker")
            val pending = label(target, "band-scale-preview-target")
            assertFalse("$confirmed overlaps $pending", confirmed.overlaps(pending))
            assertTrue(pending.left >= scale.left && pending.right <= scale.right)
            val stem = compose.onNodeWithTag("band-scale-preview-target").fetchSemanticsNode().boundsInRoot.center.x
            assertEquals(scale.left + inset + bandFraction(target) * (scale.width - 2 * inset), stem, 1f)
        }
    }

    @Test @Config(qualifiers = "w1024dp-h528dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun raisedMarkerAndTargetClearTheNearbyRulerLabelWithLargeText() {
        val shape = mutableStateOf(ScaleMarker.Flag)
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.3f)) {
                BandScale(emptyList(), emptyList(), tuning(TuningPhase.Waiting, 98000, station(97700)),
                    marker = shape.value, height = 112.dp)
            }
        }
        val rulerLabel = compose.onNodeWithText("98", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val scale = compose.onNodeWithTag("band-scale").fetchSemanticsNode().boundsInRoot
        for (marker in listOf(ScaleMarker.Flag, ScaleMarker.Needle, ScaleMarker.Drop)) {
            compose.runOnIdle { shape.value = marker }
            val filled = compose.onNodeWithTag("scale-marker-${marker.name}-filled", useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val outline = compose.onNodeWithTag("scale-marker-${marker.name}-outline", useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            for ((frequency, bounds) in listOf(97700 to filled, 98000 to outline)) {
                assertTrue("$marker at $frequency overlaps the ruler label: $bounds vs $rulerLabel",
                    bounds.top >= scale.top && bounds.bottom < rulerLabel.top)
                assertEquals(scale.left + 45f + bandFraction(frequency) * (scale.width - 90f), bounds.center.x, 1f)
            }
        }
    }

    @Test @Config(qualifiers = "w1024dp-h528dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun stripeFrequencySitsLowerAndClearsTheStripeAtBothEdgesAndInTheMiddle() {
        val frequency = mutableStateOf(97700)
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.3f)) {
                BandScale(emptyList(), emptyList(), tuning(confirmed = station(frequency.value)),
                    marker = ScaleMarker.Stripe, height = 112.dp)
            }
        }
        val scale = compose.onNodeWithTag("band-scale").fetchSemanticsNode().boundsInRoot
        val rulerLabel = compose.onNodeWithText("98", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        for (khz in listOf(97700, 87500, 108000)) {
            compose.runOnIdle { frequency.value = khz }
            val label = compose.onAllNodesWithText(frequencyText(khz), useUnmergedTree = true)
                .fetchSemanticsNodes().map { it.boundsInRoot }.single { it.top < rulerLabel.top }
            val slider = compose.onNodeWithTag("band-scale-marker").fetchSemanticsNode().boundsInRoot
            assertFalse("Frequency $khz overlaps the slider: $label vs $slider", label.overlaps(slider))
            assertTrue(label.left >= scale.left && label.right <= scale.right)
            assertTrue(label.top > scale.top && label.bottom < rulerLabel.top)
        }
    }

    @Test @Config(qualifiers = "w1024dp-h528dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun stripeFrequencyClearsNearbyTargetsEvenInCompactWindow() {
        val pair = mutableStateOf(97700 to 98300)
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.3f)) {
                BandScale(emptyList(), emptyList(), tuning(TuningPhase.Waiting, pair.value.second, station(pair.value.first)),
                    marker = ScaleMarker.Stripe, height = 112.dp)
            }
        }
        val rulerLabel = compose.onNodeWithText("98", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        for ((confirmed, target) in listOf(97700 to 98300, 87500 to 88000, 108000 to 107500)) {
            compose.runOnIdle { pair.value = confirmed to target }
            val label = compose.onAllNodesWithText(frequencyText(confirmed), useUnmergedTree = true)
                .fetchSemanticsNodes().map { it.boundsInRoot }.single { it.top < rulerLabel.top }
            val outline = compose.onNodeWithTag("band-scale-preview-target").assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            assertFalse("Frequency $confirmed overlaps target $target: $label vs $outline", label.overlaps(outline))
        }
    }

    @Test fun targetBeforeFirstConfirmationUsesOutlineWithoutConfirmedMarker() {
        compose.setContent {
            BandScale(emptyList(), emptyList(), tuning(
                TuningPhase.Waiting, 97700, null, saved = station(90300)))
        }
        compose.onNodeWithTag("scale-marker-Pin-outline").assertIsDisplayed()
        compose.onNodeWithTag("band-scale-marker").assertDoesNotExist()
    }

    @Test fun stripeShowsPendingTargetBeforeAndAfterFirstConfirmation() {
        val snap = mutableStateOf(tuning(TuningPhase.Waiting, targetKhz = 101200))
        compose.setContent { BandScale(emptyList(), emptyList(), snap.value, marker = ScaleMarker.Stripe) }
        compose.onNodeWithTag("band-scale-preview-target").assertContentDescriptionContains("101,2", substring = true)
        compose.onNodeWithTag("band-scale-marker").assertDoesNotExist()
        compose.runOnIdle { snap.value = snap.value.copy(confirmed = station(90300)) }
        compose.onNodeWithTag("band-scale-confirmed-stripe").assertContentDescriptionContains("90,3", substring = true)
        compose.onNodeWithTag("band-scale-preview-target").assertContentDescriptionContains("101,2", substring = true)
    }

    @Test fun shapesApplyImmediatelyAndTransitionTargetIsOutlinedUntilConfirmed() {
        val marker = mutableStateOf(ScaleMarker.Pin)
        val snapshot = mutableStateOf(tuning(TuningPhase.Idle, null, station(97700)))
        compose.setContent { BandScale(emptyList(), emptyList(), snapshot.value, marker = marker.value) }
        ScaleMarker.entries.filter { it != ScaleMarker.Stripe }.forEach { shape ->
            compose.runOnIdle {
                marker.value = shape
                snapshot.value = tuning(TuningPhase.Idle, null, station(97700))
            }
            compose.onNodeWithTag("scale-marker-${shape.name}-filled").assertIsDisplayed()
            compose.runOnIdle { snapshot.value = snapshot.value.copy(phase = TuningPhase.Waiting, targetKhz = 100000) }
            compose.onNodeWithTag("scale-marker-${shape.name}-outline").assertIsDisplayed()
            compose.onNodeWithTag("scale-marker-${shape.name}-filled").assertIsDisplayed()
            compose.runOnIdle { snapshot.value = tuning(TuningPhase.Idle, null, station(100000)) }
            compose.onNodeWithTag("scale-marker-${shape.name}-outline").assertDoesNotExist()
        }
        compose.runOnIdle { marker.value = ScaleMarker.Stripe }
        compose.onNodeWithTag("band-scale-confirmed-stripe").assertIsDisplayed()
    }

    @Test fun confirmedStripeAndLoupeTargetHaveDistinctGeometry() {
        val stations = (0 until 52).map { CatalogStationView("id-$it", 87500 + 300 * it, "Станция $it") }
        val snapshot = mutableStateOf(tuning(TuningPhase.Idle, null, station(97700)))
        compose.setContent {
            BandScale(stations, emptyList(), snapshot.value, loupeEnabled = true, marker = ScaleMarker.Stripe)
        }
        val stripe = compose.onNodeWithTag("band-scale-confirmed-stripe").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val slider = compose.onNodeWithTag("band-scale-marker").fetchSemanticsNode().boundsInRoot
        assertTrue(stripe.width > slider.width)
        assertTrue(stripe.height > with(compose.density) { tokenDp("size.scale.markPreset.1").toPx() })
        compose.onNodeWithTag("band-scale-preview-target").assertDoesNotExist()
        val scale = compose.onNodeWithTag("band-scale")
        scale.performTouchInput { down(androidx.compose.ui.geometry.Offset(width.toFloat() - 1, centerY)) }
        val target = compose.onNodeWithTag("band-scale-preview-target").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(target.height > stripe.height)
        assertEquals(stripe, compose.onNodeWithTag("band-scale-confirmed-stripe").fetchSemanticsNode().boundsInRoot)
        scale.performTouchInput { up() }
        compose.onNodeWithTag("band-scale-preview-target").assertDoesNotExist()
        compose.runOnIdle { snapshot.value = snapshot.value.copy(confirmed = null) }
        compose.onNodeWithTag("band-scale-confirmed-stripe").assertDoesNotExist()
    }

    @Test fun efirShows53StationsAndMarkerOnlyFollowsConfirmation() {
        val stations = (0 until 52).map { CatalogStationView("id-$it", 87500 + 300 * it, "Станция $it") }
        val catalog = stations + CatalogStationView("test", 108000, "Тестовая")
        val snapshot = mutableStateOf(tuning(TuningPhase.Idle, null, station(97750)))
        compose.setContent {
            EfirScreen(sampleRadio(stations = stationsView(catalog = catalog), tuning = snapshot.value), {})
        }
        val scale = compose.onNodeWithTag("band-scale").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        fun marker() = compose.onNodeWithTag("band-scale-marker").fetchSemanticsNode().boundsInRoot.center.x
        val middle = marker()
        assertEquals(scale.center.x, middle, 1f)
        compose.runOnIdle { snapshot.value = snapshot.value.copy(phase = TuningPhase.Waiting, targetKhz = 108000) }
        assertEquals(middle, marker(), .1f)
        compose.runOnIdle { snapshot.value = snapshot.value.copy(confirmed = station(108000)) }
        val density = compose.density
        assertEquals(scale.right - with(density) { 45.dp.toPx() }, marker(), 1f)
        compose.runOnIdle { snapshot.value = snapshot.value.copy(confirmed = null) }
        compose.onNodeWithTag("band-scale-marker").assertDoesNotExist()
    }
}
