package fm.heterodyne.app.qualitywizard

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fm.heterodyne.app.StationsApplication
import fm.heterodyne.ui.compose.RadioContent
import fm.heterodyne.ui.contract.Connection
import fm.heterodyne.ui.contract.PlaybackStatus
import fm.heterodyne.ui.contract.RadioUi
import fm.heterodyne.ui.contract.RadioUiState
import fm.heterodyne.ui.contract.ScreenMode
import fm.heterodyne.ui.contract.TuningPhase
import kotlinx.coroutines.delay

open class FmQualityApplication : StationsApplication() {
    internal val wizard by lazy { WizardController(this) }

    override fun radioScreenStopped() = wizard.hide()

    @Composable
    internal override fun RenderRadio(radio: RadioUi, onToolsClosed: () -> Unit) {
        val state by radio.state.collectAsState()
        val allowed = state.mode == ScreenMode.Parking && !state.moving
        LaunchedEffect(allowed) { if (!allowed) wizard.hide() }
        if (allowed && wizard.visible) {
            BackHandler { wizard.hide() }
            LaunchedEffect(wizard.measuring) {
                while (wizard.measuring) {
                    wizard.tick()
                    delay(100)
                }
            }
            WizardScreen(wizard, state)
        } else {
            Column(Modifier.fillMaxSize()) {
                if (allowed) Row(Modifier.fillMaxWidth().background(paper).padding(horizontal = 12.dp, vertical = 4.dp)) {
                    WizardButton("Мастер качества FM", onClick = wizard::show)
                }
                RadioContent(radio, Modifier.weight(1f), onToolsClosed)
            }
        }
    }
}

private val paper = Color(0xff171c23)
private val ink = Color(0xfff1f3f5)
private val secondary = Color(0xffc7d0d8)
private val border = Color(0xff8493a3)
private val selectedFill = Color(0xff24506e)
private val shape = RoundedCornerShape(8.dp)

@Composable
private fun WizardScreen(wizard: WizardController, radio: RadioUiState) {
    val session = wizard.session
    val selected = WizardReceiver.selected(radio.receiver.selected?.value)
    Column(Modifier.fillMaxSize().background(paper).padding(horizontal = 22.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            WizardButton("К радио", !wizard.busy || wizard.measuring, onClick = wizard::hide)
            if (session != null) WizardButton("Все сеансы", !wizard.busy, onClick = wizard::dashboard)
            WizardText(if (session == null) "Мастер качества FM" else "${session.stage.label} · ${session.receiver.label}", title = true)
        }
        val step = session?.next
        val pending = session?.pending
        val scrollKey = listOf(session?.id, step?.id, pending?.id, wizard.measuring)
        key(scrollKey) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                wizard.message?.let { WizardText(it) }
                when {
                    session == null -> Sessions(wizard, selected)
                    wizard.measuring && step != null -> RecordingStep(wizard, step, session.receiver)
                    pending != null -> key(pending.id) { Assessment(wizard, session, pending) }
                    step != null -> key(session.id, step.id) { PrepareStep(wizard, session, step, radio) }
                    else -> WizardText("Сценарий пройден. Пропущено наблюдений ${session.skipped.size}.")
                }
                if (session != null && !wizard.measuring) {
                    if (session.attempts.isNotEmpty()) WizardButton("Экспортировать ZIP в Download", !wizard.busy && (pending == null || pending.rating != null)) { wizard.export(session.id) }
                    if (pending == null) {
                        if (step == null) session.skipped.forEach { skipped ->
                            WizardButton("Вернуться · ${skipped.condition.label} · повтор ${skipped.repeat}", !wizard.busy) {
                                wizard.reopen(session.id, skipped)
                            }
                        }
                        if (selected == session.receiver) {
                            WizardButton("Новая серия по сценарию · ${otherStage(session.stage).label}", !wizard.busy) {
                                wizard.create(otherStage(session.stage), session.id)
                            }
                        }
                        if (step == null && session.receiver == WizardReceiver.Module) {
                            if (selected == WizardReceiver.Sdr) {
                                WizardButton("Повторить эту серию на SDR6 V4", !wizard.busy) {
                                    wizard.create(session.stage, session.id, paired = true)
                                }
                            } else WizardText("Сохраните ZIP, остановите приём Super Radio и вручную подключите SDR6 V4 к штатному USB. Выберите его и снова откройте эту серию.")
                        }
                    }
                }
            }
        }
    }
}

