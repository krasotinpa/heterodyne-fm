package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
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
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.roundToInt

private val Background: Color @Composable get() = LocalAppearanceColors.current["bg"]
private val Accent: Color @Composable get() = LocalAppearanceColors.current["accentText"]
private val Muted: Color @Composable get() = LocalAppearanceColors.current["muted"]

internal fun frequencyText(khz: Int) = "${khz / 1000},${khz % 1000 / 100}"

/** Opt-in presentation experiment for synthetic snapshots in UI Sandbox. */
val LocalStaticRdsPreview = staticCompositionLocalOf { false }

/** Static content for the synthetic Sandbox scene. The product leaves the reserve empty. */
val LocalTravelSticker = staticCompositionLocalOf<(@Composable (Dp) -> Unit)?> { null }

@Composable
internal fun EfirScreen(state: RadioUiState, send: (RadioAction) -> Unit, rejected: RejectReason? = null) {
    val blocked = state.moving && state.settings.gpsLock
    val screen = state.stations
    val region = screen.activeRegionId
    val selection = screen.activeSelectionName
    val entries = screen.selections.firstOrNull { it.name == selection }?.entries.orEmpty()
    val transition = state.tuning
    // Reception updates must not restart a held loupe gesture or the seek timer.
    val controlTuning = transition.copy(reception = null)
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
        val verticalInset = inset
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
        val sideKeyWidth = if (maxWidth >= 1024.dp && maxWidth < 1200.dp) sideWidth.coerceAtLeast(94.dp) else sideWidth
        // At 1024 dp the reference widens the keys by borrowing from their gutter.
        val bodyGap = gap + sideWidth - sideKeyWidth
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
        val density = LocalDensity.current
        val wideScale = scale.coerceAtLeast(1f)
        val compact = maxWidth < 1200.dp
        val short = maxWidth < 1024.dp
        val minimumTarget = maxOf(48.dp, with(density) { 48.toDp() })
        val keyHeight = (if (compact) 76.dp else panelDp(80)).coerceAtLeast(maxOf(76.dp, minimumTarget))
        val narrow = maxWidth < 800.dp
        val keyWidth = if (narrow) (maxWidth / 10).coerceIn(minimumTarget, keyHeight) else keyHeight
        val seekWidth = when {
            narrow -> keyWidth * 2
            compact -> 160.dp
            else -> 172.dp * wideScale
        }.coerceAtLeast(minimumTarget * 2)
        val keyGap = 6.dp * wideScale
        val titleGap = (if (narrow) 8.dp else 14.dp) * wideScale
        val titleInset = (if (narrow) 8.dp else 12.dp) * wideScale
        val headerSidePadding = (if (narrow) 4.dp else 6.dp) * wideScale
        val textWidth = maxWidth - (inset + headerSidePadding + keyWidth + keyGap) * 2 -
            seekWidth - titleGap * 3 - titleInset - 2.dp
        val edgeStepHeight = when {
            short -> 89.dp
            compact -> 92.dp
            else -> 110.dp * wideScale
        }
        val engravingHeight = if (large) 68.dp else 56.dp
        val readoutWidth = when {
            displayed == null -> 100.dp
            compact && large -> 294.dp
            compact -> 226.dp
            large -> 354.dp * wideScale
            else -> 268.dp * wideScale
        }.let { preferred ->
            // In a narrow window allow a smaller readout before taking space from the title or the keys.
            if (narrow) minOf(preferred, maxWidth / 4, (textWidth - 48.dp).coerceAtLeast(0.dp)) else preferred
        }
        val textMeasurer = rememberTextMeasurer()
        val titleSize = (if (short && large && reason != null) 35 else if (compact) 29 else 34) * wideScale
        val titleStyle = designTextStyle("efirTitle", colors["text"]).copy(fontSize = titleSize.sp,
            lineHeight = (titleSize * 1.16f).sp, letterSpacing = (-.035f).em)
        val rdsStyle = designTextStyle("efirStatus", colors["accentText"]).let {
            if (short && large) it.copy(fontSize = 25.sp, lineHeight = 27.sp) else it
        }
        val status = reason ?: operation
            ?: "Запуск…".takeIf { state.playback.status == PlaybackStatus.Starting } ?: regionName
            ?: if (screen.loaded && region == null) "Город не выбран" else "—"
        val statusSize = (if (reason == null || short && large) 21 else 24) * wideScale
        val statusStyle = designTextStyle(if (reason != null) "efirReason" else "efirStatus", when {
            reason != null -> colors["danger"]
            transition.phase == TuningPhase.Waiting || transition.phase == TuningPhase.Seeking -> Accent
            else -> Muted
        }).copy(fontSize = statusSize.sp, lineHeight = (statusSize * 1.16f).sp)
        val free = textWidth - readoutWidth
        val preferredReserve = when {
            short -> 0.dp
            compact -> 193.dp
            else -> 259.dp * wideScale
        }
        // Keep a useful text column before giving spare width to the sticker.
        val reserve = preferredReserve.coerceAtMost(free - 160.dp)
            .takeIf { it >= 193.dp && !large && reason == null && actionError == null } ?: 0.dp
        val statusSizePx = textMeasurer.measure(status, statusStyle, maxLines = 1).size
        val separateStatus = with(density) { statusSizePx.width.toDp() } > free - reserve
        val topHeight = maxOf(
            if (short) 98.dp else if (compact) 100.dp else panelDp(117),
            keyHeight + if (state.diagnostics.developerEnabled) 34.dp else 8.dp,
        ) + if (separateStatus && !short && state.diagnostics.developerEnabled) 18.dp else 0.dp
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
        val edgeTop = when {
            short -> 125.dp
            compact -> 129.dp
            else -> panelDp(153)
        }
        val edgeInset = (edgeTop - verticalInset - topHeight - spacing).coerceAtLeast(0.dp)
        val edgeModifier = Modifier.fillMaxHeight().width(sideKeyWidth).padding(top = edgeInset)
        @Composable fun Status(modifier: Modifier = Modifier) {
            BoxWithConstraints(modifier) {
                val text = if (reason == null && operation == null && regionName != null &&
                    state.playback.status == PlaybackStatus.Playing
                ) {
                    val onAir = "$status · Эфир"
                    val measurement = rememberTextMeasurer().measure(onAir, statusStyle, maxLines = 1,
                        constraints = Constraints(maxWidth = constraints.maxWidth))
                    if (measurement.hasVisualOverflow) status else onAir
                } else status
                BasicText(text, Modifier.testTag("efir-status").semantics {
                    liveRegion = LiveRegionMode.Polite
                    if (state.disabledReason == DisabledReason.Unconfirmed) stateDescription = "Перестройка не подтверждена"
                }, style = statusStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            Box(Modifier.fillMaxWidth().height(topHeight).testTag("efir-topbar")
                .drawWithContent {
                    drawContent()
                    val y = size.height + 3.dp.toPx()
                    drawLine(colors["shadow"], Offset(-inset.toPx(), y),
                        Offset(size.width + inset.toPx(), y), 1.dp.toPx())
                    drawLine(Color.White.copy(alpha = if (colors.theme == ResolvedTheme.Light) .72f else .10f),
                        Offset(-inset.toPx(), y + 1.dp.toPx()), Offset(size.width + inset.toPx(), y + 1.dp.toPx()))
                }) {
                Row(Modifier.fillMaxSize().padding(horizontal = headerSidePadding),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(titleGap)) {
                    val signalLevel = Feature.SignalLevel in state.receiver.features
                    val hasIndicator = signalLevel || Feature.FmQuality in state.receiver.features
                    val statusHeight = if (separateStatus) with(density) { statusSizePx.height.toDp() } else 0.dp
                    val preferredSize = (when {
                        narrow -> (windowWidth * .065f).coerceIn(26f, 52f)
                        large && separateStatus -> if (compact) 66f else 82f
                        compact -> 62f
                        else -> 76f
                    }) * wideScale
                    val textOffset = if (separateStatus) (-14 * wideScale).dp else 0.dp
                    val frequencyInk = if (faded) colors["disabledText"] else colors["readout"]
                    val digits = displayed?.frequencyKhz?.let(::frequencyText) ?: "—"
                    val readout = designTextStyle("freq", frequencyInk)
                        .copy(fontSize = preferredSize.sp, lineHeight = preferredSize.sp)
                    // Measure the actual line before reserving the gap, segments and status clearance.
                    val frequencySize = if (hasIndicator) with(density) {
                        val height = textMeasurer.measure(digits, readout, maxLines = 1).size.height
                        val availableHeight = (topHeight - statusHeight - 16.dp * wideScale).toPx()
                        preferredSize * (availableHeight / height).coerceIn(.4f, 1f)
                    } else preferredSize
                    Column(Modifier.width(readoutWidth).offset(y = if (hasIndicator) -statusHeight / 2 else textOffset)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp * wideScale)) {
                            BasicText(digits,
                                Modifier.testTag("efir-frequency").alignByBaseline(), maxLines = 1,
                                style = readout.copy(fontSize = frequencySize.sp, lineHeight = frequencySize.sp, letterSpacing = (-.065f).em,
                                        shadow = if (!faded && colors.theme == ResolvedTheme.Dark) {
                                            Shadow(Color(0x44F6A12B), blurRadius = with(density) { 16.dp.toPx() })
                                        } else null))
                            if (displayed != null) {
                                BasicText("МГц", Modifier.alignByBaseline(), maxLines = 1,
                                    style = designTextStyle("efirStatus",
                                        frequencyInk)
                                        .copy(fontSize = ((if (narrow) 15f else if (compact) 19f else 23f) * wideScale).sp,
                                            lineHeight = (26f * wideScale).sp, fontWeight = FontWeight.SemiBold,
                                            letterSpacing = (-.04f).em))
                            }
                        }
                        if (hasIndicator) {
                            val level = transition.reception?.level?.takeIf {
                                state.settings.showReception && connected && confirmed != null &&
                                    transition.targetKhz == null && transition.phase != TuningPhase.Seeking
                            }
                            Spacer(Modifier.height(7.dp * wideScale))
                            ReceptionIndicator(level, if (signalLevel) "Уровень сигнала" else "Качество приёма", wideScale)
                        }
                    }
                    Column(Modifier.weight(1f).offset(y = textOffset)
                        .drawWithContent {
                            drawContent()
                            drawRect(colors["edge"], size = Size(2.dp.toPx(), size.height))
                        }
                        .padding(start = titleInset + 2.dp)) {
                        StationName(catalogName ?: displayed?.name?.takeIf { it.isNotBlank() }
                            ?: if (displayed == null) "Частота не выбрана" else "Частота вне Подборки",
                            (if (displayed == null) rdsStyle else titleStyle)
                                .copy(color = colors[if (saved) "disabledText" else "text"]))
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
                    Box(Modifier.size(reserve, keyHeight).testTag("traveller-reserve"),
                        contentAlignment = Alignment.Center) {
                        if (reserve > 0.dp && !separateStatus) LocalTravelSticker.current?.invoke(reserve)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(keyGap), verticalAlignment = Alignment.CenterVertically) {
                        PlaybackKey(state.playback.status, canPlay,
                            { send(playAction) }, Modifier.size(keyWidth, keyHeight).then(interrupt), wideScale)
                        Box(Modifier.size(seekWidth, keyHeight).testTag("seek-group")) {
                            DeveloperBadge(state.diagnostics.developerEnabled,
                                Modifier.align(Alignment.TopCenter).offset(y = (-29).dp).zIndex(1f))
                            if (Feature.Seek in state.receiver.features && !blocked) {
                                val enabled = Control.Seek in state.enabled
                                SearchKeyFace(enabled, connected && transition.phase == TuningPhase.Seeking,
                                    large, wideScale, Modifier.fillMaxSize()) {
                                    for (direction in listOf(Direction.Down, Direction.Up)) {
                                        SeekControl(direction, controlTuning, connected, enabled, { send(RadioAction.Seek(direction)) },
                                            Modifier.weight(1f).fillMaxHeight(), wideScale)
                                    }
                                }
                            }
                        }
                        ParkingKey(Control.EnterParking in state.enabled, blocked, { send(RadioAction.EnterParking) },
                            Modifier.size(keyWidth, keyHeight), wideScale)
                    }
                }
                if (separateStatus) Status(Modifier.align(Alignment.BottomStart).padding(horizontal = headerSidePadding))
            }
            Row(Modifier.weight(1f).testTag("efir-body").then(interrupt), horizontalArrangement = Arrangement.spacedBy(bodyGap)) {
                EdgeControls(Direction.Down, state.enabled, send, state.diagnostics.buildVersion,
                    edgeModifier, edgeStepHeight, engravingHeight, compact, large, wideScale)
                Column(Modifier.weight(1f).fillMaxHeight().testTag("efir-center"),
                    verticalArrangement = Arrangement.spacedBy(spacing)) {
                    Box(Modifier.fillMaxWidth().height(scaleHeight).zIndex(1f)) {
                        Spacer(Modifier.fillMaxWidth().height(spacing).offset(y = -spacing).testTag("spectrum-reserved"))
                        BandScale(screen.catalog, entries, controlTuning, height = scaleHeight,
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
                val editionLabel = LocalEditionPreview.current?.name ?: state.appEdition?.name
                EdgeControls(Direction.Up, state.enabled, send, editionLabel,
                    edgeModifier, edgeStepHeight, engravingHeight, compact, large, wideScale)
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

private const val STATION_NAME_PAUSE_MS = 3_000
private const val STATION_NAME_SCROLL_MS = 18_000
private const val STATION_NAME_CYCLE_MS = STATION_NAME_SCROLL_MS + 2 * STATION_NAME_PAUSE_MS

@Composable
private fun ReceptionIndicator(level: Int?, label: String, scale: Float) {
    val size = Modifier.fillMaxWidth().height(6.dp * scale)
    if (level == null) {
        Spacer(size)
        return
    }
    val colors = LocalAppearanceColors.current
    val accent = colors["accent"]
    val muted = androidx.compose.ui.graphics.lerp(colors["bg"], accent, .22f)
    Canvas(size.testTag("efir-reception").semantics { contentDescription = "$label · $level из 10" }) {
        val gap = minOf((4.dp * scale).toPx(), this.size.width / 20)
        val width = (this.size.width - gap * 9) / 10
        repeat(10) { index ->
            drawRoundRect(if (index < level) accent else muted, Offset(index * (width + gap), 0f),
                Size(width, this.size.height), CornerRadius((2.dp * scale).toPx()))
        }
    }
}

@Composable
private fun StationName(name: String, style: TextStyle) {
    val text = remember(name) { name.lineSequence().joinToString(" ") }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var overflows by remember { mutableStateOf(false) }
    var progress by remember(text) { mutableFloatStateOf(0f) }
    LaunchedEffect(text, overflows, lifecycle) {
        progress = 0f
        if (overflows) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val start = withInfiniteAnimationFrameMillis { it }
            try {
                while (true) {
                    progress = withInfiniteAnimationFrameMillis { now ->
                        val elapsed = (now - start) % STATION_NAME_CYCLE_MS
                        ((elapsed - STATION_NAME_PAUSE_MS).toFloat() / STATION_NAME_SCROLL_MS)
                            .coerceIn(0f, 1f)
                    }
                }
            } finally {
                progress = 0f
            }
        }
    }
    Layout(
        content = {
            BasicText(text, Modifier.testTag("efir-name"), style = style, softWrap = false, maxLines = 1)
        },
        modifier = Modifier.clipToBounds(),
    ) { measurables, constraints ->
        val label = measurables.single().measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
        val width = label.width.coerceIn(constraints.minWidth, constraints.maxWidth)
        val distance = (label.width - width).coerceAtLeast(0)
        overflows = width > 0 && distance > 0
        layout(width, label.height) {
            label.place(-(distance * progress).roundToInt(), 0)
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
                if (total > size.width && size.width > 0) {
                    val fade = (55.dp * scale).toPx().coerceAtMost(size.width / 2)
                    drawRect(Brush.horizontalGradient(listOf(ribbonEdgeShade, Color.Transparent),
                        startX = 0f, endX = fade), size = Size(fade, size.height))
                    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, ribbonEdgeShade),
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
                     faded: Boolean = false,
                     settings: Boolean = false, recovery: Boolean = false, panelScale: Float? = null,
                     settingsContent: (@Composable (Color) -> Unit)? = null) {
    val colors = LocalAppearanceColors.current
    val panelKey = panelScale != null || settings
    val keyScale = panelScale ?: 1f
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
        else -> tokens.foreground
    }
    val foreground = colors[foregroundToken]
    val background = when {
        highlighted -> colors["accentSoft"]
        waiting && enabled -> colors["surface2"]
        plate?.duplicate == true && selected && enabled && !faded -> colors["duplicate"]
        else -> colors[controlBackgroundToken(enabled, selected,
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
        .padding(start = if (plate != null) 15.dp * keyScale else tokenDp("space.plateGap"),
            end = if (catalogPlate) 11.dp * keyScale else tokenDp("space.plateGap")),
        contentAlignment = Alignment.Center) {
        if (settingsContent != null) settingsContent(foreground)
        else if (switcher) {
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
