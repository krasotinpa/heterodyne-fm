package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.HorizontalAlignmentLine
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

private val StationInputTop = HorizontalAlignmentLine(::minOf)
private val stationInput = Modifier.fillMaxWidth().layout { measurable, constraints ->
    val field = measurable.measure(constraints)
    layout(field.width, field.height, mapOf(StationInputTop to 0)) { field.placeRelative(0, 0) }
}

internal fun dragTargetIndex(from: Int, distance: Float, rowHeight: Float, count: Int): Int {
    require(count > 0 && from in 0 until count && rowHeight > 0)
    return (from + distance / rowHeight).roundToInt().coerceIn(0, count - 1)
}

@Composable
private fun SharedCatalog(update: CatalogUpdate.Shared, enabled: Set<Control>, send: (RadioAction) -> Unit) {
    fun close() = send(if (update is CatalogUpdate.ZipResult) RadioAction.DismissCatalogResult else RadioAction.ExitParking)
    BackHandler { close() }
    Column(Modifier.fillMaxSize().background(LocalAppearanceColors.current["bg"])
        .verticalScroll(rememberScrollState()).padding(tokenDp("space.window")),
        verticalArrangement = Arrangement.spacedBy(tokenDp("size.settings.gap"))) {
        ParkingHeading("Справочник из ZIP")
        when (update) {
            CatalogUpdate.CheckingZip -> ParkingText("Проверяем ZIP…")
            is CatalogUpdate.ZipReady -> {
                ParkingText("Установить Справочник от ${update.revision}?")
                ParkingNote("Подборки сохранятся. Устанавливайте ZIP только из доверенного источника.")
                Control("Установить", Control.ConfirmCatalog in enabled,
                    { send(RadioAction.ConfirmCatalog(update.requestId)) }, Modifier.fillMaxWidth(), settings = true)
            }
            CatalogUpdate.InstallingZip -> ParkingText("Устанавливаем Справочник…")
            is CatalogUpdate.ZipResult -> when (val result = update.outcome) {
                CatalogUpdate.NoUpdate -> ParkingText("Ревизия ZIP не новее текущей. Поделитесь более свежим ZIP.")
                CatalogUpdate.AppUpdateRequired -> ParkingText("ZIP содержит новую территорию. Обновите приложение и снова поделитесь ZIP.")
                CatalogUpdate.Failed -> ParkingText("Не удалось проверить ZIP. Снова поделитесь файлом.")
                CatalogUpdate.ZipFailure.Read -> ParkingText("Не удалось открыть ZIP. Выберите доступный файл и снова поделитесь им.")
                CatalogUpdate.ZipFailure.TooLarge -> ParkingText("Файл ZIP слишком большой. Скачайте ZIP меньшего размера и снова поделитесь им.")
                CatalogUpdate.ZipFailure.Incompatible -> ParkingText("ZIP не прошёл проверку. Скачайте совместимый ZIP и снова поделитесь им.")
                CatalogUpdate.ZipFailure.Install -> ParkingText("Не удалось установить Справочник. Снова поделитесь ZIP и повторите установку.")
                is CatalogUpdate.Updated -> ParkingText("Справочник обновлён: Ревизия ${result.revision}")
            }
        }
        Control(if (update is CatalogUpdate.ZipResult || update == CatalogUpdate.InstallingZip) "Закрыть" else "Отмена",
            Control.ExitParking in enabled, ::close, Modifier.fillMaxWidth(), settings = true)
    }
}

@Composable
private fun ParkingRow(formOpen: Boolean, content: @Composable RowScope.(Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(LocalAppearanceColors.current["bg"])) {
        // adjustResize leaves as little as 192 dp above the landscape keyboard.
        val compact = formOpen && maxHeight < 300.dp
        Row(Modifier.fillMaxSize()) { content(compact) }
    }
}