private fun otherStage(stage: Stage) = if (stage == Stage.City) Stage.Outskirts else Stage.City

@Composable
private fun Sessions(wizard: WizardController, selected: WizardReceiver?) {
    WizardText(if (selected == null) "Выберите Приёмник в разделе «Приём и звук»."
        else "Выбран ${selected.label}. На стоящем автомобиле включите звук на малой громкости и оставьте антенну подключённой.")
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Stage.entries.forEach { stage ->
            WizardButton("Начать · ${stage.label}", !wizard.busy && selected != null) { wizard.create(stage) }
        }
    }
    wizard.sessions.forEach { session ->
        WizardButton("Открыть · ${session.stage.label} · ${session.receiver.label} · ${session.created.take(19).replace('T', ' ')} UTC · ${session.statuses.size}/${session.steps.size} · ${session.id.take(8)}",
            !wizard.busy) { wizard.open(session.id) }
    }
}

@Composable
private fun PrepareStep(wizard: WizardController, session: WizardSession, step: MeasureStep, radio: RadioUiState) {
    val partner = session.pairedSteps[step.id]
    val saved = partner?.khz ?: session.frequencies[step.frequencyGroup]
    val fallback = when (step.condition) {
        Condition.Antenna, Condition.Dynamic -> session.frequencies[Condition.Strong.name]
        else -> null
    }
    var frequency by remember(saved) { mutableStateOf((saved ?: fallback)?.let(::formatFrequency).orEmpty()) }
    val previous = session.attempts.lastOrNull { it.stepId == step.id }
    var antenna by remember { mutableStateOf(partner?.antenna ?: previous?.antenna ?: step.antenna) }
    var note by remember { mutableStateOf(previous?.note.orEmpty()) }
    val target = parseFrequency(frequency)
    val source = radio.tuning.confirmed?.frequencyKhz
    val playing = radio.receiver.selected?.value == session.receiver.kind && radio.receiver.connection == Connection.Observing &&
        radio.tuning.targetKhz == null && radio.tuning.phase == TuningPhase.Idle &&
        radio.playback.status == PlaybackStatus.Playing && source != null
    val eligibleOrigin = target != null && source != target && source !in session.usedOrigins(step, target)
    val locked = partner != null || session.steps.any { it.frequencyGroup == step.frequencyGroup && session.statuses[it.id] == Decision.Next }
    WizardText("Шаг ${session.steps.indexOf(step) + 1} из ${session.steps.size} · ${step.condition.label} · повтор ${step.repeat}", title = true)
    WizardText(step.condition.instruction)
    WizardText("Настройте другую исходную частоту вручную, затем начните запись ${step.seconds} с выбранной частоты.")
    if (!playing) WizardText("Для записи выберите ${session.receiver.label}, включите звук в Эфире и дождитесь подтверждения частоты.")
    else WizardText("Подтверждённая частота ${formatFrequency(checkNotNull(source))} МГц.")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        WizardText("Частота цели, МГц")
        WizardField(frequency, { frequency = it.take(5) }, Modifier.width(110.dp),
            enabled = !wizard.busy && !locked, numeric = true, placeholder = "90,3")
        WizardButton("Сохранить частоту", !wizard.busy && !locked && target != null) {
            wizard.saveTarget(session.id, step, checkNotNull(target))
        }
        WizardButton("Прослушать цель", !wizard.busy && playing && target != null && source != target) {
            wizard.listen(session, checkNotNull(source), checkNotNull(target))
        }
    }
    if (!locked) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        nearbyKhz.forEach { hint ->
            WizardButton(formatFrequency(hint), !wizard.busy, selected = target == hint) { frequency = formatFrequency(hint) }
        }
    }
    val catalog = radio.stations.catalog
    if (!locked && catalog.isNotEmpty()) {
        val matches = if (target == null) emptyList() else catalog.filter { it.frequencyKhz == target }
        if (matches.isNotEmpty()) WizardText("Справочник · ${matches.joinToString { it.name }}")
        WizardText("Частоты Справочника", tint = secondary)
        catalog.take(6).chunked(3).forEach { group ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                group.forEach { station -> WizardButton("${formatFrequency(station.frequencyKhz)} · ${station.name}", !wizard.busy,
                    modifier = Modifier.weight(1f)) { frequency = formatFrequency(station.frequencyKhz) } }
            }
        }
    }
    if (playing && target != null) {
        val origins = session.usedOrigins(step, target)
        WizardText("Выберите исходную частоту", tint = secondary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            nearbyKhz.filter { it != target && it !in origins }.forEach { origin ->
                WizardButton("${formatFrequency(origin)} МГц", !wizard.busy && source != origin, selected = source == origin) {
                    wizard.listen(session, checkNotNull(source), origin)
                }
            }
        }
        if (!eligibleOrigin) WizardText("Выберите исходную частоту, отличную от цели и прошлых повторов.")
    }
    WizardText("Антенна · ${antenna.label}")
    if (partner != null) WizardText("Повторите сохранённые частоту и положение антенны серии Super Radio.")
    if (partner == null && step.condition !in listOf(Condition.Antenna, Condition.Dynamic)) {
        Antenna.entries.filter { it != Antenna.Moving }.chunked(3).forEach { group ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                group.forEach { option -> WizardButton(option.label, !wizard.busy, antenna == option) { antenna = option } }
            }
        }
    }
    WizardField(note, { note = it.take(400) }, Modifier.fillMaxWidth(), !wizard.busy, placeholder = "Положение и условия приёма")
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        WizardButton("Настроить и записать ${step.seconds} с", !wizard.busy && playing && eligibleOrigin &&
            (antenna != Antenna.Other || partner != null || note.isNotBlank())) {
            wizard.record(session, step, checkNotNull(source), checkNotNull(target), antenna, note)
        }
        WizardButton("Не удалось воспроизвести условие", !wizard.busy) { wizard.skip(session.id, step, antenna, note, target) }
    }
}

