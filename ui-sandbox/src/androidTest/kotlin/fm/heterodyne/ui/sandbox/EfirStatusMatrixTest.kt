package fm.heterodyne.ui.sandbox

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.performClick as clickNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import fm.heterodyne.ui.compose.RadioSnapshot
import fm.heterodyne.ui.contract.*
import org.junit.Assert.*
import fm.heterodyne.testing.UiFailureEvidence
import org.junit.rules.RuleChain
import org.junit.Rule
import org.junit.Test

class EfirStatusMatrixTest {
    private val ui = createAndroidComposeRule<SandboxActivity>()
    private val failureEvidence = UiFailureEvidence(ui, SandboxActivity::class.java)
    @get:Rule val rules: RuleChain = RuleChain.outerRule(ui).around(failureEvidence)

    private fun SemanticsNodeInteraction.performClick() = failureEvidence.record("Нажать элемент") { clickNode() }

    @Test fun efirStatusesFitAndExposeOneSelectedStation() {
        failureEvidence.mark("Подготовить матрицу статусов", "Эфир")
        val args = InstrumentationRegistry.getArguments()
        val light = args.getString("theme") == "light"
        val width = args.getString("width", "935").toInt()
        val height = args.getString("height", "493").toInt()
        val theme = if (light) ResolvedTheme.Light else ResolvedTheme.Dark
        val initial = initialSnapshot(Scenario.Working).let {
            it.copy(settings = it.settings.copy(resolvedTheme = theme),
                diagnostics = it.diagnostics.copy(developerEnabled = true),
                enabled = setOf(Control.Step, Control.SelectStation, Control.CheckConnection))
        }
        val state = mutableStateOf(initial)
        ui.activityRule.scenario.onActivity { activity ->
            args.getString("scale")?.let { assertEquals(it.toFloat(), activity.resources.configuration.fontScale, 0.01f) }
            activity.setContent {
                Box(Modifier.requiredSize(width.dp, height.dp)) {
                    RadioSnapshot(state.value, {})
                }
            }
        }
        fun capture(scenario: String) {
            if (args.getString("capture") != "true") return
            failureEvidence.mark("Снять кадр сценария", scenario)
            ui.waitForIdle()
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("screencap -p /data/local/tmp/446-$scenario.png").use {
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(it.dup()).readBytes()
                }
        }
        val empty = initial.stations.copy(selections = listOf(SelectionView("Пустая", emptyList())),
            activeSelectionName = "Пустая")
        ui.runOnIdle { state.value = initial.copy(stations = empty, moving = true,
            tuning = initial.tuning.copy(targetKhz = 101200, phase = TuningPhase.Waiting)) }
        val status = ui.onNodeWithTag("efir-status")
        status.assertTextEquals("ожидание")
        assertFits(status)
        ui.onNodeWithText("Подборка пуста — добавьте станции в режиме стоянки").assertIsDisplayed()

        ui.runOnIdle {
            state.value = state.value.copy(tuning = state.value.tuning.copy(wheelSeekHintSeconds = 3))
        }
        status.assertTextEquals("ожидание · Поиск доступен через 3 с")
        assertFits(status)
        ui.runOnIdle { state.value = state.value.copy(tuning = initial.tuning.copy(wheelSeekHintSeconds = 3)) }
        status.assertTextEquals("Поиск доступен через 3 с")
        assertFits(status)
        capture("wheel-hint")

        val step = ui.onNodeWithText("Шаг вверх")
        ui.runOnIdle {
            state.value = initial.copy(tuning = initial.tuning.copy(phase = TuningPhase.Seeking),
                enabled = initial.enabled - Control.Step)
        }
        status.assertTextEquals("идёт поиск…")
        assertFits(status)
        step.assertIsNotEnabled()
        capture("seeking")
        ui.runOnIdle { state.value = initial.copy(tuning = initial.tuning.copy(phase = TuningPhase.SeekIncomplete)) }
        status.assertTextEquals("Поиск не завершён")
        assertFits(status)
        step.assertIsEnabled()
        capture("seek-incomplete")

        ui.runOnIdle { state.value = initial.copy(stations = empty.copy(dataIssue = DataIssue.Recovered),
            tuning = initial.tuning.copy(confirmed = null, saved = null, phase = TuningPhase.Unconfirmed),
            disabledReason = DisabledReason.Unconfirmed, enabled = setOf(Control.CheckConnection, Control.EnterParking)) }
        assertFits(ui.onNodeWithTag("efir-name").assertTextEquals("Частота не выбрана"))
        val recovery = ui.onNodeWithText("Проверить связь").assertIsDisplayed()
        assertFits(recovery)
        assertFits(ui.onNodeWithText("Восстановлены исходные данные").assertIsDisplayed())
        ui.onNodeWithText("РАЗРАБОТЧИК").assertIsDisplayed()
        status.assertTextEquals("Нет ответа от приёмника")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Перестройка не подтверждена"))
        assertFits(status)
        capture("status")

        val confirmed = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Подтверждена")
        val pending = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Ожидаем ответ")
        val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        ui.runOnIdle {
            state.value = initial.copy(tuning = initial.tuning.copy(phase = TuningPhase.Waiting, targetKhz = 101200))
        }
        ui.onAllNodes(selected and confirmed).assertCountEquals(1)
        ui.onAllNodes(pending).assertCountEquals(2)
        ui.onAllNodes(selected and pending).assertCountEquals(0)
        ui.runOnIdle { state.value = initial.copy(tuning = initial.tuning.copy(confirmed = second)) }
        ui.onAllNodes(selected and confirmed).assertCountEquals(1)
        ui.onAllNodes(pending).assertCountEquals(0)
    }

    private fun assertFits(node: SemanticsNodeInteraction) {
        val results = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        assertTrue(layout.layoutInput.text.text, layout.getLineBottom(layout.lineCount - 1) <= layout.size.height + 0.5f)
        assertTrue(layout.layoutInput.text.text, (0 until layout.lineCount).all { layout.getLineRight(it) <= layout.size.width + 0.5f })
        assertFalse(layout.layoutInput.text.text, layout.isLineEllipsized(layout.lineCount - 1))
    }
}
