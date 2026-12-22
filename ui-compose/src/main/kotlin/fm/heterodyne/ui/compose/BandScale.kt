package fm.heterodyne.ui.compose

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import fm.heterodyne.ui.contract.*
import kotlin.math.roundToInt

@Composable
internal fun BandScale(
    stations: List<CatalogStationView>, entries: List<StationView>, transition: TuningView,
    modifier: Modifier = Modifier,
    loupeEnabled: Boolean = false,
    windowWidth: Float = 1100f,
    select: (CatalogStationView) -> Unit = {},
    marker: ScaleMarker = ScaleMarker.Pin,
    playing: Boolean = false,
    height: Dp = 145.dp,
    play: () -> Unit = {},
) {
    val confirmed = transition.confirmed
    val cursor = scaleCursor(confirmed, transition.saved, transition.phase)
        ?.takeUnless { transition.confirmed == null && transition.targetKhz != null }
    val cursorFraction = cursor?.let {
        val fraction = bandFraction(it.frequencyKhz)
        if (confirmed == null) rememberUpdatedState(fraction)
        else animateFloatAsState(
            fraction,
            animationSpec = tween(
                DesignTokens.number("motion.scaleCursorMs").toInt(),
                easing = CubicBezierEasing(.27f, .75f, .32f, 1f),
            ),
            label = "Confirmed FM cursor",
        )
    }
    val showScale = cursor != null || transition.targetKhz != null
    val colors = LocalAppearanceColors.current
    val density = LocalDensity.current
    val enabled = loupeEnabled && confirmed != null && stations.isNotEmpty()
    val currentSelect by rememberUpdatedState(select)
    val currentPlaying by rememberUpdatedState(playing)
    val currentPlay by rememberUpdatedState(play)
    var preview by remember(enabled, stations, transition) { mutableStateOf<CatalogStationView?>(null) }
    var cancelled by remember(enabled, stations, transition) { mutableStateOf(false) }
    var keyboardTarget by remember(enabled, stations, confirmed?.frequencyKhz) { mutableStateOf<CatalogStationView?>(null) }
    var keyboardFocused by remember { mutableStateOf(false) }
    val orderedStations = remember(stations) { stations.sortedBy { it.frequencyKhz } }
    fun release(candidate: CatalogStationView?, wasCancelled: Boolean) {
        val selection = loupeRelease(candidate, wasCancelled, confirmed)
        if (selection != null) currentSelect(selection)
        else if (!wasCancelled && !currentPlaying && candidate != null &&
            candidate.frequencyKhz == confirmed?.frequencyKhz) currentPlay()
    }
    val inset = with(density) { 45.dp.toPx() }
    val frame = RoundedCornerShape(10.dp)
    val dark = colors.theme == ResolvedTheme.Dark
    val ink = colors["ruler"]
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = designTextStyle("label", ink).copy(
        fontSize = (21 * (height / 145.dp).coerceAtLeast(.76f)).sp,
        lineHeight = (25 * (height / 145.dp).coerceAtLeast(.76f)).sp,
        shadow = if (dark) Shadow(ink.copy(alpha = .65f), blurRadius = with(density) { 3.dp.toPx() }) else null,
    )
    Box(modifier.zIndex(1f).fillMaxWidth().height(height).testTag("band-scale")
        .onFocusChanged {
            keyboardFocused = it.isFocused
            if (!it.isFocused) keyboardTarget = null
        }
        .onKeyEvent { event ->
            if (!enabled) return@onKeyEvent false
            when (event.key) {
                Key.DirectionLeft, Key.DirectionRight -> {
                    if (event.type == KeyEventType.KeyDown && preview == null) {
                        val frequency = keyboardTarget?.frequencyKhz ?: requireNotNull(confirmed).frequencyKhz
                        val next = if (event.key == Key.DirectionLeft) {
                            orderedStations.lastOrNull { it.frequencyKhz < frequency }
                        } else {
                            orderedStations.firstOrNull { it.frequencyKhz > frequency }
                        }
                        if (next != null) keyboardTarget = next
                    }
                    true
                }
                Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> {
                    if (event.type == KeyEventType.KeyUp && keyboardFocused && preview == null) {
                        val candidate = keyboardTarget
                        keyboardTarget = null
                        release(candidate, wasCancelled = false)
                    }
                    true
                }
                Key.Escape -> {
                    val hadPreview = keyboardTarget != null || preview != null
                    keyboardTarget = null
                    preview = null
                    hadPreview
                }
                else -> false
            }
        }
        .focusable(enabled)
        .pointerInput(enabled, stations, transition, inset) {
            if (enabled) awaitEachGesture {
                val down = awaitFirstDown()
                keyboardTarget = null
                fun update(x: Float, y: Float) {
                    preview = nearestLoupeStation(stations, (x - inset) / (size.width - 2 * inset).coerceAtLeast(1f))
                    cancelled = isLoupeCancelled(y, size.height.toFloat())
                }
                update(down.position.x, down.position.y)
                down.consume()
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (preview == null) break // Escape cancels the rest of the held gesture.
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        update(change.position.x, change.position.y)
                        change.consume()
                        if (!change.pressed) {
                            release(preview, cancelled)
                            break
                        }
                    }
                } finally { preview = null; cancelled = false }
            }
        }
        .semantics {
            contentDescription = "Шкала диапазона ${if (showScale) "FM" else "—"}"
            keyboardTarget?.let { stateDescription = "Цель ${frequencyText(it.frequencyKhz)} МГц. Enter для перехода" }
        }) {
        Spacer(Modifier.matchParentSize().glassBezelShadow(colors).clip(frame).glassDial(colors))
        preview?.let { station ->
            val count = DesignTokens.number(if (windowWidth < DesignTokens.number("breakpoint.narrowLoupeWidth"))
                "size.loupe.stationsNarrow" else "size.loupe.stations").toInt()
            Loupe(stations, entries, station, cancelled, count, Modifier.fillMaxWidth().offset(y = -(
                tokenDp("size.loupe.height") + tokenDp("size.loupe.gapToScale"))))
        }
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 45.dp)) {
            val width = constraints.maxWidth.toFloat()
            val visiblePreview = preview?.takeUnless { cancelled }
            val frequencies = (stations.map { it.frequencyKhz } +
                listOfNotNull(cursor?.frequencyKhz, visiblePreview?.frequencyKhz, transition.targetKhz)).distinct()
            fun markWidth(frequency: Int, preferred: Float, highlighted: Boolean): Float =
                scaleMarkWidth(frequency, frequencies, width, preferred, highlighted)
            val rulerLabelTop = height * (53f / 145f)
            val raisedMarkerTop = 3.dp
            val markerScale = ((rulerLabelTop - raisedMarkerTop - 2.dp) /
                tokenDp("size.scale.marker.height")).coerceAtMost(1f)
            fun markerPosition(fraction: Float): Modifier {
                val isPin = marker == ScaleMarker.Pin
                val top = if (isPin) height * (7f / 145f) else raisedMarkerTop
                val position = Modifier.offset {
                    val markerWidth = tokenDp("size.scale.marker.width").toPx()
                    IntOffset((fraction * width - markerWidth / 2).roundToInt(), top.roundToPx())
                }
                if (isPin) return position
                // Keep the entire shape above the digits and scale around its frequency.
                return position.graphicsLayer {
                    transformOrigin = TransformOrigin(.5f, 0f)
                    scaleX = markerScale
                    scaleY = markerScale
                }
            }
            Canvas(Modifier.fillMaxSize()) {
                val baseline = size.height * (118f / 145f)
                fun line(x: Float, y: Float, length: Float, stroke: Float, alpha: Float = 1f) {
                    if (dark) {
                        drawLine(ink.copy(alpha = .16f * alpha), Offset(x, y), Offset(x, y + length), stroke + 2.dp.toPx())
                    }
                    drawLine(ink.copy(alpha = alpha), Offset(x, y), Offset(x, y + length), stroke)
                }
                drawLine(ink, Offset(0f, baseline), Offset(size.width, baseline), 1.dp.toPx())
                for (frequency in 87500..108000 step 100) {
                    val major = frequency == 87500 || frequency % 1000 == 0
                    val length = when {
                        major -> 35f
                        frequency % 500 == 0 -> 23f
                        else -> 12f
                    }
                    line(bandFraction(frequency) * size.width, baseline, -size.height * length / 145f,
                        (if (major) 2.dp else 1.dp).toPx())
                }
                stations.forEach { station ->
                    if (station.frequencyKhz == confirmed?.frequencyKhz) return@forEach
                    val preset = entries.any { it.frequencyKhz == station.frequencyKhz }
                    val x = bandFraction(station.frequencyKhz) * size.width
                    line(x, baseline, size.height * (if (preset) 10f else 5f) / 145f,
                        markWidth(station.frequencyKhz, (if (preset) 4.dp else 2.dp).toPx(), false),
                        if (preset) 1f else .78f)
                }
            }
            val candidates = scaleFrequencyLabels().map { (frequency, label) ->
                val layout = textMeasurer.measure(label, labelStyle, maxLines = 1)
                val center = bandFraction(frequency) * width
                Triple(label, center - layout.size.width / 2f, center + layout.size.width / 2f)
            }
            val gap = with(density) { 6.dp.toPx() }
            val last = candidates.last()
            val rulerLabels = buildList {
                var previousRight = -Float.MAX_VALUE
                for (candidate in candidates.dropLast(1)) {
                    val (_, left, right) = candidate
                    if (left < previousRight + gap || right + gap > last.second) continue
                    add(candidate)
                    previousRight = right
                }
                add(last)
            }
            for ((label, left) in rulerLabels) {
                BasicText(label, Modifier.align(Alignment.TopStart)
                    .offset { IntOffset(left.roundToInt(), rulerLabelTop.roundToPx()) },
                    style = labelStyle, maxLines = 1)
            }
            val rulerLabelHeight = textMeasurer.measure(last.first, labelStyle, maxLines = 1).size.height
            fun stripePosition(fraction: Float, markWidth: Float, markHeight: Dp, bottomAligned: Boolean = false): Modifier {
                val left = (fraction * width - markWidth / 2).roundToInt()
                val alignment = if (bottomAligned) Alignment.BottomStart else Alignment.CenterStart
                val position = Modifier.align(alignment)
                    .offset { IntOffset(left, 0) }
                    .width(with(density) { markWidth.toDp() }).height(markHeight)
                if (rulerLabels.none { (_, labelLeft, labelRight) ->
                        left <= labelRight + 1 && left + markWidth >= labelLeft - 1
                    }) return position
                // Leave the ruler digits visible when a stripe or its outline crosses their row.
                return position.drawWithContent {
                    val remaining = height.roundToPx() - markHeight.roundToPx()
                    val stripeTop = if (bottomAligned) remaining else (remaining / 2f).roundToInt()
                    val top = (rulerLabelTop.roundToPx() - stripeTop).toFloat()
                    clipRect(top = top, bottom = top + rulerLabelHeight, clipOp = ClipOp.Difference) {
                        this@drawWithContent.drawContent()
                    }
                }
            }
            val target = (visiblePreview ?: keyboardTarget)?.frequencyKhz ?: transition.targetKhz
            if (cursor != null && cursorFraction != null) {
                val cursorTarget = cursor.frequencyKhz
                val fraction = cursorFraction.value
                val faded = cursor.faded
                val stripeWidth = markWidth(cursorTarget,
                    with(density) { tokenDp("size.scale.confirmed.0").toPx() }, true)
                if (marker == ScaleMarker.Stripe) {
                    val scaleHeight = height
                    val targetHeight = tokenDp("size.scale.preview.1")
                    val targetWidth = with(density) { tokenDp("size.scale.preview.0").toPx() }
                    val crossingMark = fraction != bandFraction(cursorTarget) && frequencies.any {
                        it != cursorTarget && kotlin.math.abs(bandFraction(it) - fraction) * width < (stripeWidth + targetWidth) / 2
                    }
                    // Route the moving stripe below the center marks while their horizontal bounds intersect.
                    val visibleHeight = if (crossingMark) (scaleHeight - targetHeight) / 2 else tokenDp("size.scale.confirmed.1")
                    Box(stripePosition(fraction, stripeWidth, visibleHeight, bottomAligned = crossingMark)
                        .background(colors[if (faded) "disabledText" else "accent"])
                        .testTag("band-scale-confirmed-stripe")
                        .semantics { contentDescription = "${if (transition.confirmed == null) "Сохранённая" else "Подтверждённая"} Станция ${frequencyText(cursorTarget)}" })
                    val sliderWidth = minOf(with(density) { tokenDp("size.scale.slider").toPx() }, stripeWidth / 2)
                    Box(stripePosition(fraction, sliderWidth, if (crossingMark) visibleHeight else scaleHeight, bottomAligned = true)
                        .zIndex(1f)
                        .background(colors[if (faded) "disabledText" else "accent"]).testTag("band-scale-marker")
                        .semantics { contentDescription = "${if (transition.confirmed == null) "Сохранённая" else "Подтверждённая"} частота ${frequencyText(cursorTarget)}" })
                } else {
                    ScaleMarkerShape(marker, cursorTarget, false, faded,
                        markerPosition(fraction).testTag("band-scale-marker"), saved = confirmed == null, scaleHeight = height)
                }
                if (transition.confirmed != null && marker == ScaleMarker.Stripe) {
                    val frequency = frequencyText(cursorTarget)
                    val style = designTextStyle("label", colors[if (faded) "disabledText" else "accentText"])
                    val textSize = textMeasurer.measure(frequency, style, maxLines = 1).size
                    BasicText(frequency, Modifier.offset {
                        val center = fraction * width
                        val clearance = stripeWidth / 2 + 6.dp.toPx()
                        val y = minOf(16.dp.roundToPx(), rulerLabelTop.roundToPx() - textSize.height - 2.dp.roundToPx())
                            .coerceAtLeast(0)
                        var right = center + clearance
                        var left = center - clearance - textSize.width
                        val outlineTop = (height.roundToPx() - tokenDp("size.scale.preview.1").roundToPx()) / 2f
                        if (target != null && y + textSize.height > outlineTop) {
                            val outlineX = bandFraction(target) * width
                            val outlineClearance = tokenDp("size.scale.preview.0").toPx() / 2 + 2.dp.toPx()
                            fun overlapsOutline(textLeft: Float) =
                                textLeft < outlineX + outlineClearance && textLeft + textSize.width > outlineX - outlineClearance
                            if (overlapsOutline(right)) right = outlineX + outlineClearance
                            if (overlapsOutline(left)) left = outlineX - outlineClearance - textSize.width
                        }
                        val x = if (right + textSize.width <= width) right else left.coerceAtLeast(0f)
                        IntOffset(x.roundToInt(), y)
                    }, style = style, maxLines = 1)
                }
            }
            if (target != null) {
                if (marker == ScaleMarker.Stripe) {
                    val targetWidth = markWidth(target, with(density) { tokenDp("size.scale.preview.0").toPx() }, true)
                    Box(stripePosition(bandFraction(target), targetWidth, tokenDp("size.scale.preview.1"))
                        .border(with(density) { minOf(1.dp.toPx(), targetWidth / 4).toDp() }, colors["accentText"])
                        .testTag("band-scale-preview-target")
                        .semantics { contentDescription = "${if (visiblePreview != null) "Цель Лупы" else "Цель"} ${frequencyText(target)}" })
                } else {
                    // Separate nearby flag labels without changing either frequency or touch geometry.
                    val flagShiftBeforeScalePx = if (marker == ScaleMarker.Flag && cursorFraction != null) {
                        val currentX = cursorFraction.value * width
                        val targetX = bandFraction(target) * width
                        val distance = with(density) { tokenDp("size.scale.marker.flagWidth").toPx() * markerScale + 4.dp.toPx() }
                        val right = currentX + distance
                        val left = currentX - distance
                        when {
                            targetX !in left..right -> 0
                            left < 0 || targetX >= currentX && right <= width -> ((right - targetX) / markerScale).roundToInt()
                            else -> ((left - targetX) / markerScale).roundToInt()
                        }
                    } else 0
                    ScaleMarkerShape(marker, target, true, false,
                        markerPosition(bandFraction(target)).testTag("band-scale-preview-target"), flagShiftPx = flagShiftBeforeScalePx, scaleHeight = height)
                }
            }
        }
        if (enabled && keyboardFocused) {
            Spacer(Modifier.matchParentSize().padding(9.dp)
                .border(tokenDp("line.focus"), colors["accentText"], RoundedCornerShape(6.dp)))
        }
    }
}
