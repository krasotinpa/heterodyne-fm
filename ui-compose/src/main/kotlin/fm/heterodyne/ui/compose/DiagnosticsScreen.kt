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
    DiagnosticsContent(view.buildVersion, name, receiver.connectionTitle, view.developerEnabled,
        view.export, Control.SetDeveloper in state.enabled, Control.ExportJournal in state.enabled,
        { send(RadioAction.SetDeveloper(it)) }, { send(RadioAction.ExportJournal) }, view.rdsGroups)
}

@Composable
internal fun DiagnosticsContent(version: String, receiverName: String?, connectionTitle: String, developerEnabled: Boolean,
                                exportState: ExportState, canSetDeveloper: Boolean, canExport: Boolean,
                                setDeveloper: (Boolean) -> Unit, export: () -> Unit, rdsGroups: RdsGroupRate? = null) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.number("space.section").dp)) {
        ParkingHeading("Диагностика")
        ParkingHeading("Показания")
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.number("space.section").dp)) {
            ParkingCard(Modifier.weight(1f).testTag("diagnostics-version")) {
                ParkingNote("Версия приложения")
                ParkingHeading(version)
            }
            ParkingCard(Modifier.weight(1f)) {
                receiverName?.let { ParkingNote(it) }
                ParkingNote("Связь с приёмником")
                ParkingHeading(connectionTitle)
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
            ParkingHeading("Журнал")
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
            SettingsSwitch("Режим разработчика", developerEnabled, canSetDeveloper,
                Modifier.testTag("developer-switch"), onChange = setDeveloper)
            ParkingNote("Поток кадров, счётчики звука и кнопки команд. В Эфире виден значок «РАЗРАБОТЧИК».")
        }
    }
}

internal val ReceiverView.connectionTitle: String
    get() {
        if (selected == null) return "Не выбран"
        val binding = availableProfiles.firstOrNull { it.id == selected }?.binding
        return when (connection) {
            Connection.Disconnected -> if (binding is ManualBinding.Candidate) "Нужна привязка" else "Нет связи"
            Connection.DeviceFound, Connection.Open -> "Подключается"
            Connection.PermissionPending -> "Нужно разрешение"
            Connection.Observing -> if (binding == ManualBinding.Bound) "Привязан, USB разрешён" else "Подключён"
        }
    }

@Composable
internal fun SettingsSwitch(label: String, checked: Boolean, enabled: Boolean, modifier: Modifier,
                            onChange: (Boolean) -> Unit) {
    val colors = LocalAppearanceColors.current
    Row(modifier.fillMaxWidth().heightIn(min = tokenDp("size.settings.target"))
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically) {
        BasicText("$label: ${if (checked) "Вкл" else "Выкл"}", Modifier.weight(1f),
            style = designSettingsTextStyle("settingsBody", colors["text"]))
        Canvas(Modifier.size(tokenDp("size.touch.min"))) {
            val inset = tokenDp("space.section").toPx()
            val radius = tokenDp("space.plateGap").toPx()
            drawRoundRect(if (checked) colors["accent"] else colors["edge"],
                topLeft = Offset(0f, inset), size = Size(size.width, size.height - inset * 2),
                cornerRadius = CornerRadius(inset))
            drawCircle(if (checked) colors["onAccent"] else colors["surface"], radius,
                center = Offset(if (checked) size.width - inset else inset, size.height / 2))
        }
    }
}
