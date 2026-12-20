package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*
import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Brush
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight

private val Background: Color @Composable get() = LocalAppearanceColors.current["bg"]
private val Accent: Color @Composable get() = LocalAppearanceColors.current["accentText"]
private val Muted: Color @Composable get() = LocalAppearanceColors.current["muted"]

internal fun frequencyText(khz: Int) = "${khz / 1000},${khz % 1000 / 100}"

/** Opt-in presentation experiment for synthetic snapshots in UI Sandbox. */
val LocalStaticRdsPreview = staticCompositionLocalOf { false }

@Composable
internal fun EfirScreen(state: RadioUiState, send: (RadioAction) -> Unit, rejected: RejectReason? = null) {
    val blocked = state.moving && state.settings.gpsLock
    val screen = state.stations
    val region = screen.activeRegionId
    val selection = screen.activeSelectionName
    val entries = screen.selections.firstOrNull { it.name == selection }?.entries.orEmpty()
    val transition = state.tuning
    val confirmed = transition.confirmed
    val displayed = confirmed ?: transition.saved
    val catalogName = screen.catalog.firstOrNull { it.frequencyKhz == displayed?.frequencyKhz }?.name?.takeIf { it.isNotBlank() }
    val connected = state.receiver.connection == Connection.Observing
    val playing = state.playback.status == PlaybackStatus.Starting || state.playback.status == PlaybackStatus.Playing
    val playAction = if (playing) RadioAction.Stop else RadioAction.Start
    val canPlay = (if (playing) Control.Stop else Control.Start) in state.enabled
    val canSelect = region != null && Control.SelectStation in state.enabled
    val manual = state.receiver.availableProfiles.singleOrNull {
        it.binding is ManualBinding.Candidate && (state.receiver.selected == null || state.receiver.selected == it.id)
    }?.takeUnless { connected }
    val reason = when {
        manual != null -> "Привяжите ${manual.displayName} на Стоянке"
        connected && state.playback.focus == FocusEffect.AutostartDenied &&
            (state.disabledReason == null || state.disabledReason == DisabledReason.Connecting) -> "Нет фокуса, нажмите Старт"
        else -> state.disabledReason?.text()
    }
    val actionError = (rejected ?: state.actionIssue?.reason)?.text()?.takeUnless { it == reason }
    val saved = confirmed == null && displayed != null
    val faded = saved || transition.phase in listOf(TuningPhase.Unconfirmed, TuningPhase.Unresponsive, TuningPhase.Disconnected)
    fun selectCatalog(station: CatalogStationView) {
        if (region != null) send(RadioAction.SelectStation(region, StationRef.Catalog(station.id)))
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Background)) {
        val windowWidth = maxWidth.value
        val compact = maxHeight.value < DesignTokens.number("breakpoint.compactHeight")
        // The prototype coordinates refer to the usable area inside the system bars.
        val scale = minOf(maxWidth.value / 1200f, maxHeight.value / 628f)
        fun panelDp(value: Int) = (value * scale).dp
        val colors = LocalAppearanceColors.current
        val frame = RoundedCornerShape(panelDp(15))
        val inset = panelDp(22)
        val verticalInset = if (maxHeight < 520.dp) panelDp(16) else inset
        val gap = panelDp(14)
        val plateHeight = efirDp("plate.height")
        val memoryHeight = efirDp("memoryPlate.height")
        val menuHeight = maxHeight / 2
        val switcherWidth = efirDp("setSwitcher.width")
        val sideWidth = panelDp(112).coerceAtLeast(92.dp)
        val plateGap = tokenDp("space.plateGap")
        val centerWidth = maxWidth - (inset + sideWidth + gap) * 2
        val columns = ((centerWidth + plateGap) / (tokenDp("size.plate.presetWidth") + plateGap))
            .toInt().coerceIn(1, DesignTokens.number("size.plate.catalogColumns").toInt())
        val showActions = transition.phase == TuningPhase.Unconfirmed || !connected ||
            actionError != null || screen.dataIssue != null || !screen.loaded
        val large = LocalDensity.current.fontScale > 1f
        val seekHint = transition.wheelSeekHintSeconds?.let { "Поиск доступен через $it с" }
        val operation = when (transition.phase) {
            TuningPhase.Waiting -> listOfNotNull("ожидание", seekHint).joinToString(" · ")
            TuningPhase.Seeking -> "идёт поиск…"
            TuningPhase.SeekIncomplete -> "Поиск не завершён"
            else -> seekHint
        }
        val separateStatus = reason != null || (operation != null && maxWidth < 1500.dp)
        val keyHeight = panelDp(80).coerceAtLeast(56.dp)
        val keyScale = scale.coerceAtLeast(1f)
        val seekWidth = (maxWidth / 1200 * tokenDp("size.seekGroup.width").value)
            .coerceIn(212.dp, tokenDp("size.seekGroup.width") * keyScale)
        val seekKeyWidth = (maxWidth / 1200 * tokenDp("size.seekButton.width").value)
            .coerceIn(56.dp, tokenDp("size.seekButton.width") * keyScale)
        val seekGap = plateGap * keyScale
        val topHeight = maxOf(panelDp(117), keyHeight + if (state.diagnostics.developerEnabled) 24.dp else 8.dp,
            if (large && !separateStatus) 100.dp else 0.dp) +
            (if (separateStatus) if (large) 34.dp else 28.dp else 0.dp)
        // Keep a complete row even when the smallest window also needs bottom actions.
        val heading = with(LocalDensity.current) { DesignTokens.number("font.style.efirLabel.lineHeight").sp.toDp() }
        val spare = maxHeight - verticalInset * 2 - topHeight - tokenDp("size.scale.height") - plateHeight - memoryHeight - heading -
            (if (showActions) tokenDp("size.touch.min") else 0.dp)
        // Gaps and the reserved spectrum share the remaining height.
        val tight = spare < plateGap * 8 + tokenDp("size.spectrum.heightCompact")
        val reduced = compact || spare < tokenDp("space.window") * 2 + gap * 6 + tokenDp("size.spectrum.height")
        val spacing = if (spare < 24.dp) 1.dp else if (tight) 2.dp else if (reduced) plateGap else gap
        val spectrum = when {
            tight -> (spare - spacing * 8).coerceIn(0.dp, 8.dp)
            reduced -> tokenDp("size.spectrum.heightCompact")
            else -> tokenDp("size.spectrum.height")
        }
        @Composable fun Status() {
            val status = reason ?: operation ?: screen.regions.firstOrNull { it.id == region }?.name
                ?: if (screen.loaded && region == null) "Город не выбран" else "—"
            BasicText(status, Modifier.testTag("efir-status").semantics {
                liveRegion = LiveRegionMode.Polite
                if (state.disabledReason == DisabledReason.Unconfirmed) stateDescription = "Перестройка не подтверждена"
            },
                style = designTextStyle(if (reason != null) "efirReason" else "efirStatus", when {
                    reason != null -> LocalAppearanceColors.current["danger"]
                    transition.phase == TuningPhase.Waiting || transition.phase == TuningPhase.Seeking -> Accent
                    else -> Muted
                }), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(Modifier.fillMaxSize().clip(frame)
            .background(colors["edge"])
            .padding(panelDp(9))
            .clip(RoundedCornerShape(panelDp(6)))
            .background(Brush.verticalGradient(listOf(
                lerp(Background, Color.White, .04f),
                lerp(Background, Color.Black, .10f))))
            .padding(horizontal = inset - panelDp(9), vertical = verticalInset - panelDp(9)),
            verticalArrangement = Arrangement.spacedBy(spacing)) {
            Column(Modifier.fillMaxWidth().height(topHeight).testTag("efir-topbar")) {
                Row(Modifier.fillMaxWidth().weight(1f),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(panelDp(16).coerceAtLeast(16.dp))) {
                    val frequencySize = (77 * scale).coerceAtLeast(54f)
                    val titleScale = scale.coerceAtLeast(.82f)
                    Row(Modifier.widthIn(min = panelDp(if (windowWidth < 1100f) 226 else 268)), horizontalArrangement = Arrangement.spacedBy(panelDp(9))) {
                        BasicText(displayed?.frequencyKhz?.let(::frequencyText) ?: "—",
                            Modifier.testTag("efir-frequency").alignByBaseline(), maxLines = 1,
                            style = designTextStyle("freq", if (faded) colors["disabledText"] else Accent)
                                .copy(fontSize = frequencySize.sp, lineHeight = frequencySize.sp))
                        if (displayed != null) {
                            BasicText("МГц", Modifier.alignByBaseline(), maxLines = 1,
                                style = designTextStyle("efirStatus", if (faded) colors["disabledText"] else Accent)
                                    .scaled(keyScale))
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        BasicText(catalogName ?: displayed?.name?.takeIf { it.isNotBlank() } ?: if (displayed == null) "Частота не выбрана" else "Частота вне Подборки",
                            Modifier.testTag("efir-name"),
                            style = designTextStyle(if (displayed == null) "efirStatus" else "efirTitle",
                                colors[if (saved) "disabledText" else "text"]).scaled(titleScale),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!separateStatus) Status()
                        val fields = transition.rds?.takeIf { Feature.Rds in state.receiver.features && connected && confirmed != null &&
                            transition.targetKhz == null && (transition.phase == TuningPhase.Idle || transition.phase == TuningPhase.CommandPause) }
                        val ps = fields?.ps?.trim()?.takeIf { it.isNotEmpty() && when (state.settings.psDisplay) {
                            PsDisplay.Hidden -> false
                            PsDisplay.WhenDifferent -> !it.equals(catalogName?.trim(), ignoreCase = true)
                            PsDisplay.Always -> true
                        } }
                        val rt = fields?.radioText?.trim()?.replace('\n', ' ')?.replace('\r', ' ')?.takeIf { it.isNotEmpty() }
                        val staticPreview = LocalStaticRdsPreview.current
                        val line = if (staticPreview) ps.orEmpty() else listOfNotNull(ps, rt).joinToString(" · ")
                        if (staticPreview && line.isNotEmpty()) {
                            BasicText(line, Modifier.height(efirDp("rds.height")).testTag("efir-rds"),
                                style = designTextStyle("body", Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else if (line.isNotEmpty()) key(line) { RdsLine(line) }
                        else Spacer(Modifier.height(efirDp("rds.height")).testTag("rds-reserved"))
                    }
                    Control(if (playing) "Стоп" else "Старт", canPlay, { send(playAction) },
                        Modifier.size(panelDp(120).coerceAtLeast(86.dp), keyHeight),
                        selected = playing, outlined = true, playback = playing, panelScale = keyScale)
                    // Reserve the same width in every state. Hidden buttons must also reject taps.
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        DeveloperBadge(state.diagnostics.developerEnabled)
                        Box(Modifier.width(seekWidth).height(keyHeight)
                            .testTag("seek-group")) {
                            if (Feature.Seek in state.receiver.features) {
                                Row(Modifier.fillMaxSize()
                                    .alpha(if (blocked) 0f else 1f)
                                    .then(if (blocked) Modifier.clearAndSetSemantics {} else Modifier),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(seekGap)) {
                                    SeekControl(Direction.Down, transition, connected, Control.Seek in state.enabled && !blocked, { send(RadioAction.Seek(Direction.Down)) },
                                        Modifier.size(seekKeyWidth, keyHeight), keyScale)
                                    BasicText("Поиск",
                                        Modifier.width(seekWidth - seekKeyWidth * 2 -
                                            seekGap * 2), style = designTextStyle("efirLabel", if (connected && transition.phase == TuningPhase.Seeking) LocalAppearanceColors.current["accentText"] else Muted).scaled(keyScale).copy(textAlign = TextAlign.Center,
                                            fontWeight = if (connected && transition.phase == TuningPhase.Seeking) FontWeight.Bold else FontWeight.Normal), maxLines = 1)
                                    SeekControl(Direction.Up, transition, connected, Control.Seek in state.enabled && !blocked, { send(RadioAction.Seek(Direction.Up)) },
                                        Modifier.size(seekKeyWidth, keyHeight), keyScale)
                                }
                            }
                        }
                    }
                    Control("Стоянка", Control.EnterParking in state.enabled, { send(RadioAction.EnterParking) }, Modifier.size(maxOf(panelDp(143), 138.dp) + if (large) 12.dp * keyScale else 0.dp, keyHeight), parkIcon = true, panelScale = keyScale,
                        faded = blocked, parkShowLabel = state.settings.parkShowLabel, parkLargeIcon = state.settings.parkLargeIcon, description = "Стоянка")
                }
                if (separateStatus) Status()
            }
            // Scrolling and opening the selection popup can stay entirely inside Compose.
            val currentSend by rememberUpdatedState(send)
            val interrupt = if (!blocked) Modifier else Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    currentSend(RadioAction.CancelParkingTaps)
                }
            }
            Row(Modifier.weight(1f).testTag("efir-body").then(interrupt), horizontalArrangement = Arrangement.spacedBy(gap)) {
                EdgeControls(Direction.Down, state.enabled, send, Modifier.fillMaxHeight().width(sideWidth), gap, keyScale)
                Column(Modifier.weight(1f).fillMaxHeight().testTag("efir-center"),
                    verticalArrangement = Arrangement.spacedBy(spacing)) {
                    Box(Modifier.fillMaxWidth().height(spectrum)
                        .testTag("spectrum-reserved"))
                    BandScale(screen.catalog, entries, transition,
                        loupeEnabled = canSelect && transition.phase in listOf(TuningPhase.Idle, TuningPhase.SeekIncomplete)
                            && transition.targetKhz == null && screen.dataIssue !in listOf(DataIssue.LoadFailed, DataIssue.SaveFailed),
                        windowWidth = windowWidth, select = ::selectCatalog, playing = playing,
                        play = { if (canPlay) send(playAction) }, marker = state.settings.scaleMarker)
                    Row(Modifier.fillMaxWidth().height(memoryHeight), horizontalArrangement = Arrangement.spacedBy(tokenDp("space.plateGap"))) {
                        var choosing by remember(region, selection) { mutableStateOf(false) }
                        Box {
                            Control("Подборка: ${selection ?: "—"}", Control.ActivateSelection in state.enabled, {
                                if (blocked) send(RadioAction.CancelParkingTaps)
                                choosing = !choosing
                            },
                                Modifier.width(switcherWidth).fillMaxHeight(), label = EfirLabel.Switcher)
                            if (choosing && Control.ActivateSelection in state.enabled) Popup(
                                alignment = Alignment.BottomStart,
                                onDismissRequest = { choosing = false },
                                properties = PopupProperties(focusable = true)
                            ) {
                                val shape = RoundedCornerShape(tokenDp("radius.m"))
                                Column(Modifier.width(switcherWidth).heightIn(max = menuHeight)
                                    .testTag("selection-menu").clip(shape).background(Background)
                                    .border(tokenDp("line.stroke"), LocalAppearanceColors.current["edge"], shape)
                                    .padding(plateGap).verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(plateGap)) {
                                    screen.selections.forEach { selection ->
                                        Control(selection.name, true, {
                                            choosing = false
                                            if (region != null) send(RadioAction.ActivateSelection(region, selection.name))
                                        }, Modifier.fillMaxWidth(), selected = selection.name == screen.activeSelectionName, label = EfirLabel.SelectionOption)
                                    }
                                }
                            }
                        }
                        if (entries.isEmpty()) Column(Modifier.weight(1f).fillMaxHeight()
                            .border(tokenDp("line.edge"), LocalAppearanceColors.current["edge"], RoundedCornerShape(tokenDp("radius.m")))
                            .padding(horizontal = tokenDp("space.section")), verticalArrangement = Arrangement.Center) {
                            if (screen.loaded) BasicText(
                                if (region == null) "Выберите город на Стоянке" else "Подборка пуста — добавьте станции в режиме стоянки",
                                style = designTextStyle("efirLabel", Muted), maxLines = 2)
                        } else key(region, selection) {
                            StationRibbon(entries, transition, canSelect && selection != null, { station ->
                                if (region != null && selection != null) send(RadioAction.SelectStation(region, StationRef.Selection(selection, station.frequencyKhz)))
                            }, Modifier.weight(1f), memoryHeight)
                        }
                    }
                    BasicText("Справочник", style = designTextStyle("efirLabel", Muted))
                    val visible = screen.catalog
                    if (visible.isEmpty()) BasicText("Нет Станций", style = designTextStyle("body", Muted))
                    else {
                        val grid = rememberLazyGridState()
                        val presetFrequencies = remember(entries) { entries.map { it.frequencyKhz }.toSet() }
                        val active = transition.confirmed?.frequencyKhz
                        val activeIndex = visible.indexOfFirst { it.frequencyKhz == active }
                        LaunchedEffect(activeIndex, visible, columns, plateHeight) {
                            if (activeIndex >= 0) snapshotFlow { grid.layoutInfo.viewportSize }.collectLatest { viewport ->
                                if (viewport.height > 0 && grid.layoutInfo.visibleItemsInfo.none {
                                    it.index == activeIndex && it.offset.y >= 0 && it.offset.y + it.size.height <= viewport.height
                                }) grid.scrollToItem(activeIndex)
                            }
                        }
                        LazyVerticalGrid(columns = GridCells.Fixed(columns), state = grid,
                            modifier = Modifier.weight(1f).testTag("catalog-grid"),
                            horizontalArrangement = Arrangement.spacedBy(plateGap),
                            verticalArrangement = Arrangement.spacedBy(plateGap)) {
                            itemsIndexed(visible, key = { _, entry -> entry.id }) { index, entry ->
                                StationPlate(entry.name, entry.frequencyKhz, null, transition, canSelect,
                                    { selectCatalog(entry) }, Modifier.height(plateHeight),
                                    duplicate = entry.frequencyKhz in presetFrequencies ||
                                        (entry.frequencyKhz == active && index != activeIndex))
                            }
                        }
                    }
                }
                EdgeControls(Direction.Up, state.enabled, send, Modifier.fillMaxHeight().width(sideWidth), gap, keyScale)
            }
            if (showActions) {
                // Keep messages beside the actions so the compact catalog retains a full plate row.
                Row(Modifier.fillMaxWidth().padding(horizontal = if (actionError == null) sideWidth + gap else 0.dp),
                    horizontalArrangement = Arrangement.spacedBy(tokenDp("space.section")),
                    verticalAlignment = Alignment.CenterVertically) {
                    val buttonModifier = Modifier.height(tokenDp("size.touch.min"))
                        .widthIn(min = tokenDp("size.touch.min"))
                    if (transition.phase == TuningPhase.Unconfirmed)
                        Control("Проверить связь", Control.CheckConnection in state.enabled, { send(RadioAction.CheckConnection) }, buttonModifier, recovery = true)
                    if (!connected && manual == null) Control("Подключить приёмник", Control.RetryPermission in state.enabled, { send(RadioAction.RetryPermission) }, buttonModifier, recovery = true)
                    val messages = buildList {
                        actionError?.let { add(it) }
                        screen.dataIssue?.let { add(it.text()) }
                        if (!screen.loaded) add("Загрузка…")
                    }
                    if (actionError != null) {
                        BasicText("⚠", Modifier.clearAndSetSemantics {},
                            style = designTextStyle("cardTitle", LocalAppearanceColors.current["danger"]))
                    }
                    if (messages.isNotEmpty()) BasicText(messages.joinToString(" · "), Modifier.weight(1f),
                        style = designTextStyle("cardTitle", Accent), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun RdsLine(line: String) {
    var widthPx by remember { mutableIntStateOf(0) }
    val width = with(LocalDensity.current) { widthPx.coerceAtLeast(1).toDp() }
    BasicText(line, Modifier.height(efirDp("rds.height")).testTag("efir-rds").basicMarquee(
        iterations = DesignTokens.number("motion.rdsMarqueeRepeat").toInt(), spacing = MarqueeSpacing(0.dp),
        repeatDelayMillis = 0, initialDelayMillis = 0, velocity = width * (1000f / DesignTokens.number("motion.rdsMarqueeMs"))),
        style = designTextStyle("body", Muted), softWrap = false, maxLines = 1, onTextLayout = { widthPx = it.size.width })
}

private fun androidx.compose.ui.text.TextStyle.scaled(scale: Float) =
    copy(fontSize = fontSize * scale, lineHeight = lineHeight * scale)

internal fun tokenDp(path: String) = DesignTokens.number(path).dp

@Composable
private fun efirDp(path: String) =
    tokenDp("size.$path" + if (LocalDensity.current.fontScale > 1f) "Large" else "")

@Composable
private fun EdgeControls(direction: Direction, enabled: Set<Control>, send: (RadioAction) -> Unit,
                         modifier: Modifier, gap: Dp, keyScale: Float) {
    val arrow = direction.arrow()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
        Control("Станция $arrow", Control.MoveInSelection in enabled, { send(RadioAction.MoveInSelection(direction)) },
            Modifier.fillMaxWidth().weight(1f), edge = true, panelScale = keyScale)
        Control("Шаг $arrow", Control.Step in enabled,
            { send(RadioAction.Step(direction)) }, Modifier.fillMaxWidth().weight(1f), edge = true, panelScale = keyScale)
    }
}

@Composable
private fun StationRibbon(entries: List<StationView>, transition: TuningView,
                          connected: Boolean, select: (StationView) -> Unit, modifier: Modifier,
                          height: Dp) {
    val list = rememberLazyListState()
    val target = transition.targetKhz?.takeIf { khz -> entries.any { it.frequencyKhz == khz } }
        ?: transition.confirmed?.frequencyKhz
    val width = efirDp("plate.presetWidth")
    val density = LocalDensity.current
    val background = Background
    LaunchedEffect(target, entries, width, density) {
        val index = entries.indexOfFirst { it.frequencyKhz == target }
        if (index >= 0) {
            val itemWidth = with(density) { width.roundToPx() }
            val stride = itemWidth + with(density) { tokenDp("space.plateGap").roundToPx() }
            snapshotFlow { list.layoutInfo.viewportSize.width }.collectLatest { viewport ->
                if (viewport == 0) return@collectLatest
                val destination = (index * stride - (viewport - itemWidth) / 2).coerceAtLeast(0)
                val current = list.firstVisibleItemIndex * stride + list.firstVisibleItemScrollOffset
                list.animateScrollBy((destination - current).toFloat(), tween(DesignTokens.number("motion.ribbonMs").toInt()))
            }
        }
    }
    LazyRow(modifier.testTag("station-ribbon").drawWithContent {
        drawContent()
        val fade = tokenDp("space.ribbonFade").toPx()
        if (list.canScrollBackward) drawRect(Brush.horizontalGradient(listOf(background, background.copy(alpha = 0f)), 0f, fade))
        if (list.canScrollForward) drawRect(Brush.horizontalGradient(listOf(background.copy(alpha = 0f), background), size.width - fade, size.width))
    }, state = list, horizontalArrangement = Arrangement.spacedBy(tokenDp("space.plateGap"))) {
        itemsIndexed(entries, key = { _, it -> "${it.frequencyKhz}" }) { index, entry ->
            StationPlate(entry.name, entry.frequencyKhz, index + 1, transition, connected, { select(entry) },
                Modifier.width(width).height(height))
        }
    }
}

@Composable
private fun StationPlate(name: String?, frequencyKhz: Int, number: Int?, transition: TuningView, connected: Boolean,
                         select: () -> Unit, modifier: Modifier, duplicate: Boolean = false) {
    val current = frequencyKhz == transition.confirmed?.frequencyKhz
    val target = !current && frequencyKhz == transition.targetKhz
    val title = name?.takeIf { it.isNotBlank() } ?: "Без имени"
    val faded = current && transition.phase in listOf(TuningPhase.Unconfirmed, TuningPhase.Unresponsive, TuningPhase.Disconnected)
    Control(title, connected, select, modifier, selected = current || target, waiting = target,
        label = EfirLabel.Plate(frequencyText(frequencyKhz), number, duplicate),
        faded = faded, outlined = duplicate && current && connected && !faded)
}

internal sealed interface EfirLabel {
    data class Plate(val frequency: String, val number: Int?, val duplicate: Boolean) : EfirLabel
    data object Switcher : EfirLabel
    data object SelectionOption : EfirLabel
}

@Composable
internal fun Control(text: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
                     selected: Boolean = false, description: String? = null, radius: String = "m",
                     waiting: Boolean = false, label: EfirLabel? = null, outlined: Boolean = false,
                     parkIcon: Boolean = false,
                     parkShowLabel: Boolean = true, parkLargeIcon: Boolean = false,
                     edge: Boolean = false, playback: Boolean? = null, faded: Boolean = false,
                     settings: Boolean = false, recovery: Boolean = false, panelScale: Float? = null,
                     settingsContent: (@Composable (Color) -> Unit)? = null) {
    val colors = LocalAppearanceColors.current
    val panelKey = panelScale != null
    val keyScale = panelScale ?: 1f
    val stationButton = edge && text.startsWith("Станция")
    val tokens = controlColorTokens(enabled && !faded, selected)
    val shape = RoundedCornerShape(tokenDp("radius.$radius") * keyScale)
    val interactions = remember { MutableInteractionSource() }
    val interactionPressed by interactions.collectIsPressedAsState()
    var touching by remember { mutableStateOf(false) }
    val pressed = enabled && (touching || interactionPressed)
    val switcher = label == EfirLabel.Switcher
    val selectionOption = label == EfirLabel.SelectionOption
    val pressedPlate = pressed && label is EfirLabel.Plate
    val highlighted = settingsContent != null && selected && enabled
    val outlinedSelection = outlined && selected && enabled
    val foreground = colors[when {
        waiting && pressed -> "text"
        highlighted || outlinedSelection && !panelKey || waiting && enabled -> "accentText"
        panelKey && playback != null && enabled -> "text"
        else -> tokens.foreground
    }]
    val overlay = remember {
        val values = DesignTokens.values.getValue("state.pressed.overlay").removePrefix("rgba(").removeSuffix(")").split(',').map { it.toFloat() }
        Color(values[0] / 255f, values[1] / 255f, values[2] / 255f, values[3])
    }
    Box(modifier.then(if (settings && settingsContent == null) Modifier.width(IntrinsicSize.Max) else Modifier)
        .defaultMinSize(minWidth = tokenDp("size.touch.min"), minHeight = tokenDp(if (settings) "size.settings.target" else "size.touch.min"))
        .graphicsLayer {
            if (pressed) {
                scaleX = DesignTokens.number("state.pressed.scale")
                scaleY = scaleX
                translationY = tokenDp("state.pressed.offsetY").toPx()
            }
        }
        .then(if (panelKey && !pressed) Modifier.shadow(4.dp, shape) else Modifier)
        .clip(shape)
        .then(if (panelKey && !outlined) Modifier.border(1.dp, colors["edge"].copy(alpha = .58f), shape) else Modifier)
        .then(if (outlined) Modifier.border(tokenDp("line.stroke"), colors[if (outlinedSelection || panelKey && enabled) "accentText" else if (enabled) "edge" else "disabledText"], shape) else Modifier)
        .then(if (highlighted) Modifier.border(tokenDp("line.stroke"), foreground, shape) else Modifier)
        .background(colors[if (highlighted) "accentSoft" else controlBackgroundToken(enabled, selected && playback == null, waiting, outlined && !panelKey, faded)], shape)
        .drawWithContent {
            if (panelKey && !pressed && !selected) {
                drawRect(Brush.verticalGradient(
                    0f to Color.White.copy(alpha = .20f),
                    .05f to Color.Transparent,
                    .92f to Color.Transparent,
                    1f to Color.Black.copy(alpha = .30f),
                ))
            }
            val tintBackground = pressedPlate || playback != null || switcher
            if (pressed && tintBackground) drawRect(overlay)
            drawContent()
            if (waiting && enabled) {
                val stroke = tokenDp("line.stroke").toPx()
                drawRoundRect(colors["accentText"], topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2),
                    size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius((tokenDp("radius.$radius") * keyScale).toPx()),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke,
                        pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(tokenDp("space.plateGap").toPx(), tokenDp("space.plateGap").toPx()))))
            }
            if (pressed) {
                if (!tintBackground) drawRect(overlay)
                val ring = tokenDp("state.pressed.ring").toPx()
                drawRoundRect(foreground, topLeft = androidx.compose.ui.geometry.Offset(ring / 2, ring / 2),
                    size = androidx.compose.ui.geometry.Size(size.width - ring, size.height - ring),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius((tokenDp("radius.$radius") * keyScale).toPx()),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(ring))
            }
        }
        .semantics {
            this.selected = if (label is EfirLabel.Plate) selected && !waiting && !label.duplicate else selected
            if (label is EfirLabel.Plate) {
                if (waiting) stateDescription = "Ожидаем ответ"
                else if (selected && !faded) stateDescription = "Подтверждена"
            }
            if (description != null) contentDescription = description
            if (edge || playback != null) this.text = AnnotatedString(text)
        }
        .pointerInput(enabled) {
            if (enabled) awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touching = true
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val within = event.changes.all { it.position.x in 0f..size.width.toFloat() && it.position.y in 0f..size.height.toFloat() }
                        val dragged = event.changes.any { (it.position - down.position).getDistance() > viewConfiguration.touchSlop }
                        if (!within || dragged || event.changes.any { it.isConsumed }) touching = false
                    } while (event.changes.any { it.pressed })
                } finally { touching = false }
            }
        }
        .clickable(interactionSource = interactions, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = if (parkIcon || stationButton) 0.dp else if (playback != null) 4.dp else tokenDp("space.plateGap")), contentAlignment = Alignment.Center) {
        if (settingsContent != null) settingsContent(foreground)
        else if (playback != null) Row(Modifier.clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(5.dp * keyScale), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.Canvas(Modifier.size(10.dp * keyScale)) {
                if (playback) drawRect(foreground)
                else drawPath(androidx.compose.ui.graphics.Path().apply {
                    moveTo(0f, 0f)
                    lineTo(size.width, size.height / 2f)
                    lineTo(0f, size.height)
                    close()
                }, foreground)
            }
            BasicText(text, style = designTextStyle("efirLabel", foreground).scaled(keyScale), maxLines = 1)
        } else if (edge) Column(Modifier.clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
            val left = text.contains("◀")
            val icon = if (stationButton) if (left) "◀" else "▶" else if (left) "−" else "+"
            val iconSize = (DesignTokens.number("size.icon.xl") * keyScale).sp
            BasicText(icon, style = designTextStyle("band", if (enabled) colors["accentText"] else foreground)
                .copy(fontSize = iconSize, lineHeight = iconSize))
            val labelStyle = designTextStyle("efirLabel", foreground)
            val fittedLabel = if (LocalDensity.current.fontScale > 1f && keyScale == 1f) labelStyle.copy(fontSize = 17.sp) else labelStyle
            BasicText(text.substringBefore(' '), style = fittedLabel.scaled(keyScale), maxLines = 1)
        } else if (parkIcon) Row(Modifier.padding(horizontal = 2.dp * keyScale),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp * keyScale)) {
            androidx.compose.foundation.Canvas(Modifier.size(tokenDp(
                if (parkLargeIcon) "size.parkButton.iconBoxLarge" else "size.parkButton.iconBox") * keyScale)
                .testTag("park-icon")) {
                val unit = size.minDimension / 36f
                val stroke = androidx.compose.ui.graphics.drawscope.Stroke(2f * unit)
                drawRoundRect(foreground, topLeft = androidx.compose.ui.geometry.Offset(unit, unit),
                    size = androidx.compose.ui.geometry.Size(size.width - 2 * unit, size.height - 2 * unit),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(8f * unit), style = stroke)
                val p = androidx.compose.ui.graphics.Path().apply {
                    moveTo(14f * unit, 26f * unit)
                    lineTo(14f * unit, 10f * unit)
                    lineTo(20f * unit, 10f * unit)
                    cubicTo(28f * unit, 10f * unit, 28f * unit, 20f * unit, 20f * unit, 20f * unit)
                    lineTo(14f * unit, 20f * unit)
                }
                drawPath(p, foreground, style = androidx.compose.ui.graphics.drawscope.Stroke(3f * unit))
            }
            if (parkShowLabel) BasicText(text,
                Modifier.width(70.dp * keyScale * LocalDensity.current.fontScale.coerceAtLeast(1f)),
                style = designTextStyle("button", foreground).scaled(keyScale).copy(textAlign = TextAlign.Center),
                maxLines = 1, softWrap = false)
        } else if (label is EfirLabel.Plate) {
            val prefix = label.number?.let { "$it · " }.orEmpty()
            // Keep the spoken number with the full name, even when the visible name is ellipsized.
            Column(if (label.number == null) Modifier else Modifier.clearAndSetSemantics {
                this[androidx.compose.ui.semantics.SemanticsProperties.Text] =
                    listOf(AnnotatedString(prefix + text), AnnotatedString(label.frequency))
            }) {
                BasicText(text, style = designTextStyle("efirStation", foreground), maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicText(prefix + label.frequency, style = designTextStyle("efirFrequency",
                    if (selected || !enabled || faded || pressedPlate) foreground else colors["muted"]), maxLines = 1)
            }
        } else BasicText(text, modifier = when {
            settings -> Modifier.fillMaxWidth()
            selectionOption -> Modifier.padding(vertical = tokenDp("space.plateGap"))
            else -> Modifier
        },
            style = (if (settings) designSettingsTextStyle("settingsBody", foreground)
                else designTextStyle(when {
                    switcher || selectionOption -> "efirSelection"
                    recovery -> "cardTitle"
                    panelKey -> "band"
                    else -> "button"
                }, foreground)).scaled(keyScale).let {
                if (settings) it.copy(textAlign = TextAlign.Center) else it
            },
            maxLines = when {
                selectionOption -> Int.MAX_VALUE
                switcher || settings -> 2
                else -> 3
            }, overflow = TextOverflow.Ellipsis)
    }
}
