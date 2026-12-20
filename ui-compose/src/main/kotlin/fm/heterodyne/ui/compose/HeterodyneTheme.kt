package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

internal class AppearanceColors(val theme: ResolvedTheme) {
    operator fun get(name: String): Color = DesignTokens.precisionAmber(theme, name)
}

internal val LocalAppearanceColors = staticCompositionLocalOf { AppearanceColors(ResolvedTheme.Dark) }

@Composable
internal fun HeterodyneTheme(theme: ResolvedTheme, content: @Composable () -> Unit) {
    val colors = remember(theme) { AppearanceColors(theme) }
    CompositionLocalProvider(LocalAppearanceColors provides colors, content = content)
}

/** Typography and font weights follow the approved design tokens. */
internal fun designTextStyle(name: String, color: Color): TextStyle {
    val prefix = "font.style.$name"
    val family = DesignTokens.values.getValue("$prefix.family")
    return TextStyle(
        color = color,
        fontSize = DesignTokens.number("$prefix.size").sp,
        lineHeight = DesignTokens.number("$prefix.lineHeight").sp,
        fontWeight = FontWeight(DesignTokens.number("$prefix.weight").toInt()),
        fontFamily = if (family == "mono") DesignTypography.mono else DesignTypography.ui,
        letterSpacing = (DesignTokens.values["$prefix.letterSpacing"]?.toFloat() ?: 0f).em,
        fontFeatureSettings = "tnum",
    )
}