@Composable
private fun RecordingStep(wizard: WizardController, step: MeasureStep, receiver: WizardReceiver) {
    val id = wizard.activeRecordingId ?: return
    WizardText("${step.condition.label} · повтор ${step.repeat}", title = true)
    WizardText(wizard.recordingDescription)
    WizardText(step.condition.instruction)
    val millis = if (receiver == WizardReceiver.Module) wizard.moduleElapsedMillis else wizard.progressBytes * 1000 / (2 * IQ_RATE)
    WizardText(if (wizard.firstBlock) "Запись ${(millis / 1000).coerceAtMost(step.seconds.toLong())} из ${step.seconds} с" else "Ожидание подтверждения настройки…")
    Box(Modifier.fillMaxWidth().height(8.dp).background(Color(0xff354454), shape)) {
        Box(Modifier.fillMaxWidth((millis.toFloat() / (step.seconds * 1000)).coerceIn(0f, 1f))
            .fillMaxHeight().background(Color(0xff80caff), shape))
    }
    if (step.condition == Condition.Dynamic) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WizardButton("Звук ухудшился", wizard.firstBlock) { wizard.mark(id, "degraded") }
        WizardButton("Звук восстановился", wizard.firstBlock) { wizard.mark(id, "recovered") }
    }
    WizardButton("Прервать запись") { wizard.stopRecording(id) }
}

