package fm.heterodyne.ui.sandbox

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.performClick as clickNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import fm.heterodyne.testing.UiFailureEvidence
import fm.heterodyne.ui.compose.RadioSnapshot
import fm.heterodyne.ui.contract.Palette
import fm.heterodyne.ui.contract.PsDisplay
import fm.heterodyne.ui.contract.RdsTextView
import fm.heterodyne.ui.contract.ResolvedTheme
import org.junit.rules.RuleChain
import org.junit.Rule
import org.junit.Test

class RdsComparisonTest {
    private val ui = createAndroidComposeRule<SandboxActivity>()
    private val failureEvidence = UiFailureEvidence(ui, SandboxActivity::class.java)
    @get:Rule val rules: RuleChain = RuleChain.outerRule(ui).around(failureEvidence)

    private fun SemanticsNodeInteraction.performClick() = failureEvidence.record("Нажать элемент") { clickNode() }

    @Test fun comparesLongFieldsAndKeepsControlsInPlace() {
        val args = InstrumentationRegistry.getArguments()
        args.getString("scale")?.let { assertEquals(it.toFloat(), ui.activity.resources.configuration.fontScale, 0.01f) }
        fun text(value: String) = ui.onNodeWithText(value)
        fun tag(value: String) = ui.onNodeWithTag(value)
        fun next() = tag("next-cue").performScrollTo().performClick()
        val parking = ui.onNodeWithContentDescription("Стоянка")
        fun controls(playing: Boolean) = (listOf(parking, tag("seek-group"), text(if (playing) "Стоп" else "Старт")) +
            listOf("Станция ◀", "Станция ▶", "Шаг ◀", "Шаг ▶").map(::text))
            .map { it.getUnclippedBoundsInRoot() }

        failureEvidence.mark("Открыть сценарий", "Сравнение длинных полей RDS")
        text("Сценарии").performClick()
        text("Сравнение длинных полей RDS").performClick()
        if (args.getString("theme") == "light") text("Сменить тему").performClick()
        assertPlaybackLabelFits("Старт")
        val firstControls = controls(playing = false)
        tag("efir-rds").assertIsDisplayed().assertTextContains("MAYAK FM", substring = true)
        tag("efir-rds").assertTextContains("Синтетическое сообщение", substring = true)
        assertRdsLineFits(tag("efir-rds"), overflowing = true)
        capture("marquee")
        text("Статично").performClick()
        tag("efir-rds").assertTextEquals("MAYAK FM")
        assertRdsLineFits(tag("efir-rds"))
        assertEquals(firstControls, controls(playing = false))
        capture("static")
        text("Полный текст").assertDoesNotExist()
        next()
        parking.performClick()
        text("Полный текст").performClick()
        tag("rds-full-text").assertTextContains("Синтетическое сообщение", substring = true)
        capture("parking")
        text("Закрыть").performClick()
        text("← Эфир").performClick()
        next()
        tag("efir-rds").assertDoesNotExist()
        assertEquals(firstControls, controls(playing = false))
        capture("expired")
        text("Бегущая строка").performClick()
        tag("rds-reserved").assertExists()
        assertEquals(firstControls, controls(playing = false))
        text("Статично").performClick()
        next()
        tag("efir-rds").assertTextEquals("MAYAK FM")
        next()
        tag("efir-rds").assertDoesNotExist()
        next()
        tag("efir-frequency").assertTextEquals("101,2")
        tag("efir-rds").assertDoesNotExist()
        assertPlaybackLabelFits("Стоп")
        val secondControls = controls(playing = true)
        capture("new-station")
        next()
        tag("efir-rds").assertIsDisplayed().assertTextEquals("ORBIT FM")
        assertRdsLineFits(tag("efir-rds"))
        assertEquals(secondControls, controls(playing = true))
        text("Бегущая строка").performClick()
        tag("efir-rds").assertIsDisplayed().assertTextContains("ORBIT FM", substring = true)
        assertRdsLineFits(tag("efir-rds"))
        assertEquals(secondControls, controls(playing = true))
    }

    @Test fun shortTextStaysStillWhileLongTextMoves() {
        val args = InstrumentationRegistry.getArguments()
        val initial = initialSnapshot(Scenario.RdsComparison)
        val theme = if (args.getString("theme") == "light") ResolvedTheme.Light else ResolvedTheme.Dark
        val short = "Концерт"
        val long = "Синтетическое сообщение: следующая нота прозвучит после паузы. Вечерний концерт завершён."
        val state = mutableStateOf(initial.copy(
            settings = initial.settings.copy(resolvedTheme = theme, palette = Palette.Amber, psDisplay = PsDisplay.Always),
            tuning = initial.tuning.copy(rds = RdsTextView("MAYAK FM", short)),
        ))
        ui.activityRule.scenario.onActivity { activity ->
            args.getString("scale")?.let { assertEquals(it.toFloat(), activity.resources.configuration.fontScale, 0.01f) }
            activity.setContent { RadioSnapshot(state.value, {}) }
        }

        val line = ui.onNodeWithTag("efir-rds")
        fun frame() = line.captureToImage().asAndroidBitmap()
        val firstShort = frame()
        ui.mainClock.autoAdvance = false
        try {
            ui.mainClock.advanceTimeBy(6_000)
            assertTrue("A line that fits must stay still", firstShort.sameAs(frame()))
            capture("short-amber")
            ui.runOnIdle { state.value = state.value.copy(tuning = state.value.tuning.copy(rds = RdsTextView("MAYAK FM", long))) }
            ui.mainClock.advanceTimeBy(64)
            val firstLong = frame()
            capture("long-amber-start")
            ui.mainClock.advanceTimeBy(6_000)
            val middle = frame()
            assertTrue("The overflowing line must move", !firstLong.sameAs(middle))
            capture("long-amber-middle")
            ui.mainClock.advanceTimeBy(8_500)
            assertTrue("The text must continue to move through the first pass", !middle.sameAs(frame()))
            capture("long-amber-end")
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    private fun assertPlaybackLabelFits(label: String) {
        val text = ui.onNode(hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
            useUnmergedTree = true)
        val results = mutableListOf<TextLayoutResult>()
        text.assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        assertEquals("The whole playback label must fit on one line: $label", label.length,
            layout.getLineEnd(0, visibleEnd = true))
        val bounds = text.fetchSemanticsNode().boundsInRoot
        assertTrue("The whole playback label must fit within its bounds: $label",
            layout.getLineRight(0) <= bounds.width + 0.5f && layout.getLineBottom(0) <= bounds.height + 0.5f)
    }

    private fun assertRdsLineFits(line: SemanticsNodeInteraction, overflowing: Boolean = false) {
        val results = mutableListOf<TextLayoutResult>()
        line.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        val bounds = line.fetchSemanticsNode().boundsInRoot
        assertEquals("RDS text size in sp", 22f, layout.layoutInput.style.fontSize.value, 0f)
        if (overflowing) {
            assertTrue("The synthetic message must overflow the visible line", layout.size.width > bounds.width)
        }
        val lineBottom = layout.getLineBottom(0)
        assertTrue("The line must show the full height of its glyphs ($lineBottom px in ${bounds.height} px)",
            lineBottom <= bounds.height + 0.5f)
    }

    private fun capture(scene: String) {
        if (InstrumentationRegistry.getArguments().getString("capture") != "true") return
        failureEvidence.mark("Снять кадр сценария", scene)
        ui.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("screencap -p /data/local/tmp/448-$scene.png").use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it.dup()).readBytes()
            }
    }
}
