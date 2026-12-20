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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight

private val playbackPadding = 4.dp
private val playbackIconSize = 10.dp
private val playbackIconGap = 5.dp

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
    val reason = when {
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
    // Scrolling and opening the selection popup can stay entirely inside Compose.
    val currentSend by rememberUpdatedState(send)
    val interrupt = if (!blocked) Modifier else Modifier.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            currentSend(RadioAction.CancelParkingTaps)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Background)) {
        val windowWidth = maxWidth.value
        // The prototype coordinates refer to the usable area inside the system bars.
        val scale = minOf(maxWidth.value / 1200f, maxHeight.value / 628f)
        fun panelDp(value: Int) = (value * scale).dp
        val colors = LocalAppearanceColors.current
        val frame = RoundedCornerShape(panelDp(15))
        val rimWidth = panelDp(9)
        val seamInset = panelDp(4)
        // The decorative seam shares the existing rim width at fractional densities.
        val innerInset = with(LocalDensity.current) { (rimWidth.roundToPx() - seamInset.roundToPx()).toDp() }
        val inset = panelDp(22)
        val verticalInset = if (maxHeight < 520.dp) panelDp(16) else inset
        val gap = panelDp(14)
        val large = LocalDensity.current.fontScale > 1f
        val cardScale = scale.coerceAtLeast(.82f)
        val plateHeight = panelDp(if (large) 84 else 68).coerceAtLeast(if (large) 84.dp else 64.dp)
        val memoryHeight = panelDp(104).coerceAtLeast(if (large) 86.dp else 64.dp)
        val memoryGap = panelDp(10).coerceAtLeast(6.dp)
        val memoryUnderlay = panelDp(7)
        val menuHeight = maxHeight / 2
        val switcherWidth = panelDp(150).coerceAtLeast(if (large) 148.dp else 114.dp)
        val sideWidth = panelDp(112).coerceAtLeast(92.dp)
        val plateGap = panelDp(8).coerceAtLeast(6.dp)
        val centerWidth = maxWidth - (inset + sideWidth + gap) * 2
        val catalogColumns = ((centerWidth + plateGap) / (214.dp + plateGap)).toInt().coerceIn(1, 4)
        val regionName = screen.regions.firstOrNull { it.id == region }?.name
        val showActions = transition.phase == TuningPhase.Unconfirmed || !connected ||
            actionError != null || screen.dataIssue != null || !screen.loaded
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
        val textMeasurer = rememberTextMeasurer()
        val playbackLabelStyle = designTextStyle("efirLabel", colors["text"]).scaled(keyScale)
        val playbackWidth = with(LocalDensity.current) {
            val labelWidth = maxOf(
                textMeasurer.measure("Старт", playbackLabelStyle, maxLines = 1).size.width,
                textMeasurer.measure("Стоп", playbackLabelStyle, maxLines = 1).size.width,
            )
            val iconWidth = (playbackIconSize * keyScale).roundToPx() + (playbackIconGap * keyScale).roundToPx()
            (labelWidth + iconWidth + 2 * playbackPadding.roundToPx()).toDp()
        }.coerceAtLeast(maxOf(panelDp(120), 86.dp))
        val seekWidth = (maxWidth / 1200 * tokenDp("size.seekGroup.width").value)
            .coerceIn(212.dp, tokenDp("size.seekGroup.width") * keyScale)
        val seekKeyWidth = (maxWidth / 1200 * tokenDp("size.seekButton.width").value)
            .coerceIn(56.dp, tokenDp("size.seekButton.width") * keyScale)
        val seekGap = tokenDp("space.plateGap") * keyScale
        val titleScale = scale.coerceAtLeast(.82f)
        val titleStyle = designTextStyle("efirTitle", colors["text"]).scaled(titleScale)
        val rdsStyle = designTextStyle("efirStatus", colors["text"])
        val rdsStackHeight = if (Feature.Rds in state.receiver.features) {
            // Reserve the measured pixel height of each line, including Android's font rounding.
            // Use the same sample for all stations and RDS states to keep the controls in place.
            val titleHeight = textMeasurer.measure("Hg", titleStyle, maxLines = 1).size.height
            val rdsHeight = textMeasurer.measure("Hg", rdsStyle, maxLines = 1).size.height
            val statusHeight = if (separateStatus) 0 else rdsHeight
            with(LocalDensity.current) { (titleHeight + statusHeight + rdsHeight).toDp() }
        } else 0.dp
        val topHeight = maxOf(rdsStackHeight, panelDp(117), keyHeight + if (state.diagnostics.developerEnabled) 24.dp else 8.dp,
            if (large && !separateStatus) 100.dp else 0.dp) +
            (if (separateStatus) if (large) 34.dp else 28.dp else 0.dp)
        val heading = maxOf(panelDp(32), with(LocalDensity.current) { (22 * cardScale).sp.toDp() })
        val available = maxHeight - verticalInset * 2 - topHeight - memoryHeight - heading -
            (if (showActions) tokenDp("size.touch.min") else 0.dp)
        val rows = if (maxWidth >= 1200.dp && maxHeight >= 628.dp && !showActions) {
            plateHeight * 2 + plateGap
        } else {
            // Reserve room for the bottom action text, which can use two lines.
            plateHeight + if (showActions) 14.dp else 0.dp
        }
        val gaps = if (showActions) 4 else 3
        val scaleHeight = panelDp(145).coerceIn(72.dp, (available - rows - gaps.dp).coerceAtLeast(72.dp))
        val spacing = gap.coerceAtMost(((available - scaleHeight - rows) / gaps).coerceAtLeast(1.dp))
        @Composable fun Status() {
            val status = reason ?: operation ?: regionName
                ?: if (screen.loaded && region == null) "Город не выбран" else "—"
            val style = designTextStyle(if (reason != null) "efirReason" else "efirStatus", when {
                reason != null -> colors["danger"]
                transition.phase == TuningPhase.Waiting || transition.phase == TuningPhase.Seeking -> Accent
                else -> Muted
            })
            BoxWithConstraints {
                val text = if (reason == null && operation == null && regionName != null &&
                    state.playback.status == PlaybackStatus.Playing
                ) {
                    val onAir = "$status · Эфир"
                    val measurement = rememberTextMeasurer().measure(onAir, style, maxLines = 1,
                        constraints = Constraints(maxWidth = constraints.maxWidth))
                    if (measurement.hasVisualOverflow) status else onAir
                } else status
                BasicText(text, Modifier.testTag("efir-status").semantics {
                    liveRegion = LiveRegionMode.Polite
                    if (state.disabledReason == DisabledReason.Unconfirmed) stateDescription = "Перестройка не подтверждена"
                }, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Column(Modifier.fillMaxSize().clip(frame)
            .satinPanel(colors)
            .border(panelDp(2), colors["edge"], frame)
            .padding(seamInset)
            .border(panelDp(1), colors["shadow"], RoundedCornerShape(panelDp(11)))
            .padding(innerInset)
            .padding(horizontal = inset - rimWidth, vertical = verticalInset - rimWidth),
            verticalArrangement = Arrangement.spacedBy(spacing)) {
            Column(Modifier.fillMaxWidth().height(topHeight).testTag("efir-topbar")
                .drawWithContent {
                    drawContent()
                    val y = size.height + spacing.toPx() / 2
                    drawLine(colors["shadow"], Offset(-inset.toPx(), y),
                        Offset(size.width + inset.toPx(), y), 1.dp.toPx())
                }) {
                Row(Modifier.fillMaxWidth().weight(1f).padding(start = panelDp(6)),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(panelDp(16).coerceAtLeast(16.dp))) {
                    val frequencySize = (77 * scale).coerceAtLeast(54f)
                    val frequencyInk = if (faded) colors["disabledText"] else colors["readout"]
                    Row(Modifier.widthIn(min = panelDp(if (windowWidth < 1100f) 226 else 268)), horizontalArrangement = Arrangement.spacedBy(panelDp(9))) {
                        BasicText(displayed?.frequencyKhz?.let(::frequencyText) ?: "—",
                            Modifier.testTag("efir-frequency").alignByBaseline(), maxLines = 1,
                            style = designTextStyle("freq", frequencyInk)
                                .copy(fontSize = frequencySize.sp, lineHeight = frequencySize.sp, letterSpacing = (-4 * scale).sp,
                                    shadow = if (!faded && colors.theme == ResolvedTheme.Dark) {
                                        Shadow(colors["lamp"].copy(alpha = .46f), blurRadius = 9f)
                                    } else null))
                        if (displayed != null) {
                            BasicText("МГц", Modifier.alignByBaseline(), maxLines = 1,
                                style = designTextStyle("efirStatus", frequencyInk)
                                    .scaled(keyScale))
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        BasicText(catalogName ?: displayed?.name?.takeIf { it.isNotBlank() } ?: if (displayed == null) "Частота не выбрана" else "Частота вне Подборки",
                            Modifier.testTag("efir-name"),
                            style = (if (displayed == null) rdsStyle.scaled(titleScale) else titleStyle)
                                .copy(color = colors[if (saved) "disabledText" else "text"]),
                            maxLines = if (displayed == null) 2 else 1, overflow = TextOverflow.Ellipsis)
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
                        if (staticPreview && ps != null) {
                            BasicText(ps, Modifier.testTag("efir-rds"),
                                style = rdsStyle.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else if (!staticPreview && (ps != null || rt != null)) {
                            val line = buildAnnotatedString {
                                if (ps != null) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(ps) }
                                if (ps != null && rt != null) append(" · ")
                                if (rt != null) append(rt)
                            }
                            key(line) { RdsLine(line, rdsStyle) }
                        } else Spacer(Modifier.testTag("rds-reserved"))
                    }
                    Control(if (playing) "Стоп" else "Старт", canPlay, { send(playAction) },
                        Modifier.size(playbackWidth, keyHeight).then(interrupt),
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
                    Control("Стоянка", Control.EnterParking in state.enabled, { send(RadioAction.EnterParking) }, Modifier.size(maxOf(panelDp(150), 143.dp) + if (large) 20.dp * keyScale else 0.dp, keyHeight), parkIcon = true, panelScale = keyScale,
                        faded = blocked, parkShowLabel = state.settings.parkShowLabel, parkLargeIcon = state.settings.parkLargeIcon, description = "Стоянка")
                }
                if (separateStatus) Status()
            }
            Row(Modifier.weight(1f).testTag("efir-body").then(interrupt), horizontalArrangement = Arrangement.spacedBy(gap)) {
                EdgeControls(Direction.Down, state.enabled, send, Modifier.fillMaxHeight().width(sideWidth), gap, keyScale)
                Column(Modifier.weight(1f).fillMaxHeight().testTag("efir-center"),
                    verticalArrangement = Arrangement.spacedBy(spacing)) {
                    Box(Modifier.fillMaxWidth().height(scaleHeight).zIndex(1f)) {
                        Spacer(Modifier.fillMaxWidth().height(spacing).offset(y = -spacing).testTag("spectrum-reserved"))
                        BandScale(screen.catalog, entries, transition, height = scaleHeight,
                            loupeEnabled = canSelect && transition.phase in listOf(TuningPhase.Idle, TuningPhase.SeekIncomplete)
                                && transition.targetKhz == null && screen.dataIssue !in listOf(DataIssue.LoadFailed, DataIssue.SaveFailed),
                            windowWidth = windowWidth, select = ::selectCatalog, playing = playing,
                            play = { if (canPlay) send(playAction) }, marker = state.settings.scaleMarker)
                    }
                    Row(Modifier.fillMaxWidth().height(memoryHeight), horizontalArrangement = Arrangement.spacedBy(memoryGap)) {
                        var choosing by remember(region, selection) { mutableStateOf(false) }
                        Box {
                            Control("Подборка: ${selection ?: "—"}", Control.ActivateSelection in state.enabled, {
                                if (blocked) send(RadioAction.CancelParkingTaps)
                                choosing = !choosing
                            },
                                Modifier.width(switcherWidth).height(memoryHeight - memoryUnderlay), label = EfirLabel.Switcher,
                                panelScale = cardScale)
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
                            }, Modifier.weight(1f).fillMaxHeight(), memoryHeight - memoryUnderlay,
                                panelDp(185).coerceAtLeast(136.dp), memoryGap, cardScale)
                        }
                    }
                    Column(Modifier.fillMaxWidth().weight(1f)) {
                        val headingStyle = designTextStyle("efirLabel", colors["muted"])
                            .copy(fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight(550)).scaled(cardScale)
                        Row(Modifier.fillMaxWidth().height(heading).padding(top = panelDp(2)),
                            horizontalArrangement = Arrangement.spacedBy(plateGap)) {
                            BasicText("Справочник", style = headingStyle, maxLines = 1)
                            Spacer(Modifier.weight(1f))
                            if (regionName != null) {
                                BasicText("$regionName · FM", Modifier.widthIn(max = centerWidth / 2),
                                    style = headingStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (screen.catalog.isEmpty()) {
                            BasicText("Нет Станций", style = designTextStyle("body", Muted))
                        } else {
                            StationCatalog(screen.catalog, entries, transition, canSelect, ::selectCatalog,
                                catalogColumns, plateHeight, plateGap, cardScale)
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
                    if (!connected) Control("Подключить приёмник", Control.RetryPermission in state.enabled, { send(RadioAction.RetryPermission) }, buttonModifier, recovery = true)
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
private fun RdsLine(line: AnnotatedString, style: TextStyle) {
    var widthPx by remember { mutableIntStateOf(0) }
    val width = with(LocalDensity.current) { widthPx.coerceAtLeast(1).toDp() }
    val gap = 24.dp
    val velocity = (width + gap) * (1000f / DesignTokens.number("motion.rdsMarqueeMs"))
    BasicText(line, Modifier.testTag("efir-rds").basicMarquee(
        iterations = DesignTokens.number("motion.rdsMarqueeRepeat").toInt(), spacing = MarqueeSpacing(gap),
        repeatDelayMillis = 0, initialDelayMillis = 0, velocity = velocity),
        style = style, softWrap = false, maxLines = 1, onTextLayout = { widthPx = it.size.width })
}

private fun androidx.compose.ui.text.TextStyle.scaled(scale: Float) =
    copy(fontSize = fontSize * scale, lineHeight = lineHeight * scale)

internal fun tokenDp(path: String) = DesignTokens.number(path).dp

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
private fun StationCatalog(stations: List<CatalogStationView>, entries: List<StationView>, transition: TuningView,
                           enabled: Boolean, select: (CatalogStationView) -> Unit, columns: Int,
                           height: Dp, gap: Dp, scale: Float) {
    val grid = rememberLazyGridState()
    val presetFrequencies = remember(entries) { entries.map { it.frequencyKhz }.toSet() }
    val active = transition.confirmed?.frequencyKhz
    val activeIndex = stations.indexOfFirst { it.frequencyKhz == active }
    val targetIndex = stations.indexOfFirst { it.frequencyKhz == transition.targetKhz }
    LaunchedEffect(activeIndex, stations, columns, height) {
        if (activeIndex >= 0) snapshotFlow { grid.layoutInfo.viewportSize }.collectLatest { viewport ->
            if (viewport.height > 0 && grid.layoutInfo.visibleItemsInfo.none {
                it.index == activeIndex && it.offset.y >= 0 && it.offset.y + it.size.height <= viewport.height
            }) grid.scrollToItem(activeIndex - activeIndex % columns)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Match the viewport to the row stride in pixels. The scroll bound at the last
        // row then leaves the preceding row whole, even at a fractional density.
        val viewportHeight = with(LocalDensity.current) {
            val row = height.roundToPx()
            val spacing = gap.roundToPx()
            val rows = (maxHeight.roundToPx() + spacing) / (row + spacing)
            if (rows == 0) maxHeight else (rows * (row + spacing) - spacing).toDp()
        }
        LazyVerticalGrid(columns = GridCells.Fixed(columns), state = grid,
            modifier = Modifier.height(viewportHeight).testTag("catalog-grid"),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap)) {
            itemsIndexed(stations, key = { _, station -> station.id }) { index, station ->
                StationPlate(station.name, station.frequencyKhz, null, transition, enabled,
                    { select(station) }, Modifier.height(height), scale,
                    duplicate = station.frequencyKhz in presetFrequencies,
                    secondary = (station.frequencyKhz == active && index != activeIndex) ||
                        (station.frequencyKhz == transition.targetKhz && index != targetIndex))
            }
        }
    }
}

@Composable
private fun StationRibbon(entries: List<StationView>, transition: TuningView,
                          connected: Boolean, select: (StationView) -> Unit, modifier: Modifier,
                          height: Dp, width: Dp, gap: Dp, scale: Float) {
    val list = rememberLazyListState()
    val target = transition.targetKhz?.takeIf { khz -> entries.any { it.frequencyKhz == khz } }
        ?: transition.confirmed?.frequencyKhz
    val density = LocalDensity.current
    val colors = LocalAppearanceColors.current
    val track = colors["edge"].copy(alpha = .52f)
    val thumb = colors["accentText"]
    LaunchedEffect(target, entries, width, gap, density) {
        val index = entries.indexOfFirst { it.frequencyKhz == target }
        if (index >= 0) {
            val itemWidth = with(density) { width.roundToPx() }
            val stride = itemWidth + with(density) { gap.roundToPx() }
            snapshotFlow {
                val layout = list.layoutInfo
                layout.viewportSize.width.takeIf { layout.visibleItemsInfo.firstOrNull()?.size == itemWidth }
            }.collectLatest { viewport ->
                if (viewport == null || viewport == 0) return@collectLatest
                val destination = (index * stride - (viewport - itemWidth) / 2).coerceAtLeast(0)
                list.animateScrollToItem(destination / stride, destination % stride)
            }
        }
    }
    // Refresh cached lazy item measurements when the scaled key dimensions change.
    key(width, height) {
        LazyRow(modifier.testTag("station-ribbon")
            .clip(RoundedCornerShape(8.dp * scale))
            .background(colors["ribbon"])
            .drawWithContent {
                drawContent()
                val stride = width.roundToPx() + gap.roundToPx()
                val total = stride * entries.size - gap.roundToPx()
                if (total > size.width) {
                    val fade = (55.dp * scale).toPx().coerceAtMost(size.width / 2)
                    val edge = ribbonShadow
                    val nearText = edge.copy(alpha = ribbonTextShade)
                    drawRect(Brush.horizontalGradient(0f to edge.copy(alpha = .85f), .22f to edge.copy(alpha = .47f),
                        .48f to nearText, 1f to Color.Transparent, startX = 0f, endX = fade),
                        size = Size(fade, size.height))
                    drawRect(Brush.horizontalGradient(0f to Color.Transparent, .52f to nearText,
                        .78f to edge.copy(alpha = .47f), 1f to edge.copy(alpha = .85f),
                        startX = size.width - fade, endX = size.width),
                        topLeft = Offset(size.width - fade, 0f), size = Size(fade, size.height))
                    val position = list.firstVisibleItemIndex * stride + list.firstVisibleItemScrollOffset
                    val stroke = (3.dp * scale).toPx()
                    val y = size.height - stroke / 2
                    drawLine(track, Offset(0f, y),
                        Offset(size.width, y), strokeWidth = stroke)
                    drawLine(thumb, Offset(size.width * position / total, y),
                        Offset(size.width * (position + size.width) / total, y), strokeWidth = stroke)
                }
            }, state = list, horizontalArrangement = Arrangement.spacedBy(gap)) {
            itemsIndexed(entries, key = { _, it -> "${it.frequencyKhz}" }) { index, entry ->
                StationPlate(entry.name, entry.frequencyKhz, index + 1, transition, connected, { select(entry) },
                    Modifier.width(width).height(height), scale)
            }
        }
    }
}

@Composable
private fun StationPlate(name: String?, frequencyKhz: Int, number: Int?, transition: TuningView, connected: Boolean,
                         select: () -> Unit, modifier: Modifier, scale: Float, duplicate: Boolean = false,
                         secondary: Boolean = false) {
    val current = !secondary && frequencyKhz == transition.confirmed?.frequencyKhz
    val target = !secondary && !current && frequencyKhz == transition.targetKhz
    val title = name?.takeIf { it.isNotBlank() } ?: "Без имени"
    val faded = current && transition.phase in listOf(TuningPhase.Unconfirmed, TuningPhase.Unresponsive, TuningPhase.Disconnected)
    Control(title, connected, select, modifier, selected = current || target, waiting = target,
        label = EfirLabel.Plate(frequencyText(frequencyKhz), number, duplicate),
        faded = faded, panelScale = scale)
}

private fun cardTextStyle(size: Int, weight: Int, color: Color, scale: Float) =
    designTextStyle("efirLabel", color).copy(fontSize = size.sp, lineHeight = (size * 1.14f).sp,
        fontWeight = FontWeight(weight)).scaled(scale)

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
    val panelKey = panelScale != null || settings
    val keyScale = panelScale ?: 1f
    val stationButton = edge && text.startsWith("Станция")
    val tokens = controlColorTokens(enabled && !faded, selected)
    val cardRadius = (if (panelKey) 8.dp else tokenDp("radius.$radius")) * keyScale
    val shape = RoundedCornerShape(cardRadius)
    val interactions = remember { MutableInteractionSource() }
    val interactionPressed by interactions.collectIsPressedAsState()
    val focused by interactions.collectIsFocusedAsState()
    var touching by remember { mutableStateOf(false) }
    val pressed = enabled && (touching || interactionPressed)
    val switcher = label == EfirLabel.Switcher
    val selectionOption = label == EfirLabel.SelectionOption
    val plate = label as? EfirLabel.Plate
    val catalogPlate = plate != null && plate.number == null
    val recessed = waiting || plate != null && selected
    val raisedKey = panelKey && !settings && !recessed
    val highlighted = settingsContent != null && selected && enabled && !settings
    val outlinedSelection = outlined && selected && enabled
    val foregroundToken = when {
        !enabled || faded -> "disabledText"
        waiting || plate?.duplicate == true && selected -> "text"
        highlighted || outlinedSelection && !panelKey -> "accentText"
        panelKey && playback != null -> "text"
        else -> tokens.foreground
    }
    val foreground = colors[foregroundToken]
    val background = when {
        highlighted -> colors["accentSoft"]
        waiting && enabled -> colors["surface2"]
        plate?.duplicate == true && selected && enabled && !faded -> colors["duplicate"]
        else -> colors[controlBackgroundToken(enabled, selected && playback == null,
            outlined = outlined && !panelKey, faded = faded)]
    }
    val ceramic = raisedKey && enabled && !faded
    Box(modifier.then(if (settings && settingsContent == null) Modifier.width(IntrinsicSize.Max) else Modifier)
        .defaultMinSize(minWidth = tokenDp("size.touch.min"), minHeight = tokenDp(if (settings) "size.settings.target" else "size.touch.min"))
        .graphicsLayer {
            if (pressed && plate == null) {
                scaleX = DesignTokens.number("state.pressed.scale")
                scaleY = scaleX
                translationY = tokenDp("state.pressed.offsetY").toPx()
            }
        }
        .then(if (ceramic && !pressed) Modifier.drawWithContent {
            val lip = 3.dp.toPx() * keyScale
            drawRoundRect(colors["shadow"], Offset(1.dp.toPx(), lip),
                size, CornerRadius(cardRadius.toPx()))
            drawContent()
        } else Modifier)
        .clip(shape)
        .then(when {
            ceramic && !pressed -> Modifier.ceramicSurface(background, colors, keyScale)
            plate != null && selected && !waiting && !plate.duplicate && enabled && !faded ->
                Modifier.selectedCeramic(colors)
            else -> Modifier.background(background, shape)
        })
        .then(when {
            recessed -> Modifier
            outlined -> Modifier.border(tokenDp("line.stroke"),
                colors[if ((outlinedSelection || panelKey) && enabled) "accentText" else "edge"], shape)
            panelKey || settings -> Modifier.border(1.dp, colors["edge"], shape)
            else -> Modifier
        })
        .then(if (highlighted) Modifier.border(tokenDp("line.stroke"), foreground, shape) else Modifier)
        .drawWithContent {
            if (recessed || pressed) {
                val depth = 7.dp.toPx() * keyScale
                drawRect(Brush.verticalGradient(listOf(colors["shadow"], Color.Transparent), endY = depth),
                    size = Size(size.width, depth))
                val lip = 2.dp.toPx() * keyScale
                drawRect(Color.White.copy(alpha = if (waiting) .15f else .24f),
                    topLeft = Offset(0f, size.height - lip),
                    size = Size(size.width, lip))
            }
            if (pressed) drawRect(pressedCeramic(colors))
            drawContent()
            if (focused || pressed && !waiting) {
                val ring = tokenDp(if (focused) "line.focus" else "state.pressed.ring").toPx()
                val inset = if (focused) 4.dp.toPx() else ring / 2
                drawRoundRect(foreground, topLeft = Offset(inset, inset),
                    size = Size(size.width - inset * 2, size.height - inset * 2),
                    cornerRadius = CornerRadius((cardRadius.toPx() - inset).coerceAtLeast(0f)),
                    style = Stroke(ring))
            }
        }
        .semantics {
            this.selected = if (label is EfirLabel.Plate) selected && !waiting && !label.duplicate else selected
            if (label is EfirLabel.Plate) {
                if (waiting) stateDescription = "Ожидаем ответ"
                else if (selected && !faded) stateDescription = "Подтверждена"
            }
            if (description != null) contentDescription = description
            if (switcher) this.text = AnnotatedString(text)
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
        .padding(start = if (plate != null) 15.dp * keyScale else if (parkIcon || stationButton) 0.dp else if (playback != null) playbackPadding else tokenDp("space.plateGap"),
            end = if (catalogPlate) 11.dp * keyScale else if (parkIcon || stationButton) 0.dp else if (playback != null) playbackPadding else tokenDp("space.plateGap")),
        contentAlignment = Alignment.Center) {
        if (settingsContent != null) settingsContent(foreground)
        else if (playback != null) Row(Modifier.clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(playbackIconGap * keyScale), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.Canvas(Modifier.size(playbackIconSize * keyScale)) {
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
            BasicText(icon, style = designTextStyle("band", foreground)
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
                val stroke = Stroke(2f * unit)
                drawRoundRect(foreground, topLeft = Offset(unit, unit),
                    size = Size(size.width - 2 * unit, size.height - 2 * unit),
                    cornerRadius = CornerRadius(8f * unit), style = stroke)
                val p = androidx.compose.ui.graphics.Path().apply {
                    moveTo(14f * unit, 26f * unit)
                    lineTo(14f * unit, 10f * unit)
                    lineTo(20f * unit, 10f * unit)
                    cubicTo(28f * unit, 10f * unit, 28f * unit, 20f * unit, 20f * unit, 20f * unit)
                    lineTo(14f * unit, 20f * unit)
                }
                drawPath(p, foreground, style = Stroke(3f * unit))
            }
            if (parkShowLabel) {
                val largeText = LocalDensity.current.fontScale > 1f
                val labelSize = if (largeText) 19 else 21
                BasicText(text, Modifier.width((if (largeText) 112.dp else 94.dp) * keyScale),
                    style = cardTextStyle(labelSize, 600, foreground, keyScale).copy(textAlign = TextAlign.Center),
                    maxLines = 1, softWrap = false)
            }
        } else if (switcher) {
            Column(Modifier.clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp * keyScale)) {
                BasicText("Подборка ▾", style = cardTextStyle(17, 550,
                    if (enabled) colors["muted"] else foreground, keyScale), maxLines = 1)
                BasicText(text.substringAfter(": "), style = cardTextStyle(19, 600, foreground, keyScale),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else if (plate != null) {
            val digits = cardTextStyle(19, 500, foreground, keyScale)
            if (catalogPlate) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp * keyScale)) {
                    BasicText(text, Modifier.weight(1f), style = cardTextStyle(20, 580, foreground, keyScale),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicText(plate.frequency, style = digits, maxLines = 1, softWrap = false)
                }
            } else {
                val number = requireNotNull(plate.number)
                val prefix = number.toString().padStart(2, '0') + " · "
                Column(Modifier.fillMaxWidth().clearAndSetSemantics {
                    this[androidx.compose.ui.semantics.SemanticsProperties.Text] =
                        listOf(AnnotatedString("$number · $text"), AnnotatedString(plate.frequency))
                }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp * keyScale)) {
                    BasicText(text, style = cardTextStyle(23, 580, foreground, keyScale),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicText(prefix + plate.frequency, style = digits, maxLines = 1)
                }
            }
        } else BasicText(text, modifier = when {
            settings -> Modifier.fillMaxWidth()
            selectionOption -> Modifier.padding(vertical = tokenDp("space.plateGap"))
            else -> Modifier
        },
            style = (if (settings) designSettingsTextStyle("settingsBody", foreground)
                else designTextStyle(when {
                    selectionOption -> "efirSelection"
                    recovery -> "cardTitle"
                    panelKey -> "band"
                    else -> "button"
                }, foreground)).scaled(keyScale).let {
                if (settings) it.copy(textAlign = TextAlign.Start) else it
            },
            maxLines = when {
                selectionOption -> Int.MAX_VALUE
                settings -> Int.MAX_VALUE
                else -> 3
            }, overflow = TextOverflow.Ellipsis)
    }
}
