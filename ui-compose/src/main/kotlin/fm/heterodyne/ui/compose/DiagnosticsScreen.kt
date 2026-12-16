package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun DiagnosticsScreen(state: RadioUiState, send: (RadioAction) -> Unit) {
    val view = state.diagnostics
    val receiver = state.receiver
    val name = receiver.availableProfiles.firstOrNull { it.id == receiver.selected }?.displayName ?: receiver.selected?.value
    DiagnosticsContent(view.buildVersion, name, receiver.connection == Connection.Observing, view.developerEnabled,
        view.export, Control.SetDeveloper in state.enabled, Control.ExportJournal in state.enabled,
        { send(RadioAction.SetDeveloper(it)) }, { send(RadioAction.ExportJournal) }, view.rdsGroups)
}

@Composable
internal fun DiagnosticsContent(version: String, receiverName: String?, connected: Boolean, developerEnabled: Boolean,
                                exportState: ExportState, canSetDeveloper: Boolean, canExport: Boolean,
                                setDeveloper: (Boolean) -> Unit, export: () -> Unit, rdsGroups: RdsGroupRate? = null) {
    val colors = LocalAppearanceColors.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.number("space.section").dp)) {
        ParkingHeading("Диагностика")
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.number("space.section").dp)) {
            ParkingCard(Modifier.weight(1f).testTag("diagnostics-version")) {
                ParkingNote("Версия приложения")
                ParkingHeading(version)
            }
            ParkingCard(Modifier.weight(1f)) {
                ParkingNote(receiverName ?: "Приёмник не выбран")
                ParkingNote("Связь с приёмником")
                ParkingHeading(if (connected) "Приёмник подключён" else "Приёмник не подключён")
            }
        }
        rdsGroups?.let { rate ->
            ParkingCard(Modifier.fillMaxWidth()) {
                ParkingNote("Группы RDS за последние 60 с")
                val result = if (rate.possible == 0) "Нет отсчётов IQ" else {
                    val percent = (rate.accepted * 100 + rate.possible / 2) / rate.possible
                    "${rate.accepted} из ${rate.possible} возможных · $percent %"
                }
                ParkingHeading(result)
            }
        }
        ParkingCard(Modifier.fillMaxWidth()) {
            ParkingNote("Журнал сохраняется в Download внутренней памяти.")
            ParkingNote("Скопируйте файл на SSD файловым менеджером.")
            val exportBusy = exportState == ExportState.InProgress
            Control(if (exportBusy) "Экспорт…" else "Экспорт Журнала",
                canExport && !exportBusy, export, settings = true)
            when (exportState) {
                is ExportState.Exported -> ParkingNote("Журнал сохранён: ${exportState.path}, ${exportState.sizeBytes} байт")
                ExportState.Failed -> ParkingText("Не удалось записать Журнал")
                ExportState.Idle, ExportState.InProgress -> Unit
            }
        }
        ParkingCard(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().heightIn(min = DesignTokens.number("size.touch.min").dp)
                .testTag("developer-switch")
                .toggleable(developerEnabled, enabled = canSetDeveloper, role = Role.Switch) {
                    if (canSetDeveloper) setDeveloper(it)
                }, verticalAlignment = Alignment.CenterVertically) {
                BasicText("Режим разработчика: ${if (developerEnabled) "Вкл" else "Выкл"}",
                    Modifier.weight(1f), style = designTextStyle("settingsBody", colors["text"]))
                Canvas(Modifier.size(DesignTokens.number("size.touch.min").dp)) {
                    val inset = DesignTokens.number("space.section").dp.toPx()
                    val radius = DesignTokens.number("space.plateGap").dp.toPx()
                    drawRoundRect(if (developerEnabled) colors["accent"] else colors["edge"],
                        topLeft = Offset(0f, inset), size = Size(size.width, size.height - inset * 2),
                        cornerRadius = CornerRadius(inset))
                    drawCircle(if (developerEnabled) colors["onAccent"] else colors["surface"], radius,
                        center = Offset(if (developerEnabled) size.width - inset else inset, size.height / 2))
                }
            }
            ParkingNote("Поток кадров, счётчики звука и кнопки команд. В Эфире виден значок «РАЗРАБОТЧИК».")
        }
    }
}
