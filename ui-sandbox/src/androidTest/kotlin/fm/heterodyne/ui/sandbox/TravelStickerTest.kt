package fm.heterodyne.ui.sandbox

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import fm.heterodyne.ui.compose.LocalTravelSticker
import fm.heterodyne.ui.compose.RadioSnapshot
import fm.heterodyne.ui.contract.RadioAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

class TravelStickerTest {
    @get:Rule val ui = createAndroidComposeRule<SandboxActivity>()

    @Test fun onlyTheAvailableStickerOccupiesTheExistingReserve() {
        fun text(value: String) = ui.onNodeWithText(value)
        fun tag(value: String) = ui.onNodeWithTag(value)
        val sticker = ui.onNodeWithContentDescription("Реклама. Кофе в дорогу")
        fun next() = tag("next-cue").performScrollTo().performClick()
        fun bounds() = listOf("efir-frequency", "efir-name", "efir-status", "traveller-reserve",
            "seek-group", "band-scale").map { tag(it).getUnclippedBoundsInRoot() } +
            listOf(text("Стоп"), ui.onNodeWithContentDescription("Стоянка")).map { it.getUnclippedBoundsInRoot() }

        sticker.assertDoesNotExist()
        text("Сценарии").performClick()
        text("Стенд наклейки").performClick()
        val before = bounds()
        val reserve = before[3].right - before[3].left
        val args = InstrumentationRegistry.getArguments()
        args.getString("reserve")?.let { assertEquals(it.toInt().dp, reserve) }
        val fits = reserve >= 193.dp
        capture("day-empty")
        sticker.assertDoesNotExist()
        next() // Loading
        sticker.assertDoesNotExist()
        assertEquals(before, bounds())
        next() // Available
        if (fits) {
            sticker.assertIsDisplayed().assertHasNoClickAction()
                .assert(SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsProperties.Focused))
        } else sticker.assertDoesNotExist()
        assertEquals(before, bounds())
        capture("day")
        if (fits) {
            sticker.performTouchInput { click() }
            assertEquals(before, bounds())
        }
        next() // Moving
        if (fits) sticker.assertIsDisplayed() else sticker.assertDoesNotExist()
        ui.onNodeWithContentDescription("Поиск ◀").assertDoesNotExist()
        ui.onNodeWithContentDescription("Поиск ▶").assertDoesNotExist()
        assertEquals(before[4], bounds()[4])
        capture("moving")
        next() // GPS unavailable
        if (fits) sticker.assertIsDisplayed() else sticker.assertDoesNotExist()
        assertEquals(before, bounds())
        capture("day-no-gps")
        next() // Dark
        if (fits) sticker.assertIsDisplayed() else sticker.assertDoesNotExist()
        capture("night")
        next() // Error
        sticker.assertDoesNotExist()
        capture("night-error")
        next() // Offline
        sticker.assertDoesNotExist()
        assertEquals(before, bounds())
        text("Стоп").performClick()
        text("Старт").assertIsDisplayed().performClick()
        text("Стоп").assertIsDisplayed()
        next() // Restored
        next() // RDS
        tag("efir-rds").assertIsDisplayed()
        if (fits) sticker.assertIsDisplayed() else sticker.assertDoesNotExist()
        assertEquals(before[4], bounds()[4])
        assertEquals(before[5], bounds()[5])
        next() // Receiver error
        tag("efir-status").assertIsDisplayed().assertTextEquals("Модуль не отвечает, переподключите USB")
        sticker.assertDoesNotExist()
        if (fits) assertStickerSendsNoAction()
    }

    private fun assertStickerSendsNoAction() {
        val actions = mutableListOf<RadioAction>()
        val snapshot = ScriptedRadioUi(Scenario.TravelStickers).state.value
        ui.runOnUiThread {
            ui.activity.setContent {
                CompositionLocalProvider(LocalTravelSticker provides
                    { width -> TravelSticker(width, snapshot.settings.resolvedTheme) }) {
                    RadioSnapshot(snapshot, { actions.add(it) })
                }
            }
        }
        ui.onNodeWithContentDescription("Реклама. Кофе в дорогу").performTouchInput { click() }
        ui.runOnIdle { assertEquals(emptyList<RadioAction>(), actions) }
        ui.onNodeWithText("Стоп").performClick()
        ui.runOnIdle { assertEquals(listOf(RadioAction.Stop), actions) }
    }

    private fun capture(scene: String) {
        if (InstrumentationRegistry.getArguments().getString("capture") != "true") return
        val frame = ui.onNodeWithTag("sandbox-radio").captureToImage().asAndroidBitmap()
        File(ui.activity.cacheDir, "515-$scene.png").outputStream().use {
            check(frame.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
