package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow

class DesignTokensTest {
    private fun designFile(name: String): File = listOf(File("../docs/design/v1/$name"), File("docs/design/v1/$name"))
        .first { it.isFile }

    @Test fun kotlinTokensMatchApprovedJsonIncludingEveryPaletteAndTypography() {
        val expected = mutableMapOf<String, String>()
        fun flatten(value: Any, path: String) {
            when (value) {
                is JSONObject -> value.keys().forEach { flatten(value.get(it), if (path.isEmpty()) it else "$path.$it") }
                is JSONArray -> (0 until value.length()).forEach { flatten(value.get(it), "$path.$it") }
                else -> expected[path] = value.toString()
            }
        }
        val json = JSONObject(designFile("tokens.json").readText())
        listOf("color", "font", "size", "space", "radius", "line", "shadow", "state", "motion", "breakpoint")
            .forEach { flatten(json.get(it), it) }
        assertEquals(expected, DesignTokens.values)
        assertEquals("coral", DesignTokens.values.getValue("color.defaultPalette"))
        Palette.entries.forEach { palette -> ResolvedTheme.entries.forEach { theme ->
            assertEquals(palette.title, DesignTokens.values.getValue("color.palettes.${palette.name.lowercase()}.name"))
            assertEquals(15, DesignTokens.values.keys.count { it.startsWith("color.palettes.${palette.name.lowercase()}.${theme.name.lowercase()}.") })
        } }
    }

    @Test fun efirLoupeAndPressedPlatesKeepContrastAfterBlending() {
        val rgba = DesignTokens.values.getValue("state.pressed.overlay")
            .removePrefix("rgba(").removeSuffix(")").split(',').map(String::toFloat)
        val overlay = Color(rgba[0] / 255, rgba[1] / 255, rgba[2] / 255, rgba[3])
        Palette.entries.forEach { palette -> ResolvedTheme.entries.forEach { theme ->
            val colors = AppearanceColors(palette, theme)
            fun check(foreground: Color, background: Color, min: Float = 4.5f) {
                val a = foreground.luminance()
                val b = background.luminance()
                val ratio = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
                assertTrue("$palette/$theme $ratio < $min", ratio >= min)
            }
            val surface = colors["surface"]
            check(colors["text"].copy(alpha = DesignTokens.number("size.loupe.neighbourAlpha"))
                .compositeOver(surface), surface)
            check(colors["accentText"], colors["accentSoft"])
            check(colors["accentText"], surface, 3f) // Selected section marker.
            val illuminated = colors["accent"].copy(alpha = .14f).compositeOver(surface)
            check(colors["muted"], illuminated)
            check(colors["mark"], illuminated, 3f)
            check(colors["edge"], illuminated, 3f)
            check(colors["text"], overlay.compositeOver(colors["surface2"]))
            check(colors["text"], overlay.compositeOver(colors["accentSoft"]))
            check(colors["accentText"], overlay.compositeOver(colors["accentSoft"]), 3f)
            check(colors["onAccent"], overlay.compositeOver(colors["accent"]))
        } }
    }

    @Test fun allDocumentedContrastPairsMeetWcagInEveryPaletteAndTheme() {
        var threshold = 0.0
        var checked = 0
        designFile("tokens.md").readLines().forEach { line ->
            if (line.startsWith("### Текст")) threshold = 4.5
            if (line.startsWith("### Значок") || line.startsWith("### Граница")) threshold = 3.0
            val pair = Regex("^\\| `([^`]+) / ([^`]+)`").find(line)
            if (threshold > 0 && pair != null) {
                val foreground = pair.groupValues[1]
                val background = pair.groupValues[2]
                Palette.entries.forEach { palette -> ResolvedTheme.entries.forEach { theme ->
                    fun rgb(name: String) = DesignTokens.color(palette, theme, name).removePrefix("#")
                        .chunked(2).map { it.toInt(16) / 255.0 }
                    val bg = rgb(background)
                    val fg = rgb(foreground.substringBefore('·')).mapIndexed { i, channel ->
                        if ('·' in foreground) channel * .85 + bg[i] * .15 else channel
                    }
                    fun luminance(channels: List<Double>): Double = channels.map {
                        if (it <= .04045) it / 12.92 else ((it + .055) / 1.055).pow(2.4)
                    }.let { it[0] * .2126 + it[1] * .7152 + it[2] * .0722 }
                    val a = luminance(fg); val b = luminance(bg)
                    val ratio = (maxOf(a, b) + .05) / (minOf(a, b) + .05)
                    assertTrue("$palette/$theme $foreground/$background: $ratio < $threshold", ratio >= threshold)
                    checked++
                } }
            }
        }
        assertEquals(240, checked)
    }
}
