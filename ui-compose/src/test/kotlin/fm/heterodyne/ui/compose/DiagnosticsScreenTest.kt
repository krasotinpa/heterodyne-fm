package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import kotlin.time.AbstractLongTimeSource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit
import kotlin.time.TestTimeSource
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1600dp-h800dp-land")
class DiagnosticsScreenTest {

    @Test fun changingReceiverAtTheSameFrequencyShowsTheModuleLevelAndIndependentRawByte() {
        val base = parking(confirmed = station(90300), connected = true,
            settings = sampleSettings.copy(showReception = false))
        val deadline = TestTimeSource().markNow() + 5_001.milliseconds
        val feature = mutableStateOf(Feature.FmQuality)
        val reading = mutableStateOf<ReceptionView?>(ReceptionView(9, 14.5, 0, deadline))
        compose.setContent {
            DiagnosticsScreen(base.copy(receiver = base.receiver.copy(features = setOf(feature.value)),
                tuning = base.tuning.copy(reception = reading.value))) {}
        }
        compose.onNodeWithText("14,5 дБ").assertIsDisplayed()
        compose.runOnIdle {
            feature.value = Feature.SignalLevel
            reading.value = ReceptionView(8, null, 2, deadline, rawByte7 = 0)
        }
        compose.onNodeWithText("Уровень сигнала").assertIsDisplayed()
        compose.onNodeWithText("8 из 10").assertIsDisplayed()
        compose.onNodeWithText("Исходное значение +7").assertIsDisplayed()
        compose.onNodeWithText("0").assertIsDisplayed()
        compose.onNodeWithText("2 с назад").assertIsDisplayed()
        compose.onNodeWithText("Отношение сигнал/шум (SNR)").assertDoesNotExist()
        compose.runOnIdle { reading.value = reading.value?.copy(rawByte7 = null) }
        compose.onNodeWithText("8 из 10").assertIsDisplayed()
        compose.onNodeWithText("Нет данных").assertIsDisplayed()
        compose.runOnIdle { reading.value = null }
        compose.onNodeWithText("90,3 МГц").assertIsDisplayed()
        compose.onAllNodesWithText("Нет данных").assertCountEquals(3)
    }

