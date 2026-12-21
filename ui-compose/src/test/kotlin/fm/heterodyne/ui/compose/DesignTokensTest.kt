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

    @Test fun precisionAmberMaterialsPreserveContrast() {
        for (theme in ResolvedTheme.entries) {
            val colors = AppearanceColors(theme)
            fun check(name: String, foreground: Color, background: Color, min: Float = 4.5f) {
                val a = foreground.luminance()
                val b = background.luminance()
                val ratio = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
                println("$theme $name $ratio")
                assertTrue("$theme $name $ratio < $min", ratio >= min)
            }
            val key = colors["surface2"]
            val glass = colors["surface"]
            val chosen = colors["accent"]
            val duplicate = colors["duplicate"]
            val text = colors["text"]
            val pressed = pressedCeramic(colors)
            val day = theme == ResolvedTheme.Light
            val shadowedGlass = glassTopShade(colors).compositeOver(glass)
            val shadedGlass = androidx.compose.ui.graphics.lerp(glass,
                if (day) Color(0xFF9A6930) else colors["lamp"], if (day) .25f else .10f)
            val brightestGlass = Color.White.copy(alpha = .20f).compositeOver(shadedGlass)
            check("текст на корпусе", colors["readout"], colors["bg"])
            check("подпись на корпусе", colors["muted"], colors["bg"])
            check("гравировка на корпусе", colors["engraving"], colors["bg"])
            check("ошибка на корпусе", colors["danger"], colors["bg"])
            check("покой", text, ceramicShade(colors))
            check("граница клавиши", colors["edge"], if (day) ceramicShade(colors) else key, 3f)
            check("граница на корпусе", colors["edge"], colors["bg"], 3f)
            check("нажатие", text, pressed.compositeOver(key))
            check("ожидание", text, key)
            check("выбор", colors["onAccent"], chosen)
            check("край выбранной", colors["onAccent"], selectedCeramicShade(colors))
            check("выбор у края ленты", ribbonEdgeShade.compositeOver(colors["onAccent"]),
                ribbonEdgeShade.compositeOver(selectedCeramicShade(colors)))
            check("обычная плашка у края ленты", ribbonEdgeShade.compositeOver(text),
                ribbonEdgeShade.compositeOver(ceramicShade(colors)))
            check("недоступная плашка у края ленты", ribbonEdgeShade.compositeOver(colors["disabledText"]),
                ribbonEdgeShade.compositeOver(glass))
            check("нажатие на выбранной", colors["onAccent"], pressed.compositeOver(chosen))
            check("слабая заливка дубля", text, duplicate)
            check("недоступная клавиша", colors["disabledText"], glass)
            check("кольцо фокуса", text, key, 3f)
            check("кольцо фокуса на выбранной", colors["onAccent"], chosen, 3f)
            check("текст шкалы", colors["ruler"], if (day) shadedGlass else brightestGlass)
            check("цель шкалы", colors["accentText"], if (day) shadowedGlass else brightestGlass, 3f)
            check("соседние станции в Лупе", text.copy(alpha = loupeNeighbourAlpha).compositeOver(glass), glass)
            check("отмена Лупы", text, glass)
            check("граница Лупы", colors["accent"], glass, 3f)
            check("граница отмены Лупы", colors["edge"], glass, 3f)
        }
    }

    @Test fun colourRolesMatchTheApprovedPrecisionAmberSwatches() {
        val light = AppearanceColors(ResolvedTheme.Light)
        val dark = AppearanceColors(ResolvedTheme.Dark)
        assertEquals(Color(0xFFCDC2AD), light["bg"])
        assertEquals(Color(0xFFF0E7D6), light["surface2"])
        assertEquals(Color(0xFFF6E8C7), light["surface"])
        assertEquals(Color(0xFF29251F), light["readout"])
        assertEquals(Color(0xFF2D2924), dark["bg"])
        assertEquals(Color(0xFF39352E), dark["surface2"])
        assertEquals(Color(0xFF1A1A16), dark["surface"])
        assertEquals(Color(0xFFFFCE83), dark["readout"])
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
