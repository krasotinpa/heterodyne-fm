package fm.heterodyne.ui.compose

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    val inset = with(density) { 45.dp.toPx() }
    val frame = RoundedCornerShape(10.dp)
    val dark = colors.theme == ResolvedTheme.Dark
    val ink = bandScaleInk(colors)
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = designTextStyle("label", ink).copy(
        fontSize = (21 * (height / 145.dp).coerceAtLeast(.76f)).sp,
        lineHeight = (25 * (height / 145.dp).coerceAtLeast(.76f)).sp,
        shadow = if (dark) Shadow(ink.copy(alpha = .65f), blurRadius = with(density) { 3.dp.toPx() }) else null,
    )
    Box(modifier.zIndex(1f).fillMaxWidth().height(height).testTag("band-scale")
        .background(colors["surface"], frame)
        .border(3.dp, colors["edge"], frame)
        .pointerInput(enabled, stations, transition, inset) {
            if (enabled) awaitEachGesture {
                val down = awaitFirstDown()
                fun update(x: Float, y: Float) {
                    preview = nearestLoupeStation(stations, (x - inset) / (size.width - 2 * inset).coerceAtLeast(1f))
                    cancelled = isLoupeCancelled(y, size.height.toFloat())
                }
                update(down.position.x, down.position.y)
                down.consume()
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        update(change.position.x, change.position.y)
                        change.consume()
                        if (!change.pressed) {
                            val selection = loupeRelease(preview, cancelled, transition.confirmed)
                            if (selection != null) currentSelect(selection)
                            else if (!cancelled && !currentPlaying && preview?.let {
                                it.frequencyKhz == confirmed.frequencyKhz
                            } == true) currentPlay()
                            break
                        }
                    }
                } finally { preview = null; cancelled = false }
            }
        }
        .semantics { contentDescription = "Шкала диапазона ${if (showScale) "FM" else "—"}" }) {
        Canvas(Modifier.matchParentSize().clip(frame)) {
            val bottomCenter = Offset(size.width / 2, size.height)
            val radius = size.width * .42f
            scale(1f, size.height / radius, pivot = bottomCenter) {
                drawRect(
                    Brush.radialGradient(
                        listOf(ink.copy(alpha = .18f), Color.Transparent), center = bottomCenter, radius = radius,
                    ),
                    topLeft = Offset(0f, size.height - radius),
                    size = Size(size.width, radius),
                )
            }
            drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .54f), Color.Transparent),
                startY = 3.dp.toPx(), endY = 13.dp.toPx()))
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, ink.copy(alpha = .18f)),
                startY = size.height - 15.dp.toPx(), endY = size.height),
                topLeft = Offset(0f, size.height - 15.dp.toPx()), size = Size(size.width, 15.dp.toPx()))
        }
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
            fun markerPosition(fraction: Float) = Modifier.offset {
                val markerWidth = with(density) { tokenDp("size.scale.marker.width").toPx() }
                val top = with(density) {
                    (if (marker == ScaleMarker.Pin) height * (7f / 145f)
                    else height * (99f / 145f) - tokenDp("size.scale.marker.height")).toPx()
                }
                IntOffset((fraction * width - markerWidth / 2).roundToInt(), top.roundToInt())
            }
            Canvas(Modifier.fillMaxSize()) {
                val tickTop = size.height * (59f / 145f)
                fun line(x: Float, y: Float, length: Float, stroke: Float, alpha: Float = 1f) {
                    if (dark) {
                        drawLine(ink.copy(alpha = .13f * alpha), Offset(x, y), Offset(x, y + length), stroke + 5.dp.toPx())
                        drawLine(ink.copy(alpha = .24f * alpha), Offset(x, y), Offset(x, y + length), stroke + 2.dp.toPx())
                    }
                    drawLine(ink.copy(alpha = alpha), Offset(x, y), Offset(x, y + length), stroke)
                }
                for (frequency in 87500..108000 step 100) {
                    val major = frequency == 87500 || frequency % 1000 == 0
                    val length = when {
                        major -> 35f
                        frequency % 500 == 0 -> 23f
                        else -> 12f
                    }
                    line(bandFraction(frequency) * size.width, tickTop, size.height * length / 145f,
                        (if (major) 2.6.dp else 1.3.dp).toPx())
                }
                stations.forEach { station ->
                    if (station.frequencyKhz == confirmed?.frequencyKhz) return@forEach
                    val preset = entries.any { it.frequencyKhz == station.frequencyKhz }
                    val x = bandFraction(station.frequencyKhz) * size.width
                    line(x, size.height * (52f / 145f), -size.height * (if (preset) 18f else 9f) / 145f,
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
            var previousRight = -Float.MAX_VALUE
            for ((label, left, right) in candidates.dropLast(1)) {
                if (left < previousRight + gap || right + gap > last.second) continue
                BasicText(label, Modifier.align(Alignment.BottomStart)
                    .offset { IntOffset(left.roundToInt(), 0) }.padding(bottom = height * (15f / 145f)),
                    style = labelStyle, maxLines = 1)
                previousRight = right
            }
            BasicText(last.first, Modifier.align(Alignment.BottomStart)
                .offset { IntOffset(last.second.roundToInt(), 0) }.padding(bottom = height * (15f / 145f)),
                style = labelStyle, maxLines = 1)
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
                    Box(Modifier.align(if (crossingMark) Alignment.BottomStart else Alignment.CenterStart)
                        .offset { IntOffset((fraction * width - stripeWidth / 2).roundToInt(), 0) }
                        .width(with(density) { stripeWidth.toDp() }).height(visibleHeight)
                        .background(colors[if (faded) "disabledText" else "accent"])
                        .testTag("band-scale-confirmed-stripe")
                        .semantics { contentDescription = "${if (transition.confirmed == null) "Сохранённая" else "Подтверждённая"} Станция ${frequencyText(cursorTarget)}" })
                    // Draw the slider last so its full-height stem remains visible.
                    val sliderWidth = minOf(with(density) { tokenDp("size.scale.slider").toPx() }, stripeWidth / 2)
                    Box(Modifier.zIndex(1f).align(Alignment.BottomStart)
                        .offset { IntOffset((fraction * width - sliderWidth / 2).roundToInt(), 0) }
                        .width(with(density) { sliderWidth.toDp() }).height(if (crossingMark) visibleHeight else scaleHeight)
                        .background(colors[if (faded) "disabledText" else "accent"]).testTag("band-scale-marker")
                        .semantics { contentDescription = "${if (transition.confirmed == null) "Сохранённая" else "Подтверждённая"} частота ${frequencyText(cursorTarget)}" })
                } else {
                    ScaleMarkerShape(marker, cursorTarget, false, faded,
                        markerPosition(fraction).testTag("band-scale-marker"), saved = confirmed == null, scaleHeight = height)
                }
                if (transition.confirmed != null) {
                    // Keep the frequency inside the scale at both ends of the band.
                    if (marker == ScaleMarker.Stripe) Box(Modifier.fillMaxWidth().align(Alignment.TopStart), contentAlignment = androidx.compose.ui.BiasAlignment(fraction * 2 - 1, -1f)) {
                        BasicText(frequencyText(cursorTarget), style = designTextStyle("label", colors[if (faded) "disabledText" else "accentText"]))
                    }
                }
            }
            val target = visiblePreview?.frequencyKhz ?: transition.targetKhz
            if (target != null) {
                if (marker == ScaleMarker.Stripe) {
                    val targetWidth = markWidth(target, with(density) { tokenDp("size.scale.preview.0").toPx() }, true)
                    Box(Modifier.align(Alignment.CenterStart)
                        .offset { IntOffset((bandFraction(target) * width - targetWidth / 2).roundToInt(), 0) }
                        .width(with(density) { targetWidth.toDp() }).height(tokenDp("size.scale.preview.1"))
                        .border(with(density) { minOf(1.dp.toPx(), targetWidth / 4).toDp() }, colors["accentText"])
                        .testTag("band-scale-preview-target")
                        .semantics { contentDescription = "${if (visiblePreview != null) "Цель Лупы" else "Цель"} ${frequencyText(target)}" })
                } else {
                    // Separate nearby flag labels without changing either frequency or touch geometry.
                    val shift = if (marker == ScaleMarker.Flag && cursorFraction != null) {
                        val currentX = cursorFraction.value * width
                        val targetX = bandFraction(target) * width
                        val distance = with(density) { (tokenDp("size.scale.marker.flagWidth") + 4.dp).toPx() }
                        val right = currentX + distance
                        val left = currentX - distance
                        when {
                            targetX !in left..right -> 0
                            left < 0 || targetX >= currentX && right <= width -> (right - targetX).roundToInt()
                            else -> (left - targetX).roundToInt()
                        }
                    } else 0
                    ScaleMarkerShape(marker, target, true, false,
                        markerPosition(bandFraction(target)).testTag("band-scale-preview-target"), flagShiftPx = shift, scaleHeight = height)
                }
            }
        }
    }
}
