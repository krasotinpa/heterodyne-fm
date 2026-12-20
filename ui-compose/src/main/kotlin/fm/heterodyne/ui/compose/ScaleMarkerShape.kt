package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/** Non-interactive decoration: its tip stays at the frequency on the scale. */
@Composable
internal fun ScaleMarkerShape(marker: ScaleMarker, frequencyKhz: Int, outline: Boolean, faded: Boolean,
                              modifier: Modifier = Modifier, saved: Boolean = false, flagShiftPx: Int = 0, scaleHeight: Dp) {
    val colors = LocalAppearanceColors.current
    val ink = if (faded) colors["disabledText"] else bandScaleInk(colors)
    val title = frequencyText(frequencyKhz)
    Box(modifier.size(tokenDp("size.scale.marker.width"),
        if (marker == ScaleMarker.Pin) scaleHeight * (92f / 145f) else tokenDp("size.scale.marker.height"))
        .semantics { contentDescription = "${if (outline) "Цель" else if (saved) "Сохранённая Станция" else "Подтверждённая Станция"} $title" }) {
        Canvas(Modifier.fillMaxSize().testTag("scale-marker-${marker.name}-${if (outline) "outline" else "filled"}")) {
            fun px(name: String) = tokenDp("size.scale.marker.$name").toPx()
            val x = size.width / 2
            val bottom = size.height
            val stroke = px("outline")
            val style = if (outline) Stroke(stroke) else Fill
            fun stem(width: Float, height: Float) {
                // A hollow stem keeps the same silhouette as its filled counterpart.
                drawRoundRect(ink, Offset(x - width / 2, bottom - height), Size(width, height),
                    CornerRadius(if (marker == ScaleMarker.Pin) width / 2 else 0f),
                    style = if (outline) Stroke(minOf(stroke, width / 3)) else Fill)
            }
            when (marker) {
                ScaleMarker.Pin -> {
                    val halfHead = 10.dp.toPx()
                    val headHeight = 16.dp.toPx()
                    val head = Path().apply {
                        moveTo(x - halfHead, 0f)
                        lineTo(x + halfHead, 0f)
                        lineTo(x, headHeight)
                        close()
                    }
                    val stemTop = headHeight - 2.dp.toPx()
                    if (!faded && !outline && colors.theme == ResolvedTheme.Dark) {
                        val glow = ink.copy(alpha = .24f)
                        drawPath(head, glow, style = Stroke(5.dp.toPx()))
                        drawLine(glow, Offset(x, stemTop), Offset(x, bottom), 8.dp.toPx())
                    }
                    drawPath(head, ink, style = style)
                    if (outline) {
                        drawLine(ink, Offset(x, headHeight), Offset(x, bottom), 2.dp.toPx(),
                            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))
                    } else {
                        drawLine(ink, Offset(x, stemTop), Offset(x, bottom), 4.dp.toPx())
                    }
                }
                ScaleMarker.Flag -> {
                    stem(px("flagStem"), when {
                        flagShiftPx != 0 -> px("flagBottom") - px("flagTip")
                        outline -> px("flagBottom")
                        else -> px("flagStemHeight")
                    })
                    val flagWidth = px("flagWidth")
                    val flagHeight = px("flagHeight")
                    val flagBottom = bottom - px("flagBottom")
                    val center = x + flagShiftPx
                    drawRoundRect(ink, Offset(center - flagWidth / 2, flagBottom - flagHeight),
                        Size(flagWidth, flagHeight), CornerRadius(px("flagRadius")), style = style)
                    val tip = px("flagTip")
                    drawPath(Path().apply {
                        moveTo(center - tip, flagBottom); lineTo(center + tip, flagBottom)
                        lineTo(center, flagBottom + tip); close()
                    }, ink, style = style)
                    if (flagShiftPx != 0) drawLine(ink, Offset(center, flagBottom + tip),
                        Offset(x, flagBottom + tip), stroke)
                }
                ScaleMarker.Needle -> {
                    val center = Offset(x, bottom - px("needleHeadCenter"))
                    drawCircle(colors["accentSoft"], px("needleRing") / 2, center)
                    drawCircle(ink, px("needleRing") / 2 - stroke / 2, center, style = Stroke(stroke))
                    stem(px("needleStem"), px("needleStemHeight"))
                    drawCircle(ink, px("needleHead") / 2, center, style = style)
                }
                ScaleMarker.Drop -> {
                    val w = px("dropWidth")
                    val h = px("dropHeight")
                    val left = x - w / 2
                    val top = bottom - h
                    fun dx(v: Float) = left + v / 34 * w
                    fun dy(v: Float) = top + v / 50 * h
                    drawPath(Path().apply {
                        moveTo(dx(17f), dy(50f))
                        cubicTo(dx(17f), dy(50f), dx(2f), dy(30f), dx(2f), dy(17f))
                        arcTo(Rect(dx(2f), dy(2f), dx(32f), dy(32f)), 180f, 180f, false)
                        cubicTo(dx(32f), dy(30f), dx(17f), dy(50f), dx(17f), dy(50f)); close()
                    }, ink, style = style)
                    drawCircle(if (outline) ink else colors["onAccent"], px("dropDot") / 2,
                        Offset(dx(17f), dy(17f)), style = if (outline) Stroke(stroke) else Fill)
                }
                ScaleMarker.Stripe -> Unit // The legacy stripe remains in BandScale.
            }
        }
        if (marker == ScaleMarker.Flag) {
            Box(Modifier.align(Alignment.TopCenter).offset { IntOffset(flagShiftPx, 0) }
                .padding(top = tokenDp("size.scale.marker.flagTop"))
                .size(tokenDp("size.scale.marker.flagWidth"), tokenDp("size.scale.marker.flagHeight")),
                contentAlignment = Alignment.Center) {
                BasicText(title.substringBefore(' '), style = designTextStyle("button",
                    colors[if (outline) "accentText" else if (faded) "surface" else "onAccent"]), maxLines = 1)
            }
        }
    }
}

internal fun bandScaleInk(colors: AppearanceColors): Color =
    if (colors.palette == Palette.Amber) {
        Color(if (colors.theme == ResolvedTheme.Dark) 0xFFFFCA73 else 0xFF873C0C)
    } else colors["accentText"]
