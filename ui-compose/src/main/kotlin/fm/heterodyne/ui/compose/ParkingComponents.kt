package fm.heterodyne.ui.compose

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size

@Composable
internal fun ParkingText(text: String, color: Color = parkingInk(LocalAppearanceColors.current, "text"), modifier: Modifier = Modifier) {
    BasicText(text, modifier, style = designSettingsTextStyle("settingsBody", color))
}

@Composable
internal fun ParkingNote(text: String, color: Color = parkingInk(LocalAppearanceColors.current, "muted"), modifier: Modifier = Modifier) {
    BasicText(text, modifier, style = designSettingsTextStyle("settingsNote", color))
}

@Composable
internal fun ParkingHeading(text: String, modifier: Modifier = Modifier) {
    BasicText(text, modifier, style = designSettingsTextStyle("settingsGroup", parkingInk(LocalAppearanceColors.current, "text")))
}

internal fun parkingInk(colors: AppearanceColors, token: String): Color = panelInk(colors, token)

@Composable
internal fun ParkingBar(title: String, action: @Composable RowScope.() -> Unit = {}) {
    val ink = parkingInk(LocalAppearanceColors.current, "text")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        BasicText(title, Modifier.weight(1f), style = designSettingsTextStyle("settingsGroup", ink)
            .copy(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold))
        action()
    }
}

@Composable
internal fun ParkingChoiceLabel(title: String, chosen: Boolean, color: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (chosen) ParkingText("✓", color, Modifier.clearAndSetSemantics {})
        ParkingText(title, color)
    }
}

@Composable
internal fun ParkingPanelTitle(title: String) {
    ParkingText(title, parkingInk(LocalAppearanceColors.current, "accentText"))
}

@Composable
internal fun Modifier.parkingField(): Modifier {
    val colors = LocalAppearanceColors.current
    val shape = RoundedCornerShape(8.dp)
    return clip(shape).background(colors["surface"], shape).border(2.dp, parkingInk(colors, "edge"), shape)
}

@Composable
internal fun Modifier.parkingEditorRow(): Modifier {
    val colors = LocalAppearanceColors.current
    val shape = RoundedCornerShape(8.dp)
    return clip(shape).background(parkingInk(colors, "surface2"), shape)
        .border(1.dp, parkingInk(colors, "edge").copy(alpha = .52f), shape)
}

@Composable
internal fun RowScope.StationLabel(name: String, frequencyKhz: Int) {
    val color = parkingInk(LocalAppearanceColors.current, "text")
    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
        BasicText(name, style = designTextStyle("settingsBody", color).copy(fontSize = 21.sp, lineHeight = 23.sp),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicText("${formatStationFrequency(frequencyKhz)} МГц",
            style = designTextStyle("settingsNote", parkingInk(LocalAppearanceColors.current, "muted"))
                .copy(fontSize = 20.sp, lineHeight = 23.sp), maxLines = 1)
    }
}

@Composable
internal fun ParkingMenuItem(text: String, active: Boolean, minHeight: Dp, pick: () -> Unit) {
    val colors = LocalAppearanceColors.current
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val shape = RoundedCornerShape(8.dp)
    val color = parkingInk(colors, if (active) "accentText" else "text")
    Box(Modifier.fillMaxWidth().heightIn(min = minHeight).clip(shape)
        .then(if (active) Modifier.background(colors["surface"], shape) else Modifier)
        .then(if (focused) Modifier.border(tokenDp("line.focus"), color, shape) else Modifier)
        .semantics { selected = active }
        .clickable(interactionSource = interactions, indication = LocalIndication.current, role = Role.Tab, onClick = pick),
        contentAlignment = Alignment.CenterStart) {
        if (active) Box(Modifier.matchParentSize().padding(end = 1.dp).drawMenuIndicator(color))
        BasicText(text, Modifier.padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            style = designSettingsTextStyle("settingsBody", color))
    }
}

private fun Modifier.drawMenuIndicator(color: Color): Modifier = drawBehind {
    drawRect(color, size = Size(5.dp.toPx(), size.height))
}

@Composable
internal fun EditorIcon(text: String, description: String, enabled: Boolean, click: () -> Unit) {
    val colors = LocalAppearanceColors.current
    Box(Modifier.size(DesignTokens.number("size.editorRow.iconButton").dp)
        .semantics { contentDescription = description }
        .clickable(enabled = enabled, role = Role.Button, onClick = click), contentAlignment = Alignment.Center) {
        BasicText(text, style = designTextStyle("title", colors["text"]))
    }
}

@Composable
internal fun ParkingCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalAppearanceColors.current
    val shape = RoundedCornerShape(11.dp)
    Column(modifier.background(colors["surface"], shape).border(1.dp, parkingInk(colors, "edge"), shape)
        .padding(horizontal = 18.dp, vertical = 15.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

@Composable
internal fun DeveloperBadge(enabled: Boolean, modifier: Modifier = Modifier) {
    if (!enabled) return
    val colors = LocalAppearanceColors.current
    BasicText("РАЗРАБОТЧИК", modifier
        .background(colors["bg"], RoundedCornerShape(DesignTokens.number("radius.s").dp))
        .border(DesignTokens.number("line.edge").dp, colors["accentText"], RoundedCornerShape(DesignTokens.number("radius.s").dp))
        .padding(horizontal = tokenDp("space.plateGap"), vertical = 2.dp), style = designTextStyle("indicator", colors["accentText"]))
}
