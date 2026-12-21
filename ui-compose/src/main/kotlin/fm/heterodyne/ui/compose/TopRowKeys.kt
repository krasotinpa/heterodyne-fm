package fm.heterodyne.ui.compose

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.innerShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fm.heterodyne.ui.contract.Direction
import fm.heterodyne.ui.contract.PlaybackStatus
import fm.heterodyne.ui.contract.ResolvedTheme

@Composable
internal fun PlaybackKey(
    status: PlaybackStatus,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    scale: Float,
) {
    val stopping = status == PlaybackStatus.Starting || status == PlaybackStatus.Playing
    val name = if (stopping) "Стоп" else "Старт"
    val colors = LocalAppearanceColors.current
    val lit = status == PlaybackStatus.Playing && enabled
    val shape = RoundedCornerShape((9 * scale).dp)
    val color = colors[if (enabled) "text" else "muted"]
    Box(modifier
        .testTag(if (lit) "playback-playing" else "playback")
        .ceramicKeyAction(enabled, onClick, shape)
        .then(if (lit) Modifier.playingGlow(colors, scale, shape) else Modifier)
        .keyFace(colors, shape, enabled, scale)
        .then(if (lit) Modifier.innerShadow(shape, Shadow((12 * scale).dp, Color(0xCCFA9606))) else Modifier)
        .semantics {
            text = AnnotatedString(name)
            selected = lit
        }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size((40 * scale).dp).testTag(if (stopping) "stop-icon" else "start-icon")) {
            if (stopping) {
                drawRect(color, Offset(size.width / 8, size.height / 8), Size(size.width * .75f, size.height * .75f))
            } else {
                drawPath(Path().apply {
                    moveTo(size.width * .175f, size.height * .05f)
                    lineTo(size.width * .95f, size.height * .5f)
                    lineTo(size.width * .175f, size.height * .95f)
                    close()
                }, color)
            }
        }
    }
}

@Composable
internal fun ParkingKey(enabled: Boolean, blocked: Boolean, onClick: () -> Unit, modifier: Modifier, scale: Float) {
    val colors = LocalAppearanceColors.current
    val shape = RoundedCornerShape((9 * scale).dp)
    val color = colors[if (enabled && !blocked) "text" else "muted"]
    val gear = remember {
        PathParser().parsePathString(
            "M20 2h8l1.5 5.7 3.1 1.4 5-3 5.3 5.5-3 4.9 1.3 3.1L47 21v7l-6 1.6-1.3 3 3 5-5.3 5.3-5-3-3.1 1.3L28 47h-8l-1.5-5.8-3.1-1.3-5 3-5.3-5.3 3-5-1.3-3L1 28v-7l5.8-1.4 1.3-3.1-3-4.9 5.3-5.5 5 3 3.1-1.4ZM24 15a9.5 9.5 0 1 0 0 19 9.5 9.5 0 1 0 0-19"
        ).toPath().apply { fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd }
    }
    Box(modifier.ceramicKeyAction(enabled, onClick, shape)
        .keyFace(colors, shape, enabled && !blocked, scale)
        .semantics { contentDescription = "Стоянка" },
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.size((44 * scale).dp).testTag("park-icon")) {
            scale(size.width / 48, size.height / 48, pivot = Offset.Zero) { drawPath(gear, color) }
        }
    }
}

@Composable
internal fun SearchKeyFace(
    enabled: Boolean,
    seeking: Boolean,
    largeText: Boolean,
    scale: Float,
    modifier: Modifier,
    targets: @Composable RowScope.() -> Unit,
) {
    val colors = LocalAppearanceColors.current
    val shape = RoundedCornerShape((9 * scale).dp)
    val topInset = (3 * scale).dp
    val divider = (30 * scale).dp
    Box(modifier) {
        Box(Modifier.matchParentSize().keyFace(colors, shape, enabled, scale))
        Box(Modifier.fillMaxWidth().padding(horizontal = topInset).offset(y = topInset)
            .height(divider - topInset)
            .background(Brush.verticalGradient(listOf(colors["surface2"], lerp(colors["surface2"], Color.White, .05f))),
                RoundedCornerShape(topStart = (8 * scale).dp, topEnd = (8 * scale).dp)),
            contentAlignment = Alignment.Center) {
            BasicText("Поиск", Modifier.fillMaxWidth().offset(y = -1.dp).wrapContentHeight(unbounded = true),
                style = designTextStyle("efirLabel", colors[if (seeking) "accentText" else "text"]).copy(
                    textAlign = TextAlign.Center,
                    fontWeight = if (seeking) FontWeight.Bold else FontWeight.SemiBold,
                    fontSize = ((if (largeText) 18.5f else 21f) * scale).sp,
                    lineHeight = ((if (largeText) 19.2f else 22f) * scale).sp),
                maxLines = 1)
        }
        Box(Modifier.fillMaxWidth().offset(y = divider).height(1.dp).background(colors["edge"]))
        Box(Modifier.align(Alignment.BottomCenter).offset(y = 1.dp)
            .padding(top = divider).width(2.dp).fillMaxHeight()
            .background(Brush.horizontalGradient(listOf(colors["shadow"], colors["edge"]))))
        Row(Modifier.fillMaxSize(), content = targets)
    }
}

