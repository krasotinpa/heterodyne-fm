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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp

@Composable
internal fun ParkingText(text: String, color: Color = LocalAppearanceColors.current["text"], modifier: Modifier = Modifier) {
    BasicText(text, modifier, style = designSettingsTextStyle("settingsBody", color))
}

@Composable
internal fun ParkingNote(text: String, color: Color = LocalAppearanceColors.current["text"], modifier: Modifier = Modifier) {
    BasicText(text, modifier, style = designSettingsTextStyle("settingsNote", color))
}

@Composable
internal fun ParkingHeading(text: String, modifier: Modifier = Modifier) {
    BasicText(text, modifier, style = designSettingsTextStyle("settingsGroup", LocalAppearanceColors.current["text"]))
}

@Composable
internal fun RowScope.StationLabel(name: String, frequencyKhz: Int) {
    val color = LocalAppearanceColors.current["text"]
    BasicText(name, Modifier.weight(1f).padding(horizontal = tokenDp("space.plateGap")),
        style = designTextStyle("settingsBody", color), maxLines = 1, overflow = TextOverflow.Ellipsis)
    BasicText("${formatStationFrequency(frequencyKhz)} МГц", style = designTextStyle("settingsNote", color), maxLines = 1)
}

@Composable
internal fun ParkingMenuItem(text: String, active: Boolean, pick: () -> Unit) {
    val colors = LocalAppearanceColors.current
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val shape = RoundedCornerShape(tokenDp("radius.m"))
    Box(Modifier.fillMaxWidth().heightIn(min = tokenDp("size.parkMenu.item"))
        .background(colors[if (active) "accentSoft" else "surface"], shape)
        .then(if (focused) Modifier.border(tokenDp("line.focus"), colors["text"], shape) else Modifier)
        .semantics { selected = active }
        .clickable(interactionSource = interactions, indication = LocalIndication.current, role = Role.Tab, onClick = pick),
        contentAlignment = Alignment.CenterStart) {
        if (active) Box(Modifier.padding(start = 4.dp).width(4.dp).height(28.dp)
            .background(colors["accentText"], RoundedCornerShape(2.dp)))
        BasicText(text, Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            style = designTextStyle("settingsBody", colors["text"]).copy(
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium),
            maxLines = 2)
    }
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
    Column(modifier.background(LocalAppearanceColors.current["surface"], RoundedCornerShape(DesignTokens.number("radius.xl").dp))
        .padding(DesignTokens.number("space.cardPadding").dp),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.number("space.plateGap").dp), content = content)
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