@Composable
private fun Assessment(wizard: WizardController, session: WizardSession, attempt: AttemptView) {
    val step = session.steps.first { it.id == attempt.stepId }
    WizardText("${step.condition.label} · повтор ${step.repeat}", title = true)
    WizardText("${attempt.targetKhz?.let(::formatFrequency) ?: "—"} МГц · ${attempt.antenna.label}")
    val rating = attempt.rating
    if (rating == null) {
        var quality by remember { mutableStateOf<Quality?>(null) }
        var presence by remember { mutableStateOf<Presence?>(null) }
        var basis by remember { mutableStateOf<Basis?>(null) }
        WizardText("Как звучал эфир?")
        Quality.entries.chunked(3).forEach { group ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                group.forEach { option -> WizardButton(option.label, !wizard.busy, selected = quality == option) {
                    quality = option
                    if (option == Quality.Unsure) { presence = Presence.UNKNOWN; basis = Basis.Uncertain }
                } }
            }
        }
        WizardText("Слышна ли полезная Станция?")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Presence.entries.forEach { option -> WizardButton(option.label, !wizard.busy, selected = presence == option) { presence = option } }
        }
        WizardText("На чём основан ответ?")
        Basis.entries.chunked(2).forEach { group ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                group.forEach { option -> WizardButton(option.label, !wizard.busy, selected = basis == option) { basis = option } }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WizardButton("Сохранить оценку", !wizard.busy && quality != null && presence != null && basis != null) {
                wizard.rate(session.id, attempt.id, Rating(checkNotNull(quality), checkNotNull(presence), checkNotNull(basis)))
            }
        }
        return
    }
    WizardText("Оценка сохранена · ${rating.quality.label} · ${rating.presence.label}")
    val explanation = when (attempt.boundary) {
        CaptureEnd.Complete -> "Запись завершена."
        CaptureEnd.UsbFailure -> "Запись прервана из-за сбоя USB. Проверьте подключение перед ручным повтором."
        CaptureEnd.SequenceGap -> "Запись остановлена перед пропуском блока IQ."
        CaptureEnd.QueueFull -> "Запись остановлена из-за переполнения очереди файловой записи."
        CaptureEnd.Retuned -> "Запись остановлена перед другой настройкой."
        CaptureEnd.TimedOut -> "Запись не набрала нужную длительность вовремя."
        CaptureEnd.StorageFailure -> "Запись прервана из-за ошибки файловой системы."
        CaptureEnd.ProcessInterrupted -> "Сохранён участок до завершения процесса приложения."
        else -> "Запись остановлена."
    }
    WizardText(explanation)
    if (session.receiver == WizardReceiver.Sdr) {
        if ((attempt.bytes ?: 0L) < step.bytes) WizardText("Недостаточная длительность. Сохранено ${attempt.bytes ?: 0L} байт CU8.")
        if ((attempt.railPairs ?: 0) > 0) WizardText("Пар на границе амплитуды CU8 — ${attempt.railPairs}. Повторите при возможности.")
    } else attempt.moduleReadout?.let { observed ->
        WizardText("Наблюдения на момент завершения записи")
        observed.name?.let { WizardText("Имя Super Radio (Не подтверждено) · $it") }
        observed.message?.let { WizardText("Сообщение Super Radio (Не подтверждено) · $it") }
        WizardText(when (observed.status) {
            "Present" -> "Поле +7 · ${observed.byte7} (без единиц)"
            "Stale" -> "Поле +7 · показание устарело"
            else -> "Поле +7 · нет данных"
        })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (attempt.boundary == CaptureEnd.Complete) WizardButton("Следующий шаг", !wizard.busy) {
            wizard.decide(session.id, attempt.id, Decision.Next)
        }
        WizardButton("Повторить измерение", !wizard.busy) { wizard.decide(session.id, attempt.id, Decision.Repeat) }
        WizardButton("Не удалось воспроизвести условие", !wizard.busy) { wizard.decide(session.id, attempt.id, Decision.Skip) }
    }
}

@Composable
private fun WizardText(text: String, title: Boolean = false, tint: Color = ink) {
    BasicText(text, style = TextStyle(color = tint, fontSize = if (title) 24.sp else 18.sp,
        fontWeight = if (title) FontWeight.SemiBold else FontWeight.Normal, lineHeight = 29.sp))
}

@Composable
private fun WizardButton(label: String, enabled: Boolean = true, selected: Boolean = false, modifier: Modifier = Modifier,
                         onClick: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).background(if (selected) selectedFill else paper, shape)
        .border(1.dp, if (enabled || selected) border else Color(0xff546170), shape)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center) {
        WizardText(label, tint = if (enabled || selected) ink else secondary)
    }
}

@Composable
private fun WizardField(value: String, change: (String) -> Unit, modifier: Modifier, enabled: Boolean,
                        numeric: Boolean = false, placeholder: String) {
    BasicTextField(value, change, modifier.heightIn(min = 48.dp).border(1.dp, border, shape), enabled = enabled,
        singleLine = true, textStyle = TextStyle(fontSize = 19.sp, color = ink), cursorBrush = SolidColor(ink),
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text),
        decorationBox = { field -> Box(Modifier.padding(10.dp), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) WizardText(placeholder, tint = secondary)
            field()
        } })
}
