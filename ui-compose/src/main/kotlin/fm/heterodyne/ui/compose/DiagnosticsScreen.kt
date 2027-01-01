package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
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
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
internal fun DiagnosticsScreen(state: RadioUiState, back: (() -> Unit)? = null, openTools: (() -> Unit)? = null,
                               send: (RadioAction) -> Unit) {
    val view = state.diagnostics
    val receiver = state.receiver
    val signalLevel = Feature.SignalLevel in receiver.features
    val name = receiver.availableProfiles.firstOrNull { it.id == receiver.selected }?.displayName ?: receiver.selected?.value
    DiagnosticsContent(view.buildVersion, name, receiver.connectionTitle, view.developerEnabled,
        view.export, Control.SetDeveloper in state.enabled, Control.ExportJournal in state.enabled,
        { send(RadioAction.SetDeveloper(it)) }, { send(RadioAction.ExportJournal) }, view.rdsGroups, back, openTools,
        quality = state.tuning.takeIf { signalLevel || Feature.FmQuality in receiver.features }, signalLevel = signalLevel)
}

@Composable
internal fun DiagnosticsContent(version: String, receiverName: String?, connectionTitle: String, developerEnabled: Boolean,
                                exportState: ExportState, canSetDeveloper: Boolean, canExport: Boolean,
                                setDeveloper: (Boolean) -> Unit, export: () -> Unit, rdsGroups: RdsGroupRate? = null,
                                back: (() -> Unit)? = null, openTools: (() -> Unit)? = null,
                                quality: TuningView? = null, signalLevel: Boolean = false) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.number("space.section").dp)) {
        ParkingBar("Диагностика") {
            if (back != null) Control("Назад", true, back, settings = true)
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            ParkingCard(Modifier.weight(1f).fillMaxHeight()) {
                ParkingPanelTitle(receiverName ?: "Связь с приёмником")
                ParkingNote(connectionTitle)
            }
            ParkingCard(Modifier.weight(1f).fillMaxHeight().testTag("diagnostics-version")) {
                ParkingPanelTitle("Версия приложения")
                ParkingNote(version)
            }
        }
        if (quality != null) ReceptionPanel(quality, signalLevel)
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
            ParkingPanelTitle("Журнал")
            ParkingNote("Журнал сохраняется в Download внутренней памяти.")
            ParkingNote("Скопируйте файл на SSD файловым менеджером.")
            when (exportState) {
                is ExportState.Exported -> ParkingNote(
                    "Журнал сохранён: ${exportState.path}, ${formatJournalSizeKb(exportState.sizeBytes)} КБ",
                )
                ExportState.Failed -> ParkingText("Не удалось записать Журнал")
                ExportState.Idle, ExportState.InProgress -> Unit
            }
        }
        val exportBusy = exportState == ExportState.InProgress
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Control(if (exportBusy) "Экспорт…" else "Экспорт Журнала", canExport && !exportBusy,
                export, Modifier.weight(1f), settings = true)
            SettingsSwitch("Режим разработчика", developerEnabled, canSetDeveloper,
                Modifier.weight(1f).testTag("developer-switch"), onChange = setDeveloper)
        }
        if (developerEnabled) ParkingNote("Поток кадров, счётчики звука и кнопки команд. В Эфире виден значок «РАЗРАБОТЧИК».")
        if (developerEnabled && openTools != null) {
            Control("Инструменты", true, openTools, Modifier.fillMaxWidth(), settings = true)
        }
    }
}

@Composable
private fun ReceptionPanel(tuning: TuningView, signalLevel: Boolean) {
    val khz = tuning.confirmed?.frequencyKhz
    val current by rememberUpdatedState(tuning.reception)
    // Show losses immediately, then sample fresh values at 1 Hz while this page is open.
    val shown = if (current != null) key(khz, signalLevel, current?.rawByte7 != null) {
        var sample by remember { mutableStateOf(current) }
        // A new SNR before the next tick must not uncover the previous value.
        if (current?.snrDb == null && sample?.snrDb != null) {
            SideEffect { sample = sample?.copy(snrDb = null) }
        }
        LaunchedEffect(Unit) {
            while (true) {
                // Keep the displayed window's deadline when another one arrives before the tick.
                val remaining = sample?.deadline?.let { (-it.elapsedNow()).inWholeMilliseconds }
                delay(remaining?.coerceIn(1L, 1_000L) ?: 1_000L)
                sample = current?.takeIf { it.deadline.hasNotPassedNow() }
            }
        }
        sample?.takeIf { it.deadline.hasNotPassedNow() }
    } else null
    ParkingCard(Modifier.fillMaxWidth()) {
        ParkingPanelTitle("Качество приёма")
        @Composable fun RowScope.Reading(label: String, value: String?) {
            Column(Modifier.weight(1f)) {
                ParkingNote(label)
                ParkingText(value ?: "Нет данных")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Reading("Частота", khz?.let { "${frequencyText(it)} МГц" })
            Reading(if (signalLevel) "Уровень сигнала" else "Качество", shown?.let { "${it.level} из 10" })
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (signalLevel) Reading("Исходное значение +7", shown?.rawByte7?.toString())
            else Reading("Отношение сигнал/шум (SNR)", shown?.snrDb?.takeIf { current?.snrDb != null }
                ?.let { String.format(Locale.forLanguageTag("ru"), "%.1f дБ", it) })
            Reading("Обновление", shown?.let { "${it.ageSeconds} с назад" })
        }
    }
}

private fun formatJournalSizeKb(sizeBytes: Long): String {
    val symbols = DecimalFormatSymbols(Locale.ROOT).apply {
        groupingSeparator = ' '
        decimalSeparator = ','
    }
    return DecimalFormat("#,##0.0", symbols).apply {
        roundingMode = RoundingMode.HALF_UP
    }.format(BigDecimal.valueOf(sizeBytes, 3))
}

internal val ReceiverView.connectionTitle: String
    get() {
        if (selected == null) return "Не выбран"
        return when (connection) {
            Connection.Disconnected -> "Нет связи"
            Connection.DeviceFound, Connection.Open -> "Подключается"
            Connection.PermissionPending -> "Нужно разрешение"
            Connection.Observing -> "Подключён"
        }
    }

@Composable
internal fun SettingsSwitch(label: String, checked: Boolean, enabled: Boolean, modifier: Modifier,
                            onChange: (Boolean) -> Unit) {
    val colors = LocalAppearanceColors.current
    val shape = RoundedCornerShape(8.dp)
    Row(modifier.fillMaxWidth().heightIn(min = tokenDp("size.settings.target"))
        .background(parkingInk(colors, "surface2"), shape)
        .border(1.dp, parkingInk(colors, "edge").copy(alpha = .52f), shape)
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .padding(horizontal = 15.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BasicText("$label: ${if (checked) "Вкл" else "Выкл"}", Modifier.weight(1f),
            style = designSettingsTextStyle("settingsBody", parkingInk(colors, if (enabled) "text" else "disabledText")))
        Canvas(Modifier.size(tokenDp("size.touch.min"))) {
            val inset = tokenDp("space.section").toPx()
            val radius = tokenDp("space.plateGap").toPx()
            drawRoundRect(parkingInk(colors, if (checked) "accent" else "edge"),
                topLeft = Offset(0f, inset), size = Size(size.width, size.height - inset * 2),
                cornerRadius = CornerRadius(inset))
            drawCircle(parkingInk(colors, if (checked) "onAccent" else "surface"), radius,
                center = Offset(if (checked) size.width - inset else inset, size.height / 2))
        }
    }
}
