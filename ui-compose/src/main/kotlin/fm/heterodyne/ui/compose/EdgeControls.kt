package fm.heterodyne.ui.compose

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.innerShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.shadow.Shadow as SurfaceShadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import fm.heterodyne.ui.contract.Control
import fm.heterodyne.ui.contract.Direction
import fm.heterodyne.ui.contract.RadioAction
import fm.heterodyne.ui.contract.ResolvedTheme
import java.text.BreakIterator

enum class EditionPreview { FREE, PRO }

/** Synthetic edition supplied by the UI Sandbox. The product leaves the reserve empty. */
val LocalEditionPreview = staticCompositionLocalOf<EditionPreview?> { null }

@Composable
internal fun EdgeControls(
    direction: Direction,
    enabled: Set<Control>,
    send: (RadioAction) -> Unit,
    engraving: String?,
    modifier: Modifier,
    stepHeight: Dp,
    engravingHeight: Dp,
    compact: Boolean,
    largeText: Boolean,
    scale: Float,
) {
    BoxWithConstraints(modifier) {
        val minimumTarget = maxOf(48.dp, with(LocalDensity.current) { 48.toDp() })
        val gap = ((maxHeight - minimumTarget * 2) / 2).coerceIn(0.dp, 8.dp)
        val heightAfterGaps = maxHeight - gap * 2
        val step = stepHeight.coerceAtMost((heightAfterGaps - minimumTarget).coerceAtLeast(minimumTarget))
        val reserve = engravingHeight.coerceAtMost((heightAfterGaps - step - minimumTarget).coerceAtLeast(0.dp))
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
            EdgeKey(EdgeKeyKind.Station, direction, Control.MoveInSelection in enabled,
                { send(RadioAction.MoveInSelection(direction)) }, Modifier.fillMaxWidth().weight(1f), compact, largeText, scale)
            EdgeKey(EdgeKeyKind.Step, direction, Control.Step in enabled,
                { send(RadioAction.Step(direction)) }, Modifier.fillMaxWidth().height(step), compact, largeText, scale)
            Box(Modifier.fillMaxWidth().height(reserve), contentAlignment = Alignment.Center) {
                if (engraving != null) EdgeEngraving(engraving, direction == Direction.Down,
                    compact, largeText, scale, Modifier.requiredWidth(this@BoxWithConstraints.maxWidth + 8.dp))
            }
        }
    }
}

private enum class EdgeKeyKind(val label: String, val downName: String, val upName: String) {
    Station("Станция", "Предыдущая станция", "Следующая станция"),
    Step("Шаг", "Шаг вниз", "Шаг вверх"),
}

@Composable
private fun EdgeKey(
    kind: EdgeKeyKind,
    direction: Direction,
    enabled: Boolean,
    action: () -> Unit,
    modifier: Modifier,
    compact: Boolean,
    largeText: Boolean,
    scale: Float,
) {
    val colors = LocalAppearanceColors.current
    val color = colors[if (enabled) "text" else "muted"]
    val shape = RoundedCornerShape((9 * scale).dp)
    val station = kind == EdgeKeyKind.Station
    val down = direction == Direction.Down
    val specular = if (colors.theme == ResolvedTheme.Light) Color(0xCCFFF9EA) else Color(0x33FFF7D5)
    val labelSize = if (compact) { if (largeText) 19 else 16 } else { if (largeText) 22 else 19 }
    val font = with(LocalDensity.current) { (labelSize * scale).dp.toSp() }
    Box(modifier
        .ceramicKeyAction(enabled, action, shape)
        .then(if (enabled) Modifier.dropShadow(shape, SurfaceShadow(1.dp, specular,
            offset = DpOffset(0.dp, (-1).dp))) else Modifier)
        .keyFace(colors, shape, enabled, scale)
        .then(if (enabled) Modifier.innerShadow(shape, SurfaceShadow(3.dp, colors["shadow"],
            offset = DpOffset((-2).dp, (-3).dp))) else Modifier)
        .semantics { text = AnnotatedString(if (down) kind.downName else kind.upName) },
        contentAlignment = Alignment.Center) {
        Column(Modifier.clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy((8 * scale).dp)) {
            if (station) {
                Canvas(Modifier.size((36 * scale).dp, (43 * scale).dp)) {
                    val point = if (down) 0f else size.width
                    val base = size.width - point
                    drawPath(Path().apply {
                        moveTo(point, size.height / 2)
                        lineTo(base, 0f)
                        lineTo(base, size.height)
                        close()
                    }, color)
                }
            } else {
                Canvas(Modifier.size((19 * scale).dp, (28 * scale).dp)) {
                    val stroke = 5.5.dp.toPx() * scale
                    drawRect(color, Offset(0f, (size.height - stroke) / 2), Size(size.width, stroke))
                    if (!down) drawRect(color, Offset((size.width - stroke) / 2,
                        (size.height - size.width) / 2), Size(stroke, size.width))
                }
            }
            BasicText(kind.label, style = designTextStyle("edgeLabel", color).copy(
                fontSize = font, lineHeight = font * 1.12f, letterSpacing = (-.03f).em), maxLines = 1)
        }
    }
}

@Composable
private fun EdgeEngraving(
    value: String, version: Boolean, compact: Boolean, largeText: Boolean, scale: Float, modifier: Modifier,
) {
    val colors = LocalAppearanceColors.current
    val day = colors.theme == ResolvedTheme.Light
    val style = designTextStyle(if (version) "engravedVersion" else "engravedEdition", colors["engraving"]).copy(
        letterSpacing = (if (version) -.035f else .04f).em,
        textAlign = TextAlign.Center,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        shadow = Shadow(if (day) Color(0xCCFFF9EA) else Color(0x33FFF7D5), Offset(0f, 1f)),
    )
    if (version) {
        val size = if (compact) { if (largeText) 14 else 12 } else { if (largeText) 16 else 14 }
        val font = with(LocalDensity.current) { (size * scale).dp.toSp() }
        val lineRatio = if (!largeText) 1.18f else if (compact) 1.12f else 1.04f
        val wrapped = style.copy(fontSize = font, lineHeight = font * lineRatio)
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            BasicText("Heterodyne FM", style = wrapped, softWrap = false, maxLines = 1)
            val fullVersion = "ver. $value"
            val breakableVersion = remember(fullVersion) {
                // Match the prototype's breaks inside the version, including uninterrupted build IDs.
                val characters = BreakIterator.getCharacterInstance().apply { setText(fullVersion) }
                buildString {
                    var start = characters.first()
                    var end = characters.next()
                    while (end != BreakIterator.DONE) {
                        if (isNotEmpty()) append('\u200B')
                        append(fullVersion, start, end)
                        start = end
                        end = characters.next()
                    }
                }
            }
            BasicText(breakableVersion, Modifier.semantics { text = AnnotatedString(fullVersion) }, style = wrapped)
        }
    } else {
        val font = with(LocalDensity.current) { (22 * scale * if (largeText) 1.3f else 1f).dp.toSp() }
        BasicText(value, style = style.copy(fontSize = font, lineHeight = font * 1.18f), maxLines = 1)
    }
}