    @Test fun aNewerWindowReplacesTheDisplayedReadingByItsOwnDeadline() {
        val base = parking(confirmed = station(90300), connected = true)
        val clock = object : AbstractLongTimeSource(DurationUnit.MILLISECONDS) {
            override fun read() = compose.mainClock.currentTime
        }
        val reading = mutableStateOf<ReceptionView?>(null)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DiagnosticsScreen(base.copy(receiver = base.receiver.copy(features = setOf(Feature.FmQuality)),
                tuning = base.tuning.copy(reception = reading.value))) {}
        }
        fun display(value: ReceptionView?) = compose.runOnIdle {
            reading.value = value
            Snapshot.sendApplyNotifications()
        }
        for ((age, delayToNext) in listOf(900 to 200L, 1400 to 50L)) {
            display(ReceptionView(6, 14.5, age / 1000, clock.markNow() + (1_500 - age).milliseconds))
            compose.mainClock.advanceTimeBy(delayToNext)
            compose.onNodeWithText("6 из 10").assertIsDisplayed()
            display(ReceptionView(8, 8.5, 0, clock.markNow() + 1_500.milliseconds))
            compose.mainClock.advanceTimeBy(1_500 - age - delayToNext + 64)
            compose.onNodeWithText("6 из 10").assertDoesNotExist()
            compose.onNodeWithText("14,5 дБ").assertDoesNotExist()
            compose.onNodeWithText("8 из 10").assertIsDisplayed()
            compose.onNodeWithText("8,5 дБ").assertIsDisplayed()
            compose.onNodeWithText("0 с назад").assertIsDisplayed()
            display(null)
            compose.mainClock.advanceTimeBy(32)
        }
    }

    @Test fun qualityUpdatesOnceASecondAndLosesStaleNumbersEvenWhenTheEfirSwitchIsOff() {
        val base = parking(confirmed = station(90300), connected = true,
            settings = sampleSettings.copy(showReception = false))
        val deadline = TestTimeSource().markNow() + 1_500.milliseconds
        val reading = mutableStateOf<ReceptionView?>(ReceptionView(6, null, 0, deadline))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DiagnosticsScreen(base.copy(receiver = base.receiver.copy(features = setOf(Feature.FmQuality)),
                tuning = base.tuning.copy(reception = reading.value))) {}
        }
        compose.mainClock.advanceTimeBy(64)
        compose.onNodeWithText("90,3 МГц").assertIsDisplayed()
        compose.onNodeWithText("6 из 10").assertIsDisplayed()
        compose.onNodeWithText("Нет данных").assertIsDisplayed()
        compose.runOnIdle { reading.value = ReceptionView(7, 14.5, 1, deadline); Snapshot.sendApplyNotifications() }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("6 из 10").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("7 из 10").assertIsDisplayed()
        compose.onNodeWithText("14,5 дБ").assertIsDisplayed()
        compose.onNodeWithText("1 с назад").assertIsDisplayed()
        compose.runOnIdle { reading.value = ReceptionView(7, null, 0, deadline); Snapshot.sendApplyNotifications() }
        compose.mainClock.advanceTimeBy(50)
        compose.onNodeWithText("14,5 дБ").assertDoesNotExist()
        compose.onNodeWithText("Нет данных").assertIsDisplayed()
        compose.runOnIdle { reading.value = ReceptionView(8, 8.5, 0, deadline); Snapshot.sendApplyNotifications() }
        compose.mainClock.advanceTimeBy(50)
        compose.onNodeWithText("14,5 дБ").assertDoesNotExist()
        compose.onNodeWithText("Нет данных").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(950)
        compose.onNodeWithText("8,5 дБ").assertIsDisplayed()
        compose.onNodeWithText("8 из 10").assertIsDisplayed()
        compose.runOnIdle { reading.value = null; Snapshot.sendApplyNotifications() }
        compose.mainClock.advanceTimeBy(50)
        compose.onAllNodesWithText("Нет данных").assertCountEquals(3)
    }

    @Test fun diagnosticsNamesSelectedDeviceKind() {
        val profiles = listOf(moduleOption, testOption)
        val kind = mutableStateOf<ReceiverId?>(moduleOption.id)
        compose.setContent { DiagnosticsScreen(parking(profiles = profiles, selected = kind.value)) {} }
        compose.onNodeWithText("test-version").assertIsDisplayed()
        compose.onNodeWithText("Модуль").assertIsDisplayed()
        compose.runOnIdle { kind.value = ReceiverId("test") }
        compose.onNodeWithText("Тестовый приёмник").assertIsDisplayed()
        compose.runOnIdle { kind.value = ReceiverId("unknown") }
        compose.onNodeWithText("unknown").assertIsDisplayed()
        compose.runOnIdle { kind.value = null }
        compose.onNodeWithText("Не выбран").assertIsDisplayed()
    }
    @Test fun diagnosticsShowsConnectionProgressWithoutClaimingAnOpenDeviceIsConnected() {
        val state = mutableStateOf(parking())
        compose.setContent { DiagnosticsScreen(state.value) {} }
        for ((connection, label) in listOf(
            Connection.Disconnected to "Нет связи", Connection.DeviceFound to "Подключается",
            Connection.PermissionPending to "Нужно разрешение", Connection.Open to "Подключается",
            Connection.Observing to "Подключён",
        )) {
            compose.runOnIdle { state.value = state.value.copy(receiver = state.value.receiver.copy(connection = connection)) }
            compose.onNodeWithText(label).assertIsDisplayed()
        }
    }

    @Test fun diagnosticsShowsActualUsbStateForSdr() {
        val option = ReceiverOption(ReceiverId("sdr6"), "SDR6 V4", autostartOnReturn = false)
        val state = mutableStateOf(parking(profiles = listOf(option), selected = option.id))
        compose.setContent { DiagnosticsScreen(state.value) {} }
        compose.onNodeWithText("Нет связи").assertIsDisplayed()
        for ((connection, label) in listOf(Connection.PermissionPending to "Нужно разрешение", Connection.Observing to "Подключён")) {
            compose.runOnIdle { state.value = state.value.copy(receiver = state.value.receiver.copy(connection = connection)) }
            compose.onNodeWithText(label).assertIsDisplayed()
        }
    }

    @get:Rule val compose = createComposeRule()

    @Test fun diagnosticsShowsOnlyTheSelectedIqReceiversMeasuredGroupRatio() {
        val count = mutableStateOf<RdsGroupRate?>(RdsGroupRate(7, 8))
        compose.setContent { DiagnosticsScreen(parking(diagnostics = sampleDiagnostics.copy(rdsGroups = count.value))) {} }
        compose.onNodeWithText("Группы RDS за последние 60 с").assertExists()
        compose.onNodeWithText("7 из 8 возможных · 88 %").assertExists()
        compose.runOnIdle { count.value = RdsGroupRate(0, 0) }
        compose.onNodeWithText("Нет отсчётов IQ").assertExists()
        compose.runOnIdle { count.value = null }
        compose.onNodeWithText("Группы RDS за последние 60 с").assertDoesNotExist()
    }

    @Test fun parkedSwitchChangesModeAndExportExplainsDownloads() {
        val enabled = mutableStateOf(false)
        var exports = 0
        compose.setContent {
            DiagnosticsContent("test-version", "Модуль", "Подключён", enabled.value, ExportState.Idle, true, true,
                { enabled.value = it }, { exports++ })
        }
        compose.onNodeWithTag("diagnostics-version").assertIsDisplayed()
        compose.onNodeWithText("Модуль").assertIsDisplayed()
        compose.onNodeWithText("Подключён").assertIsDisplayed()
        compose.onNodeWithText("Журнал сохраняется в Download внутренней памяти.").assertIsDisplayed()
        compose.onNodeWithText("Скопируйте файл на SSD файловым менеджером.").assertIsDisplayed()
        compose.onNodeWithText("1. Отключите Модуль от USB.").assertDoesNotExist()
        compose.onNodeWithTag("developer-switch").assertIsOff()
            .assertHeightIsAtLeast(48.dp).performClick().assertIsOn()
        compose.onNodeWithText("Экспорт Журнала").performClick()
        assertEquals(1, exports)
        compose.onNodeWithTag("developer-switch").performClick().assertIsOff()
    }

    @Test fun drivingDisablesSwitchAndExport() {
        var changes = 0
        compose.setContent {
            DiagnosticsContent("test-version", null, "Не выбран", false, ExportState.Idle, false, false, { changes++ }, { changes++ })
        }
        compose.onNodeWithTag("developer-switch").assertIsNotEnabled().performClick()
        compose.onNodeWithText("Экспорт Журнала").assertIsNotEnabled().performClick()
        assertEquals(0, changes)
    }

    @Test fun busyExportDisablesButtonAndShowsSavedPathAndSize() {
        val state = mutableStateOf<ExportState>(ExportState.InProgress)
        var exports = 0
        compose.setContent {
            DiagnosticsContent("test-version", "Модуль", "Подключён", false, state.value, true, true, {}, { exports++ })
        }
        compose.onNodeWithText("Экспорт…").assertIsNotEnabled().performClick()
        assertEquals(0, exports)
        val path = "Download/heterodyne-diagnostic-123.log"
        for ((bytes, size) in listOf(
            10_330_163L to "10 330,2",
            0L to "0,0",
            1_000L to "1,0",
            1_049L to "1,0",
            1_050L to "1,1",
            999_950L to "1 000,0",
            Long.MAX_VALUE to "9 223 372 036 854 775,8",
        )) {
            compose.runOnIdle { state.value = ExportState.Exported(path, bytes) }
            compose.onNodeWithText("Экспорт Журнала").assertIsEnabled()
            compose.onNodeWithText("Журнал сохранён: $path, $size КБ").assertIsDisplayed()
        }
        compose.runOnIdle { state.value = ExportState.Failed }
        compose.onNodeWithText("Не удалось записать Журнал").assertIsDisplayed()
        compose.onNodeWithText("Журнал сохранён:", substring = true).assertDoesNotExist()
    }

    @Test fun badgeOnlyAppearsWhileEnabled() {
        val enabled = mutableStateOf(false)
        compose.setContent { DeveloperBadge(enabled.value) }
        compose.onNodeWithText("РАЗРАБОТЧИК").assertDoesNotExist()
        compose.runOnIdle { enabled.value = true }
        compose.onNodeWithText("РАЗРАБОТЧИК").assertIsDisplayed()
        compose.runOnIdle { enabled.value = false }
        compose.onNodeWithText("РАЗРАБОТЧИК").assertDoesNotExist()
    }
}
