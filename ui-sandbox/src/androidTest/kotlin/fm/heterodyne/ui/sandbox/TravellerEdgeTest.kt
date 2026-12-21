package fm.heterodyne.ui.sandbox

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.compose.ui.unit.size
import androidx.test.platform.app.InstrumentationRegistry
import fm.heterodyne.ui.compose.EditionPreview
import fm.heterodyne.ui.compose.LocalEditionPreview
import fm.heterodyne.ui.compose.LocalTravelSticker
import fm.heterodyne.ui.compose.RadioSnapshot
import fm.heterodyne.ui.contract.Control
import fm.heterodyne.ui.contract.Direction
import fm.heterodyne.ui.contract.RadioAction
import fm.heterodyne.ui.contract.ResolvedTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class TravellerEdgeTest {
    @get:Rule val ui = createAndroidComposeRule<SandboxActivity>()

    @Test fun sideKeysAndEngravingsAtTheCurrentWindowSize() {
        val args = InstrumentationRegistry.getArguments()
        val profileWidth = args.getString("window")
        assumeTrue("Requires a 1200, 1024 or 935 dp Traveller profile", profileWidth != null)
        val width = requireNotNull(profileWidth).toInt()
        val large = args.getString("large") == "true"
        assertEquals(if (large) 1.3f else 1f, ui.activity.resources.configuration.fontScale, .01f)
        fun text(value: String) = ui.onNodeWithText(value)
        fun next() = ui.onNodeWithTag("next-cue").performScrollTo().performClick()
        fun bounds() = listOf("Предыдущая станция", "Шаг вниз", "Следующая станция", "Шаг вверх")
            .map { text(it).getUnclippedBoundsInRoot() }

        text("Сценарии").performClick()
        text("Стенд наклейки").performClick()
        next()
        next()
        val (leftStation, leftStep, rightStation, rightStep) = bounds()
        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
            putString("keys", "${leftStation.width} wide, station ${leftStation.height}, step ${leftStep.height}, gap ${leftStep.top - leftStation.bottom}")
        })
        assertEquals(leftStation.top, rightStation.top)
        assertEquals(leftStation.size, rightStation.size)
        assertEquals(leftStep.top, rightStep.top)
        assertEquals(leftStep.size, rightStep.size)
        val expectedStation = when (width) {
            1200 -> 271
            1024 -> 216
            else -> 190
        } - if (large) 12 else 0
        assertEquals(expectedStation.toFloat(), leftStation.height.value, 3f)
        assertEquals(when (width) { 1200 -> 110.dp; 1024 -> 92.dp; else -> 89.dp }, leftStep.height)
        assertEquals(8.dp, leftStep.top - leftStation.bottom)

        fun assertEngraving(value: String) = text(value).assertIsDisplayed().assertHasNoClickAction()
            .assert(SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsProperties.Focused))
        assertEngraving("Heterodyne FM")
        val version = "ver. 0.1.0"
        assertEngraving(version)
        text("FREE").assertDoesNotExist()
        val geometry = bounds()
        text("FREE · стенд").performScrollTo().performClick()
        assertEngraving("FREE")
        assertEquals(geometry, bounds())
        capture("day-free")
        text("PRO · стенд").performScrollTo().performClick()
        assertEngraving("PRO")
        assertEquals(geometry, bounds())
        capture("day-pro")
        text("Без редакции").performScrollTo().performClick()
        text("PRO").assertDoesNotExist()
        assertEquals(geometry, bounds())
        capture("day-unknown")

        next()
        next()
        text("FREE · стенд").performScrollTo().performClick()
        next()
        assertEngraving("FREE")
        capture("night-free")

        text("Длинная версия").performScrollTo().performClick()
        val longVersion = "ver. 2.12.0-rc.11+6789abc"
        val node = assertEngraving(longVersion)
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(results) }
        assertTrue(results.single().lineCount > 1)
        val layout = results.single()
        capture("night-long")
        assertTrue("Version: ${layout.lineCount} lines at ${layout.size}", !layout.hasVisualOverflow)
        assertEquals(geometry, bounds())
    }

    @Test fun eachSideKeySendsItsOriginalActionOnceEvenAfterAHold() {
        val actions = mutableListOf<RadioAction>()
        val current = ScriptedRadioUi(Scenario.TravelStickers).state.value
        val snapshot = current.copy(enabled = current.enabled + setOf(Control.MoveInSelection, Control.Step))
        ui.runOnUiThread { ui.activity.setContent { RadioSnapshot(snapshot, { actions.add(it) }) } }
        listOf("Предыдущая станция", "Следующая станция", "Шаг вниз", "Шаг вверх").forEach { label ->
            ui.onNodeWithText(label).performTouchInput { longClick(durationMillis = 1400) }
        }
        ui.runOnIdle {
            assertEquals(listOf(RadioAction.MoveInSelection(Direction.Down), RadioAction.MoveInSelection(Direction.Up),
                RadioAction.Step(Direction.Down), RadioAction.Step(Direction.Up)), actions)
        }
    }

    @Test fun activeKeysWithTheAcceptedSyntheticStation() {
        assumeTrue("Requires screenshot capture", InstrumentationRegistry.getArguments().getString("capture") == "true")
        val current = ScriptedRadioUi(Scenario.TravelStickers).state.value
        val state = mutableStateOf(current.copy(enabled = current.enabled + setOf(Control.MoveInSelection, Control.Step)))
        val edition = mutableStateOf<EditionPreview?>(EditionPreview.FREE)
        ui.runOnUiThread {
            ui.activity.setContent {
                val theme = state.value.settings.resolvedTheme
                Box(Modifier.fillMaxSize().systemBarsPadding().padding(top = 48.dp)) {
                    CompositionLocalProvider(
                        LocalEditionPreview provides edition.value,
                        LocalTravelSticker provides { width -> TravelSticker(width, theme) },
                    ) { RadioSnapshot(state.value, {}, Modifier.testTag("sandbox-radio")) }
                }
            }
        }
        capture("active-day-free")
        ui.runOnIdle { edition.value = EditionPreview.PRO }
        capture("active-day-pro")
        ui.runOnIdle { edition.value = null }
        capture("active-day-unknown")
        ui.runOnIdle {
            edition.value = EditionPreview.FREE
            state.value = state.value.copy(settings = state.value.settings.copy(resolvedTheme = ResolvedTheme.Dark))
        }
        capture("active-night-free")
        ui.runOnIdle { state.value = state.value.copy(diagnostics = state.value.diagnostics.copy(buildVersion = TRAVELLER_LONG_VERSION)) }
        capture("active-night-long")
    }

    private fun capture(scene: String) {
        if (InstrumentationRegistry.getArguments().getString("capture") != "true") return
        val frame = ui.onNodeWithTag("sandbox-radio").captureToImage().asAndroidBitmap()
        File(ui.activity.cacheDir, "516-$scene.png").outputStream().use {
            check(frame.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
