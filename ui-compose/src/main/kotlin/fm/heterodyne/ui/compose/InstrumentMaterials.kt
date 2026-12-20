package fm.heterodyne.ui.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.dp
import fm.heterodyne.ui.contract.ResolvedTheme

@Composable
internal fun Modifier.satinPanel(colors: AppearanceColors): Modifier {
    val grain = ImageBitmap.imageResource(R.drawable.satin_grain)
    val day = colors.theme == ResolvedTheme.Light
    val base = colors["bg"]
    return drawWithCache {
        val light = Brush.radialGradient(
            listOf(if (day) Color(0xFFFFF8E8).copy(alpha = .58f) else Color(0xFFB88A49).copy(alpha = .17f),
                Color.Transparent), center = Offset(size.width * .18f, 0f), radius = size.width * .68f,
        )
        val shade = Brush.verticalGradient(listOf(Color.Transparent, colors["shadow"].copy(alpha = if (day) .13f else .38f)))
        val satin = ShaderBrush(ImageShader(grain, TileMode.Repeated, TileMode.Repeated))
        onDrawBehind {
            drawRect(base)
            drawRect(light)
            drawRect(shade)
            drawRect(satin, alpha = if (day) .67f else .53f)
        }
    }
}

internal fun Modifier.glassDial(colors: AppearanceColors): Modifier = drawWithCache {
    val day = colors.theme == ResolvedTheme.Light
    val base = colors["surface"]
    val lampInk = colors["lamp"]
    val glass = Brush.linearGradient(listOf(
        lerp(base, Color.White, if (day) .30f else .06f),
        base,
        lerp(base, if (day) Color(0xFF9A6930) else lampInk, if (day) .25f else .10f),
    ))
    val reflection = Brush.linearGradient(
        0f to Color.White.copy(alpha = if (day) .46f else .20f),
        .86f to Color.White.copy(alpha = if (day) .19f else .06f),
        1f to Color.Transparent, start = Offset(0f, 0f), end = Offset(size.height * .18f, size.height * .72f),
    )
    val topShade = Brush.verticalGradient(
        listOf(glassTopShade(colors), Color.Transparent), startY = 5.dp.toPx(), endY = 19.dp.toPx(),
    )
    val inset = 6.dp.toPx()
    val lightHeight = 3.dp.toPx()
    val lampY = size.height - inset - lightHeight
    val spillTop = lampY - 13.dp.toPx()
    val spill = Brush.verticalGradient(
        listOf(Color.Transparent, lampInk.copy(alpha = if (day) .25f else .22f)),
        startY = spillTop, endY = lampY,
    )
    val lamp = Brush.horizontalGradient(listOf(
        lampInk.copy(alpha = .22f), Color(0xFFFFDE97).copy(alpha = .79f),
        Color(0xFFFFC45B).copy(alpha = .64f), Color(0xFFFFDE97).copy(alpha = .79f), lampInk.copy(alpha = .22f),
    ))
    onDrawBehind {
        val rim = 10.dp.toPx()
        val glassSize = Size(size.width - 2 * inset, size.height - 2 * inset)
        drawRoundRect(colors["edge"], cornerRadius = CornerRadius(rim))
        drawRoundRect(Color(0xFF35281B), Offset(1.dp.toPx(), 1.dp.toPx()),
            Size(size.width - 2.dp.toPx(), size.height - 2.dp.toPx()), CornerRadius(9.dp.toPx()))
        drawRoundRect(colors["edge"], Offset(2.5.dp.toPx(), 2.5.dp.toPx()),
            Size(size.width - 5.dp.toPx(), size.height - 5.dp.toPx()), CornerRadius(8.dp.toPx()))
        drawRoundRect(Color(0xFF35281B), Offset(4.dp.toPx(), 4.dp.toPx()),
            Size(size.width - 8.dp.toPx(), size.height - 8.dp.toPx()), CornerRadius(7.dp.toPx()))
        drawRoundRect(glass, Offset(inset, inset), glassSize, CornerRadius(5.dp.toPx()))
        drawRoundRect(reflection, Offset(inset, inset), glassSize, CornerRadius(5.dp.toPx()))
        drawRoundRect(topShade, Offset(inset, inset), Size(glassSize.width, 16.dp.toPx()), CornerRadius(5.dp.toPx()))
        drawRect(spill, topLeft = Offset(inset, spillTop), size = Size(glassSize.width, lampY - spillTop))
        drawRoundRect(lamp, Offset(inset, lampY), Size(glassSize.width, lightHeight), CornerRadius(lightHeight))
        drawRoundRect(Color(0xFFFFF1D0).copy(alpha = if (day) .86f else .53f),
            Offset(2.5.dp.toPx(), 2.5.dp.toPx()), Size(size.width - 5.dp.toPx(), size.height - 5.dp.toPx()),
            CornerRadius(8.dp.toPx()), style = Stroke(1.dp.toPx()))
    }
}

