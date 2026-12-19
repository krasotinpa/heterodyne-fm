package fm.heterodyne.ui.sandbox

import androidx.compose.ui.test.*
import androidx.compose.ui.test.performClick as clickNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import fm.heterodyne.testing.UiFailureEvidence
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
        val firstControls = controls(playing = false)
        tag("efir-rds").assertIsDisplayed().assertTextContains("MAYAK FM", substring = true)
        tag("efir-rds").assertTextContains("Синтетическое сообщение", substring = true)
        capture("marquee")
        text("Статично").performClick()
        tag("efir-rds").assertTextEquals("MAYAK FM")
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
        val secondControls = controls(playing = true)
        capture("new-station")
        next()
        tag("efir-rds").assertIsDisplayed().assertTextEquals("ORBIT FM")
        assertEquals(secondControls, controls(playing = true))
        text("Бегущая строка").performClick()
        tag("efir-rds").assertIsDisplayed().assertTextContains("ORBIT FM", substring = true)
        assertEquals(secondControls, controls(playing = true))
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