@Composable
internal fun ParkingScreen(state: RadioUiState, onToolsClosed: () -> Unit = {}, send: (RadioAction) -> Unit) {
    if (state.mode != ScreenMode.Parking) return
    val screen = state.stations
    val update = screen.catalogUpdate
    if (update is CatalogUpdate.Shared) {
        SharedCatalog(update, state.enabled, send)
        return
    }
    val settings = state.settings
    val diagnostics = state.diagnostics
    val receiver = state.receiver
    val canEdit = Control.Edit in state.enabled
    val canSet = Control.ChangeSetting in state.enabled
    val regionId = screen.activeRegionId
    val active = screen.selections.firstOrNull { it.name == screen.activeSelectionName }
    val confirmed = state.tuning.confirmed
    fun clearIssue() { if (canEdit) send(RadioAction.Edit(SelectionEdit.ClearIssue)) }
    fun edit(change: SelectionEdit) = send(RadioAction.Edit(change))
    fun setting(change: SettingChange) = send(RadioAction.ChangeSetting(change))
    fun back() = send(RadioAction.ExitParking)
    // Each admission starts at home, even when a previous Activity saved a nested page.
    var page by remember { mutableStateOf("Меню стоянки") }
    fun navigate(destination: String) {
        if (page == "Подборки" && destination != page) clearIssue()
        page = destination
    }
    var regionsOpen by remember { mutableStateOf(false) }
    val settingsScroll = remember(page) { androidx.compose.foundation.ScrollState(0) }
    if (regionsOpen) {
        val backLabel = if (page == "Настройки") "← Настройки" else "Назад"
        RegionPicker(screen, state.enabled, backLabel, send) { regionsOpen = false }
        return
    }
    val toolsAvailable = diagnostics.developerEnabled
    LaunchedEffect(toolsAvailable) {
        if (!toolsAvailable && page == "Режим разработчика") page = "Диагностика"
    }
    val goBack = { if (page == "Меню стоянки") back() else navigate("Меню стоянки") }
    BackHandler { goBack() }
    val colors = LocalAppearanceColors.current
    var editing by remember(page, regionId) { mutableStateOf(active?.name) }
    val selection = screen.selections.firstOrNull { it.name == editing } ?: active
    var formOpen by remember(page, regionId, selection?.name) { mutableStateOf(false) }
    ParkingRow(formOpen) { compact ->
        if (!compact) Column(Modifier.width(DesignTokens.number("size.parkMenu.width").dp).fillMaxHeight()
            .testTag("parking-menu").background(colors["surface"])
            .padding(DesignTokens.number("space.window").dp)) {
            Control("← Эфир", Control.ExitParking in state.enabled, ::back, Modifier.fillMaxWidth()
                .height(DesignTokens.number("size.parkMenu.back").dp), selected = true, settings = true)
            ParkingMenuItem("Стоянка", page == "Меню стоянки") { navigate("Меню стоянки") }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                val destinations = listOf("Подборки", "Настройки", "Диагностика", "О приложении") +
                    if (toolsAvailable) listOf("Режим разработчика") else emptyList()
                destinations.forEach { destination ->
                    ParkingMenuItem(destination, page == destination) { navigate(destination) }
                }
            }
            ParkingNote("Приёмник: ${receiver.connectionTitle}")
        }
        Column(Modifier.weight(1f).fillMaxHeight().padding(
            horizontal = if (compact) 12.dp else tokenDp("space.parkContent.1"),
            vertical = if (compact) 2.dp else tokenDp("space.parkContent.0")),
            verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else tokenDp("space.section"))) {
            if (!compact) screen.dataIssue?.let { ParkingText(it.text()) }
            when (screen.editIssue) {
                EditIssue.LastSelection -> ParkingText("Нельзя удалить последнюю Подборку")
                EditIssue.NotFound -> ParkingText("Данные изменились. Проверьте Подборку и Станцию")
                else -> Unit
            }
            when (page) {
                "Меню стоянки" -> ParkingHome(state, { regionsOpen = true }, ::navigate)
                "Справочник" -> Column(Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(tokenDp("size.settings.gap"))) {
                    CatalogSettings(state, send)
                }
                "Диагностика" -> DiagnosticsScreen(state, send)
                "Режим разработчика" -> if (toolsAvailable) {
                    DisposableEffect(onToolsClosed) { onDispose(onToolsClosed) }
                    DeveloperToolsScreen(diagnostics, state.enabled, send)
                }
                "Настройки" -> CompositionLocalProvider(LocalLargeSettingsTypography provides true) {
                    val gap = tokenDp("size.settings.gap")
                    Column(Modifier.fillMaxWidth().weight(1f)
                        .verticalScroll(settingsScroll), verticalArrangement = Arrangement.spacedBy(gap)) {
                        if (receiver.availableProfiles.size > 1) ReceiverSetting(receiver, canSet, ::setting)
                        SettingsGroup("Запуск", first = receiver.availableProfiles.size <= 1)
                        SettingsSwitch("Играть последнюю Станцию при запуске", settings.autostart, canSet,
                            Modifier.testTag("autostart-switch")) { setting(SettingChange.Autostart(it)) }
                        val selectedReceiver = receiver.availableProfiles.firstOrNull { it.id == receiver.selected }
                        ParkingNote(when {
                            !settings.autostart -> "Запускайте радио вручную"
                            selectedReceiver == null -> "Выберите Приёмник для автозапуска."
                            selectedReceiver.binding != null ->
                                "Последняя Станция возобновится после прошлого прослушивания при доступном аудиофокусе. " +
                                    "Для SDR6 снова откройте приложение при действующей привязке и разрешении USB. " +
                                    "Подтверждение привязки само по себе звук не включает."
                            else -> "Последняя Станция возобновится после прошлого прослушивания при открытии приложения " +
                                "или возврате Модуля при доступном аудиофокусе."
                        })
                        if (settings.transitionSignal != null || settings.seekLimitSeconds != null) {
                            SettingsGroup("Поиск и Переход")
                            if (settings.transitionSignal != null) {
                                ParkingText("Сигнал Перехода")
                                SettingsOptions(SignalChoice.entries, { it.title }, { it == settings.transitionSignal },
                                    { setting(SettingChange.TransitionSignal(it)) }, columns = 2, enabled = canSet)
                                ParkingNote("Выключено — без эффекта")
                                ParkingNote("Тишина — временно убрать звук")
                            }
                            if (settings.seekLimitSeconds != null) {
                                ParkingText("Предел Поиска")
                                val seconds = settings.seekLimitSeconds
                                var expanded by remember(canSet) { mutableStateOf(false) }
                                Control("$seconds с", canSet, { expanded = !expanded },
                                    Modifier.fillMaxWidth().testTag("seek-limit").semantics {
                                        stateDescription = if (expanded) "Список открыт" else "Список закрыт"
                                    }, settings = true) { color ->
                                    BasicText("$seconds с", style = designSettingsTextStyle("settingsGroup", color))
                                }
                                if (expanded) {
                                    val columns = DesignTokens.number("size.settings.seekLimitColumns").toInt()
                                    (10..60 step 5).chunked(columns).forEach { row ->
                                        SettingsOptions(row, { "$it с" }, { it == seconds }, {
                                            expanded = false
                                            setting(SettingChange.SeekLimit(it))
                                        }, enabled = canSet, columns = columns)
                                    }
                                }
                            }
                        }
                        if (Feature.Rds in receiver.features) {
                            SettingsGroup("Эфирное имя (PS)")
                            SettingsOptions(PsDisplay.entries, { when (it) {
                                PsDisplay.Hidden -> "Скрывать"
                                PsDisplay.WhenDifferent -> "При отличии"
                                PsDisplay.Always -> "Всегда"
                            } }, { it == settings.psDisplay }, { setting(SettingChange.Ps(it)) }, enabled = canSet)
                        }
                        SettingsGroup("Вид")
                        SettingsRow("Тема") {
                            SettingsOptions(ThemeChoice.entries, { it.title }, { it == settings.theme }, { setting(SettingChange.Theme(it)) }, enabled = canSet)
                        }
                        SettingsRow("Палитра") {
                            SettingsOptions(Palette.entries, { it.title }, { it == settings.palette }, { setting(SettingChange.PaletteChoice(it)) }, columns = 2, enabled = canSet)
                        }
                        SettingsRow("Отметка на шкале") {
                            BoxWithConstraints(Modifier.fillMaxWidth()) {
                                val gap = tokenDp("size.settings.gap")
                                val markers = ScaleMarker.entries
                                val minWidth = with(LocalDensity.current) {
                                    val available = constraints.maxWidth - gap.roundToPx() * (markers.size - 1)
                                    (available / markers.size).coerceAtLeast(0).toDp()
                                }
                                Row(Modifier.testTag("scale-marker-options").horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(gap)) {
                                    markers.forEach { marker ->
                                        Control(marker.title, canSet, { setting(SettingChange.Marker(marker)) },
                                            Modifier.widthIn(min = minWidth),
                                            selected = marker == settings.scaleMarker, settings = true)
                                    }
                                }
                            }
                            ParkingNote("Образец · ${settings.palette.title} · ${settings.scaleMarker.title}")
                            BandScale(emptyList(), emptyList(), TuningView(
                                confirmed = StationView(97700, null), targetKhz = null, saved = null,
                                phase = TuningPhase.Idle, pause = null, wheelSeekHintSeconds = null),
                                modifier = Modifier.clearAndSetSemantics {}, marker = settings.scaleMarker)
                        }
                        SettingsRow("Кнопка «Стоянка»") {
                            ParkingText("Подпись")
                            SettingsOptions(listOf(true, false), { if (it) "Вкл" else "Выкл" },
                                { it == settings.parkShowLabel }, { setting(SettingChange.ParkLabel(it)) }, enabled = canSet)
                        }
                        SettingsRow("Размер пиктограммы") {
                            SettingsOptions(listOf(false, true), { if (it) "Крупный" else "Обычный" },
                                { it == settings.parkLargeIcon }, { setting(SettingChange.ParkIcon(it)) }, enabled = canSet)
                        }
                        GpsLockSetting(settings.gpsLock, canSet) { setting(SettingChange.GpsLock(it)) }
                        CatalogSettings(state, send)
                        SettingsGroup("Регион")
                        Control("Регион: ${screen.regionIndex.byId[regionId]?.markedName ?: "Выбрать город"} ›", true, { regionsOpen = true },
                            Modifier.fillMaxWidth().testTag("region-button"), settings = true)
                    }
                }
                "Подборки" -> if (regionId != null && active != null && selection != null) {
                    val ref = SelectionRef(regionId, selection.name)
                    var naming by remember(regionId, canEdit) { mutableStateOf<NameAction?>(null) }
                    naming?.let { action ->
                        SelectionNameForm(action, screen, ::clearIssue, ::edit) { saved ->
                            if (saved != null) editing = saved
                            naming = null
                        }
                        return@Column
                    }
                    var removal by remember(ref, screen.selections, canEdit) { mutableStateOf<Removal?>(null) }
                    removal?.let { pending ->
                        ConfirmRemoval(selection, pending, { removal = null }) {
                            removal = null
                            edit(when (pending) {
                                Removal.Selection -> SelectionEdit.Delete(ref)
                                is Removal.Station -> SelectionEdit.Remove(ref, pending.entry.frequencyKhz)
                            })
                        }
                        return@Column
                    }
                    var stationFrequency by rememberSaveable(regionId, selection.name) { mutableStateOf<Int?>(null) }
                    var sourceId by rememberSaveable(regionId, selection.name) { mutableStateOf<String?>(null) }
                    var stationName by rememberSaveable(regionId, selection.name) { mutableStateOf("") }
                    var frequencyText by rememberSaveable(regionId, selection.name) { mutableStateOf("") }
                    var targetSelection by rememberSaveable(regionId, selection.name) { mutableStateOf(selection.name) }
                    var localNameError by remember(regionId, selection.name) { mutableStateOf<String?>(null) }
                    var localFrequencyError by remember(regionId, selection.name) { mutableStateOf<String?>(null) }
                    val entryList = rememberLazyListState()
                    var submittedFrequency by remember(ref) { mutableStateOf<Int?>(null) }
                    val targetEntries = screen.selections.firstOrNull { it.name == targetSelection }?.entries
                    var previousTargetEntries by remember(regionId, targetSelection) {
                        mutableStateOf(targetEntries)
                    }
                    LaunchedEffect(targetSelection, targetEntries) {
                        if (formOpen && previousTargetEntries != targetEntries) {
                            formOpen = false
                            if (targetEntries != null) {
                                editing = targetSelection
                                val index = targetEntries.indexOfFirst { it.frequencyKhz == submittedFrequency }
                                if (index >= 0) entryList.requestScrollToItem(index)
                            }
                        }
                        previousTargetEntries = targetEntries
                    }
                    if (!formOpen) {
                        val tabs = rememberLazyListState()
                        LaunchedEffect(ref) { tabs.scrollToItem(screen.selections.indexOf(selection)) }
                        val gap = Arrangement.spacedBy(tokenDp("space.plateGap"))
                        Row(horizontalArrangement = gap) {
                            LazyRow(Modifier.weight(1f, fill = false), state = tabs, horizontalArrangement = gap) {
                                items(screen.selections, key = { it.name }) { option ->
                                    Control(option.name, true, {
                                        if (selection.name != option.name) {
                                            clearIssue()
                                            entryList.requestScrollToItem(0)
                                            editing = option.name
                                        }
                                    }, selected = selection.name == option.name, settings = true)
                                }
                            }
                            Control("Сделать активной", Control.ActivateSelection in state.enabled && selection.name != active.name,
                                { send(RadioAction.ActivateSelection(regionId, selection.name)) }, settings = true)
                        }
                        Row(horizontalArrangement = gap) {
                            Control("Создать", canEdit, { clearIssue(); naming = NameAction.Create(regionId) }, settings = true)
                            Spacer(Modifier.weight(1f))
                            Control("Переименовать", canEdit, { clearIssue(); naming = NameAction.Rename(ref) }, settings = true)
                            Control("Удалить Подборку", canEdit && screen.selections.size > 1, { removal = Removal.Selection }, settings = true)
                        }
                    }
                    fun openForm(entry: StationView?, target: String, edit: Boolean, catalogId: String? = null) {
                        clearIssue()
                        localNameError = null; localFrequencyError = null
                        sourceId = catalogId
                        stationFrequency = if (edit || catalogId != null) entry?.frequencyKhz else null
                        stationName = if (edit || catalogId != null) entry?.name.orEmpty() else ""
                        frequencyText = entry?.let { formatStationFrequency(it.frequencyKhz) }.orEmpty()
                        submittedFrequency = null
                        targetSelection = target
                        formOpen = true
                    }
                    if (!formOpen) Row(horizontalArrangement = Arrangement.spacedBy(tokenDp("space.plateGap"))) {
                        Control("Добавить Станцию", canEdit, { openForm(null, selection.name, false) }, settings = true)
                        Control("Сохранить текущую частоту", canEdit && confirmed != null, {
                            confirmed?.let { openForm(it, active.name, false) }
                        }, settings = true)
                    }
                    if (formOpen) {
                        BackHandler { formOpen = false; clearIssue() }
                        Row(horizontalArrangement = Arrangement.spacedBy(tokenDp("space.plateGap"))) {
                            ParkingHeading("Сохранить в «$targetSelection»",
                                Modifier.weight(1f).horizontalScroll(rememberScrollState()))
                            if (compact) screen.dataIssue?.let { ParkingNote(it.text(), colors["danger"]) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.number("space.plateGap").dp)) {
                            val inputPadding = if (compact) 8.dp else tokenDp("space.section")
                            val fieldColumn = Modifier.weight(1f).alignBy(StationInputTop)
                            val button = Modifier.alignBy { 0 }.widthIn(max = tokenDp("size.setSwitcher.widthLarge"))
                            Column(fieldColumn) {
                                ParkingText("Имя Станции")
                                BasicTextField(stationName, {
                                    stationName = it; localNameError = null; clearIssue()
                                }, stationInput.testTag("station-name").background(colors["surface2"])
                                    .padding(inputPadding),
                                    cursorBrush = SolidColor(colors["text"]),
                                    textStyle = designTextStyle("settingsBody", colors["text"]), singleLine = true)
                                (localNameError ?: screen.editIssue.nameMessage(formOpen))?.let { ParkingNote(it, colors["danger"]) }
                            }
                            Column(fieldColumn) {
                                ParkingText("Частота, МГц")
                                BasicTextField(frequencyText, {
                                    frequencyText = it; localFrequencyError = null; clearIssue()
                                }, stationInput.testTag("station-frequency").background(colors["surface2"])
                                    .padding(inputPadding), enabled = stationFrequency == null,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                                    cursorBrush = SolidColor(colors["text"]),
                                    textStyle = designTextStyle("settingsBody", colors["text"]), singleLine = true)
                                val error = localFrequencyError ?: screen.editIssue.frequencyMessage()
                                if (error != null) ParkingNote(error, colors["danger"])
                                else if (stationFrequency == null) ParkingNote("87,5–108,0 МГц · шаг 0,1 · точка или запятая")
                            }
                            Control("Сохранить Станцию", canEdit && targetEntries != null, {
                                val trimmed = stationName.trim()
                                val frequency = stationFrequency ?: parseStationFrequency(frequencyText)
                                localNameError = if (trimmed.isEmpty() || trimmed.length > 32)
                                    "Введите имя Станции: от 1 до 32 символов" else null
                                localFrequencyError = if (frequency == null)
                                    "Введите FM-частоту 87,5–108,0 МГц с шагом 0,1" else null
                                if (localNameError == null && frequency != null) {
                                    submittedFrequency = frequency
                                    val target = SelectionRef(regionId, targetSelection)
                                    if (stationFrequency != null && sourceId == null) edit(SelectionEdit.EditName(target, frequency, trimmed))
                                    else edit(SelectionEdit.Add(target, StationView(frequency, trimmed), sourceId))
                                }
                            }, button, settings = true) { color ->
                                Column {
                                    ParkingText("Сохранить Станцию", color)
                                    BasicText("в «$targetSelection»", style = designTextStyle("settingsNote", color),
                                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                }
                            }
                            Control("Отмена", true, { formOpen = false; clearIssue() }, button, settings = true)
                        }
                    } else screen.editIssue.frequencyMessage()?.let { ParkingText(it, colors["danger"]) }
                    if (formOpen) return@Column
                    ParkingNote("Активная Подборка: ${active.name}. Редактируется: ${selection.name}. Для порядка удерживайте Станцию и перетащите её.",
                        modifier = Modifier.heightIn(max = tokenDp("size.settings.target")).verticalScroll(rememberScrollState())
                            .padding(vertical = 2.dp))
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(DesignTokens.number("space.window").dp)) {
                        Column(Modifier.weight(1f)) {
                            ParkingHeading("Справочник →")
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(DesignTokens.number("space.plateGap").dp)) {
                                items(screen.catalog, key = { it.id }) { station ->
                                    Row(Modifier.fillMaxWidth().height(DesignTokens.number("size.editorRow.height").dp)
                                        .background(colors["surface2"]), verticalAlignment = Alignment.CenterVertically) {
                                        StationLabel(station.name, station.frequencyKhz)
                                        EditorIcon("+", "Добавить ${station.name}", canEdit) {
                                            val copy = StationView(station.frequencyKhz, station.name)
                                            if (station.name.trim().length > 32) openForm(copy, selection.name, false, station.id)
                                            else edit(SelectionEdit.Add(ref, copy, station.id))
                                        }
                                    }
                                }
                            }
                        }
                        var dragging by remember(selection) { mutableStateOf<Int?>(null) }
                        var distance by remember(selection) { mutableFloatStateOf(0f) }
                        val stride = with(LocalDensity.current) { DesignTokens.number("size.editorRow.stride").dp.toPx() }
                        val target = dragging?.let { dragTargetIndex(it, distance, stride, selection.entries.size) }
                        Column(Modifier.weight(1f).then(if (dragging != null)
                            Modifier.border(DesignTokens.number("line.stroke").dp, colors["accent"]) else Modifier)) {
                            ParkingHeading("Подборка: ${selection.name}", Modifier.horizontalScroll(rememberScrollState()))
                            LazyColumn(state = entryList, verticalArrangement = Arrangement.spacedBy(DesignTokens.number("space.plateGap").dp)) {
                                itemsIndexed(selection.entries, key = { _, entry -> "${entry.frequencyKhz}" }) { index, entry ->
                                    val active = dragging == index
                                    Box(Modifier.fillMaxWidth().height(DesignTokens.number("size.editorRow.height").dp)
                                        .zIndex(if (active) 1f else 0f)) {
                                        if (active) Box(Modifier.matchParentSize().drawBehind {
                                            drawRoundRect(colors["edge"], style = Stroke(
                                                DesignTokens.number("line.stroke").dp.toPx(),
                                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(DesignTokens.number("space.plateGap").dp.toPx(), DesignTokens.number("space.plateGap").dp.toPx()))))
                                        })
                                        Row(Modifier.fillMaxSize().testTag("station:${entry.frequencyKhz}")
                                            .graphicsLayer {
                                                if (active) {
                                                    translationY = distance
                                                    scaleX = DesignTokens.number("state.drag.scale")
                                                    scaleY = scaleX
                                                    rotationZ = DesignTokens.number("state.drag.rotateDeg")
                                                    shadowElevation = DesignTokens.number("shadow.drag.blur").dp.toPx()
                                                    ambientShadowColor = colors["shadow"]
                                                    spotShadowColor = colors["shadow"]
                                                }
                                            }
                                            .background(colors["surface2"], RoundedCornerShape(DesignTokens.number("radius.m").dp))
                                            .then(if (active) Modifier.border(DesignTokens.number("line.stroke").dp,
                                                colors["accent"], RoundedCornerShape(DesignTokens.number("radius.m").dp)) else Modifier)
                                            .clickable(enabled = canEdit) { openForm(entry, selection.name, true) }
                                            .pointerInput(selection, index, canEdit) {
                                                if (!canEdit) return@pointerInput
                                                detectDragGesturesAfterLongPress(
                                                    onDragStart = { distance = 0f; dragging = index },
                                                    onDragCancel = { distance = 0f; dragging = null },
                                                    onDragEnd = {
                                                        val to = dragTargetIndex(index, distance, stride, selection.entries.size)
                                                        if (to != index) edit(SelectionEdit.Move(ref, entry.frequencyKhz, to))
                                                        distance = 0f; dragging = null
                                                    },
                                                    onDrag = { change, amount -> change.consume(); distance += amount.y },
                                                )
                                            }, verticalAlignment = Alignment.CenterVertically) {
                                            StationLabel(entry.name ?: "Без имени", entry.frequencyKhz)
                                            EditorIcon("×", "Удалить Станцию ${entry.name ?: entry.frequencyKhz}", canEdit) {
                                                removal = Removal.Station(entry)
                                            }
                                        }
                                        if (target == index) {
                                            val after = index > (dragging ?: index)
                                            Box(Modifier.align(if (after) Alignment.BottomCenter else Alignment.TopCenter)
                                                .fillMaxWidth().height((DesignTokens.number("line.drop") * 5).dp)
                                                .background(colors["accentSoft"])) {
                                                Box(Modifier.align(if (after) Alignment.BottomCenter else Alignment.TopCenter)
                                                    .fillMaxWidth().height(DesignTokens.number("line.drop").dp)
                                                    .background(colors["accent"])
                                                    .testTag("insertion-${if (after) "after" else "before"}:$index"))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    ParkingHeading("Выберите город для Подборок")
                    ParkingText(if (screen.loaded) "Город не выбран" else "Загрузка Справочника…")
                    Control("Выбрать город", screen.loaded, { regionsOpen = true }, Modifier.fillMaxWidth(), settings = true)
                }
                "О приложении" -> AboutScreen(diagnostics.buildVersion, screen.catalogSource)
            }
        }
    }
}

private sealed interface Removal {
    data object Selection : Removal
    data class Station(val entry: StationView) : Removal
}

@Composable
private fun ConfirmRemoval(selection: SelectionView, pending: Removal, cancel: () -> Unit, confirm: () -> Unit) {
    BackHandler(onBack = cancel)
    val message = when (pending) {
        Removal.Selection -> "Удалить подборку «${selection.name}»? Станций: ${selection.entries.size}"
        is Removal.Station -> "Удалить «${pending.entry.name ?: "Без имени"}» " +
            "(${formatStationFrequency(pending.entry.frequencyKhz)} МГц) из «${selection.name}»?"
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(tokenDp("size.settings.gap"))) {
        ParkingHeading(message)
        Control(if (pending is Removal.Station) "Отменить удаление" else "Отмена", true, cancel,
            Modifier.fillMaxWidth(), settings = true)
        Control("Подтвердить удаление", true, confirm, Modifier.fillMaxWidth(), settings = true)
    }
}

private sealed interface NameAction {
    data class Create(val regionId: String) : NameAction
    data class Rename(val ref: SelectionRef) : NameAction
}

@Composable
private fun SelectionNameForm(action: NameAction, screen: StationsView, clearIssue: () -> Unit,
                              edit: (SelectionEdit) -> Unit, close: (String?) -> Unit) {
    val old = (action as? NameAction.Rename)?.ref?.name
    var name by remember { mutableStateOf(old.orEmpty()) }
    var requested by remember { mutableStateOf<String?>(null) }
    val colors = LocalAppearanceColors.current
    val waiting = requested != null && screen.editIssue == null && screen.dataIssue != DataIssue.SaveFailed
    fun cancel() { clearIssue(); close(null) }

    // Dispatch only queues the edit. Follow a new name once storage publishes it.
    LaunchedEffect(screen.selections, requested) {
        requested?.let { target ->
            if (screen.selections.any { it.name == target } && screen.selections.none { it.name == old }) close(target)
        }
    }
    BackHandler { if (!waiting) cancel() }
    Column(Modifier.background(colors["surface"], RoundedCornerShape(16.dp))
        .verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(tokenDp("size.settings.gap"))) {
        ParkingHeading(if (old == null) "Новая подборка" else "Переименовать «$old»")
        ParkingText("Название")
        BasicTextField(name, { name = it; requested = null; clearIssue() },
            Modifier.fillMaxWidth().testTag("selection-name").heightIn(min = tokenDp("size.settings.target"))
                .background(colors["surface2"]).padding(tokenDp("space.section")),
            textStyle = designTextStyle("settingsBody", colors["text"]), enabled = !waiting, singleLine = true)
        screen.editIssue.nameMessage(false)?.let { ParkingText(it, colors["danger"]) }
        Control(if (old == null) "Создать подборку" else "Сохранить имя", !waiting && name != old, {
            requested = name.takeUnless { candidate -> screen.selections.any { it.name == candidate } }
            edit(when (action) {
                is NameAction.Create -> SelectionEdit.Create(SelectionRef(action.regionId, name))
                is NameAction.Rename -> SelectionEdit.Rename(action.ref, name)
            })
        }, Modifier.fillMaxWidth(), settings = true)
        Control("Отмена", !waiting, ::cancel, Modifier.fillMaxWidth(), settings = true)
    }
}

@Composable
private fun ParkingHome(state: RadioUiState, openCity: () -> Unit, navigate: (String) -> Unit) {
    val stations = state.stations
    val city = stations.regionIndex.byId[stations.activeRegionId]
    val receiver = state.receiver.availableProfiles.firstOrNull { it.id == state.receiver.selected }
    val gap = tokenDp("size.settings.gap")
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap)) {
        ParkingHeading("Настраивайте только на стоянке")
        ParkingNote(if (state.settings.gpsLock) "Блокировка по GPS включена" else "Блокировка по GPS выключена")
        if (!state.gpsAvailable) ParkingNote("Нет данных GPS")
        else if (state.moving) ParkingNote("GPS указывает на движение")
        if (!state.settings.gpsLock) ParkingNote("Доступ к настройкам открыт и в движении")
        else if (!state.gpsAvailable) ParkingNote("При отсутствии данных возможен доступ в движении")
        ParkingHeading("Город и станции")
        Row(horizontalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.height(IntrinsicSize.Min)) {
            Shortcut("Выбрать город", when {
                !stations.loaded -> "Загрузка Справочника…"
                city == null -> "Город не выбран"
                else -> city.markedName
            }, stations.loaded, openCity)
            Shortcut("Мои подборки", stations.activeSelectionName ?: "Выберите город") { navigate("Подборки") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.height(IntrinsicSize.Min)) {
            val receiverTitle = if (state.receiver.availableProfiles.size > 1) "Приёмник" else "Настройки радио"
            Shortcut(receiverTitle, receiver?.displayName ?: "Не выбран") { navigate("Настройки") }
            Shortcut("Справочник", stations.catalogRevision?.let { "Ревизия $it" } ?: "Управление") { navigate("Справочник") }
        }
    }
}

@Composable
private fun RowScope.Shortcut(title: String, detail: String, enabled: Boolean = true, click: () -> Unit) {
    Control(title, enabled, click, Modifier.weight(1f).fillMaxHeight(), settings = true) { color ->
        Column(Modifier.fillMaxWidth().padding(tokenDp("space.section"))) {
            ParkingText(title, color)
            BasicText(detail, style = designTextStyle("settingsNote", color),
                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun CatalogSettings(state: RadioUiState, send: (RadioAction) -> Unit) {
    val screen = state.stations
    val update = screen.catalogUpdate
    SettingsGroup("Справочник")
    screen.catalogRevision?.let { ParkingNote("Ревизия $it") }
    val canUpdate = Control.UpdateCatalog in state.enabled && update != CatalogUpdate.InProgress
    Control(if (update == CatalogUpdate.InProgress) "Обновление Справочника…" else "Обновить Справочник",
        canUpdate, { send(RadioAction.UpdateCatalog) }, Modifier.fillMaxWidth(), settings = true)
    Control("Вернуть встроенный Справочник", canUpdate,
        { send(RadioAction.RestoreCatalog) }, Modifier.fillMaxWidth(), settings = true)
    when (update) {
        CatalogUpdate.NoUpdate -> ParkingNote("Нет обновлений")
        CatalogUpdate.AppUpdateRequired -> ParkingText("Для новой территории обновите приложение")
        CatalogUpdate.Failed -> ParkingText("Не удалось обновить Справочник")
        is CatalogUpdate.Updated -> ParkingNote("Справочник обновлён: Ревизия ${update.revision}")
        else -> Unit
    }
}

@Composable
private fun SettingsRow(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(tokenDp("size.settings.gap"))) {
        ParkingText(label)
        content()
    }
}

@Composable
private fun SettingsGroup(text: String, first: Boolean = false) {
    val colors = LocalAppearanceColors.current
    Column(Modifier.fillMaxWidth()) {
        if (!first) Box(Modifier.fillMaxWidth().height(tokenDp("line.edge")).background(colors["edge"]))
        Spacer(Modifier.height(tokenDp("size.settings.groupTop")))
        ParkingHeading(text)
    }
}

@Composable
private fun <T> SettingsOptions(options: List<T>, title: (T) -> String, selected: (T) -> Boolean,
                                select: (T) -> Unit, columns: Int = options.size,
                                enabled: Boolean) {
    val gap = tokenDp("size.settings.gap")
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        options.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                row.forEach { option ->
                    Control(title(option), enabled, { select(option) }, Modifier.weight(1f),
                        selected = selected(option), settings = true)
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

internal fun formatStationFrequency(frequencyKhz: Int): String {
    val fraction = if (frequencyKhz % 100 == 0) (frequencyKhz % 1000 / 100).toString()
        else (frequencyKhz % 1000).toString().padStart(3, '0')
    return "${frequencyKhz / 1000},$fraction"
}

private fun parseStationFrequency(text: String): Int? {
    val normalized = text.trim().replace(',', '.')
    if (!normalized.matches(Regex("[0-9]{2,3}(\\.[0-9]{1,3})?"))) return null
    val khz = try { normalized.toBigDecimal().movePointRight(3).intValueExact() }
        catch (_: ArithmeticException) { return null }
    return khz.takeIf { it in 87500..108000 && it % 100 == 0 }
}

private fun EditIssue?.nameMessage(station: Boolean) = when (this) {
    EditIssue.InvalidName -> if (station) "Введите имя Станции: от 1 до 32 символов" else "Введите имя Подборки"
    EditIssue.DuplicateName -> "Подборка с таким именем уже есть"
    else -> null
}

private fun EditIssue?.frequencyMessage() = when (this) {
    EditIssue.InvalidFrequency -> "Введите FM-частоту 87,5–108,0 МГц с шагом 0,1"
    EditIssue.DuplicateFrequency -> "Частота уже есть в Подборке"
    else -> null
}

@Composable
private fun ReceiverSetting(receiver: ReceiverView, canSet: Boolean, change: (SettingChange.Receiver) -> Unit) {
    SettingsGroup("Приёмник", first = true)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(tokenDp("size.settings.gap"))) {
        receiver.availableProfiles.forEach { option ->
            val binding = option.binding
            val enabled = canSet && binding != ManualBinding.Unavailable && binding != ManualBinding.Bound
            var confirming by remember(option, receiver.selected, enabled) { mutableStateOf(false) }
            Control(option.displayName, enabled, {
                if (enabled) {
                    if (binding is ManualBinding.Candidate) confirming = true
                    else change(SettingChange.Receiver(option.id))
                }
            }, Modifier.weight(1f), selected = option.id == receiver.selected, description = option.displayName, settings = true)
            if (confirming && binding is ManualBinding.Candidate) {
                SettingConfirmation("Подтвердите, что подключён ваш ${option.displayName}. Привязка действует только для этого подключения.",
                    "Привязать ${option.displayName}", { confirming = false }) {
                    change(SettingChange.Receiver(option.id, binding.token))
                }
            }
        }
    }
    receiver.availableProfiles.forEach { option ->
        val name = option.displayName
        when (option.binding) {
            ManualBinding.Unavailable -> ParkingNote("Привязка недоступна. Подключите только один $name.")
            is ManualBinding.Candidate -> ParkingNote("Нажмите «$name» и подтвердите привязку после каждого подключения.")
            ManualBinding.Bound -> ParkingNote("$name привязан до отключения.")
            null -> Unit
        }
    }
}

@Composable
private fun GpsLockSetting(enabled: Boolean, canSet: Boolean, change: (Boolean) -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    SettingsGroup("Доступ к Стоянке")
    Control("Блокировка по GPS: " + if (enabled) "Включена" else "Выключена", canSet,
        { if (enabled) change(false) else confirming = true },
        Modifier.fillMaxWidth().testTag("gps-lock"), selected = enabled, settings = true)
    ParkingNote("Без блокировки Стоянка и экранный Поиск доступны даже на ходу. Меняйте настройки только на стоянке.")
    if (confirming && canSet && !enabled) {
        SettingConfirmation("В некоторых регионах возможны помехи GPS, в том числе из-за работы средств защиты от дронов. " +
            "Приложение может ошибочно определить движение и закрыть Стоянку.", "Включить", { confirming = false }) { change(true) }
    }
}

@Composable
private fun SettingConfirmation(message: String, action: String, dismiss: () -> Unit, confirm: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = dismiss) {
        Column(Modifier.background(LocalAppearanceColors.current["surface"], RoundedCornerShape(16.dp))
            .verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(tokenDp("size.settings.gap"))) {
            ParkingNote(message)
            Control(action, true, { dismiss(); confirm() }, Modifier.fillMaxWidth(), settings = true)
            Control("Отмена", true, dismiss, Modifier.fillMaxWidth(), settings = true)
        }
    }
}