@Composable
internal fun SearchArrow(direction: Direction, enabled: Boolean, scale: Float) {
    val colors = LocalAppearanceColors.current
    val color = colors[if (enabled) "text" else "muted"]
    Canvas(Modifier.size((23 * scale).dp, (24 * scale).dp)) {
        val point = if (direction == Direction.Down) 0f else size.width
        val base = size.width - point
        drawPath(Path().apply {
            moveTo(point, size.height / 2)
            lineTo(base, 0f)
            lineTo(base, size.height)
            close()
        }, color)
    }
}

@Composable
internal fun Modifier.ceramicKeyAction(enabled: Boolean, action: () -> Unit, shape: RoundedCornerShape): Modifier {
    val colors = LocalAppearanceColors.current
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val pressed by interactions.collectIsPressedAsState()
    return this
        .then(if (pressed) Modifier.innerShadow(shape, Shadow(6.dp, Color(0x60000000),
            offset = DpOffset(1.dp, 3.dp))) else Modifier)
        .then(if (focused) Modifier.drawWithCache {
            val inset = 4.dp.toPx()
            onDrawWithContent {
                drawContent()
                drawRoundRect(colors["accentText"], topLeft = Offset(inset, inset),
                    size = Size(size.width - 2 * inset, size.height - 2 * inset),
                    cornerRadius = CornerRadius(inset), style = Stroke(3.dp.toPx()))
            }
        } else Modifier)
        .clickable(interactionSource = interactions, indication = null, enabled = enabled, role = Role.Button) {
            if (enabled) action()
        }
}

internal fun Modifier.keyFace(colors: AppearanceColors, shape: RoundedCornerShape, enabled: Boolean, scale: Float): Modifier {
    val day = colors.theme == ResolvedTheme.Light
    val keyShadow = if (enabled) Modifier
        .dropShadow(shape, Shadow((4 * scale).dp, Color(0x99140B02), offset = DpOffset(1.dp, 4.dp)))
        .dropShadow(shape, Shadow(0.dp, Color(0xFF120E09), offset = DpOffset(0.dp, 2.dp)))
        else Modifier
    return this.then(keyShadow)
        .clip(shape)
        .border((1 * scale).dp, colors["edge"], shape)
        .drawWithCache {
            val base = colors[if (enabled) "surface2" else "bg"]
            val sheen = Brush.linearGradient(listOf(lerp(base, Color.White, if (day) .60f else .10f),
                base, lerp(base, if (day) Color(0xFFAE7441) else Color.Black, if (day) .17f else .22f)),
                start = Offset(size.width * .03f, 0f), end = Offset(size.width * .85f, size.height))
            val lowerBevel = Brush.verticalGradient(listOf(Color.Transparent, colors["shadow"]),
                startY = (size.height - 5.dp.toPx()).coerceAtLeast(0f), endY = size.height)
            val upperBevel = Brush.verticalGradient(listOf(
                if (enabled) Color.White.copy(alpha = if (day) .64f else .24f) else Color.Black.copy(alpha = .24f),
                Color.Transparent), endY = 4.dp.toPx())
            onDrawBehind {
                if (enabled) {
                    drawRect(sheen)
                    drawRect(lowerBevel)
                } else drawRect(base)
                drawRect(upperBevel)
            }
        }
}

private fun Modifier.playingGlow(colors: AppearanceColors, scale: Float, shape: RoundedCornerShape): Modifier =
    dropShadow(shape, Shadow((12 * scale).dp, Color(0x80FFA026), spread = (2 * scale).dp))
        .dropShadow(shape, Shadow((2 * scale).dp, Color(0xFFFFCD67), spread = (1 * scale).dp))
        .dropShadow(shape, Shadow(0.dp, Color(0xFF704007), spread = (1 * scale).dp))
        .drawWithCache {
            val inset = 2.5.dp.toPx() * scale
            onDrawWithContent {
                drawContent()
                drawRoundRect(Color(0xFFFFCD67), Offset(inset, inset), Size(size.width - inset * 2, size.height - inset * 2),
                    CornerRadius(7.dp.toPx() * scale), style = Stroke(1.dp.toPx() * scale))
            }
        }.border((2 * scale).dp, colors["lamp"], shape)