internal fun Modifier.glassBezelShadow(colors: AppearanceColors): Modifier = drawWithCache {
    val lip = 3.dp.toPx()
    val light = Color(0xFFFFF1D0).copy(alpha = if (colors.theme == ResolvedTheme.Light) .72f else .24f)
    onDrawBehind {
        drawRoundRect(colors["shadow"], Offset(-lip, lip), Size(size.width + 2 * lip, size.height),
            CornerRadius(12.dp.toPx()))
        drawRoundRect(light, Offset(-lip, -lip), Size(size.width + 2 * lip, size.height + 2 * lip),
            CornerRadius(12.dp.toPx()), style = Stroke(1.5.dp.toPx()))
    }
}

internal fun Modifier.ceramicSurface(background: Color, colors: AppearanceColors, scale: Float): Modifier = drawWithCache {
    val day = colors.theme == ResolvedTheme.Light
    val lip = 3.dp.toPx() * scale
    val tone = Brush.linearGradient(listOf(
        lerp(background, Color.White, if (day) .26f else .12f),
        background,
        ceramicShade(colors),
    ), start = Offset(size.width * .16f, 0f), end = Offset(size.width * .70f, size.height))
    val upperGlint = Brush.verticalGradient(
        listOf(Color.White.copy(alpha = if (day) .85f else .42f), Color.Transparent),
        endY = 4.dp.toPx() * scale,
    )
    val innerShade = Brush.verticalGradient(listOf(Color.Transparent, colors["shadow"]),
        startY = size.height - 9.dp.toPx() * scale, endY = size.height,
    )
    onDrawBehind {
        drawRect(tone)
        drawRect(upperGlint, size = Size(size.width, 4.dp.toPx() * scale))
        drawRect(innerShade, Offset(0f, size.height - 9.dp.toPx() * scale),
            Size(size.width, 9.dp.toPx() * scale))
        drawRoundRect(colors["shadow"], Offset(lip / 2, lip / 2),
            Size(size.width - lip, size.height - lip), CornerRadius(6.dp.toPx()), style = Stroke(lip))
        drawRect(Color(0xBD1E150D), Offset(0f, size.height - lip), Size(size.width, lip))
    }
}

internal fun Modifier.selectedCeramic(colors: AppearanceColors): Modifier = drawWithCache {
    val fill = Brush.radialGradient(listOf(colors["accent"], selectedCeramicShade(colors)),
        center = Offset(size.width * .66f, size.height * .18f), radius = size.width * .76f)
    onDrawBehind { drawRect(fill) }
}

internal fun glassTopShade(colors: AppearanceColors): Color =
    Color(0xFF312112).copy(alpha = if (colors.theme == ResolvedTheme.Light) .30f else .50f)

internal fun selectedCeramicShade(colors: AppearanceColors): Color =
    if (colors.theme == ResolvedTheme.Light) Color(0xFF693C19) else Color(0xFFDD963B)

internal fun ceramicShade(colors: AppearanceColors): Color =
    lerp(colors["surface2"], Color.Black, if (colors.theme == ResolvedTheme.Light) .08f else .20f)

internal fun pressedCeramic(colors: AppearanceColors): Color =
    if (colors.theme == ResolvedTheme.Light) Color.Black.copy(alpha = .08f) else Color.White.copy(alpha = .06f)

internal const val loupeNeighbourAlpha = .76f

// Limit the strongest composited shade where a scrolled label can touch either edge.
internal val ribbonEdgeShade = Color(0x2E150D06)
