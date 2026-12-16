package fm.heterodyne.ui.compose

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import fm.heterodyne.ui.contract.*

private val RegionView.place get() = areaName?.let { "$it / $name" } ?: name
private val RegionView.mark get() = if (obsolete) " · устарел" else ""
internal val RegionView.markedName get() = place + mark

private fun Int.quantity(one: String, few: String, many: String): String {
    val unit = when {
        this % 100 in 11..14 -> many
        this % 10 == 1 -> one
        this % 10 in 2..4 -> few
        else -> many
    }
    return "$this $unit"
}

@Composable
internal fun RegionPicker(screen: StationsView, enabled: Set<Control>, skip: Boolean,
                          send: (RadioAction) -> Unit, close: () -> Unit) {
    val gap = tokenDp("size.settings.gap")
    val colors = LocalAppearanceColors.current
    val focus = LocalFocusManager.current
    val index = screen.regionIndex
    val active = index.byId[screen.activeRegionId]
    var query by remember { mutableStateOf("") }
    val searching = query.isNotEmpty()
    val areas = remember(index) { index.areas.keys.toList() }
    val selectedArea = if (active == null) areas.firstOrNull() else active.areaName
    var area by remember(index, searching) { mutableStateOf(selectedArea) }
    var quick by remember(index, searching) { mutableStateOf(false) }
    val left = remember(index, searching) { LazyListState(areas.indexOf(selectedArea).coerceAtLeast(0)) }
    val rows = when {
        searching -> remember(index, query) { index.cities.matchingRegions(query) }
        quick -> screen.frequentIds.mapNotNull(index.byId::get)
        else -> index.areas[area].orEmpty()
    }
    // A successful selection updates the tick, never the scroll position or query.
    val right = remember(index, area, quick, query) {
        val first = if (searching || quick) 0 else rows.indexOf(active).coerceAtLeast(0)
        LazyListState(first)
    }
    var deleting by remember(index, area, quick, query) { mutableStateOf<RegionView?>(null) }
    BackHandler { if (deleting != null) deleting = null else close() }

    val spacing = if (searching) 2.dp else gap
    Column(Modifier.fillMaxSize().background(colors["bg"]).imePadding().padding(horizontal = gap, vertical = spacing),
        verticalArrangement = Arrangement.spacedBy(spacing)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
            if (searching) ParkingNote("Во всех регионах · ${rows.size}") else ParkingHeading("Выберите город")
            BasicText(active?.markedName ?: "Город не выбран", Modifier.weight(1f),
                style = designTextStyle(if (searching) "settingsNote" else "settingsBody", colors["accentText"]).copy(textAlign = TextAlign.End))
        }
        screen.dataIssue?.let { ParkingText(it.text()) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
            val button = Modifier.width(tokenDp("size.setSwitcher.widthLarge"))
            Control(if (skip) "Пропустить" else "← Настройки", true, close, button.pickerFocus(colors["text"]), settings = true)
            val hint = "Поиск по региону и городу"
            BasicTextField(query, { query = it }, Modifier.weight(1f).pickerFocus(colors["text"]).testTag("city-query").semantics { contentDescription = hint },
                textStyle = designTextStyle("settingsBody", colors["text"]), cursorBrush = SolidColor(colors["text"]), singleLine = true,
                decorationBox = { field ->
                    Box(Modifier.fillMaxWidth().heightIn(min = tokenDp("size.settings.target"))
                        .background(colors["surface"], RoundedCornerShape(gap)).border(tokenDp("line.stroke"), colors["edge"], RoundedCornerShape(gap))
                        .padding(horizontal = tokenDp("space.section")), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) ParkingText(hint, colors["muted"])
                        field()
                    }
                })
            if (searching) Control("Очистить", true, { query = ""; focus.clearFocus() }, button.pickerFocus(colors["text"]), settings = true)
            else if (screen.frequentIds.isNotEmpty()) Control(if (quick) "К городам" else "Частые", true, {
                focus.clearFocus()
                if (quick) {
                    area = selectedArea
                    left.requestScrollToItem(areas.indexOf(area).coerceAtLeast(0))
                }
                quick = !quick
            }, button.pickerFocus(colors["text"]), settings = true)
        }
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(gap)) {
            if (!searching) Column(Modifier.weight(0.42f), verticalArrangement = Arrangement.spacedBy(gap)) {
                Heading("Регионы · ${areas.size}", "Городов")
                LazyColumn(Modifier.testTag("settings-areas"), state = left, verticalArrangement = Arrangement.spacedBy(tokenDp("space.plateGap"))) {
                    items(areas) { name ->
                        PickerRow(name ?: "Без территории", index.areas.getValue(name).size.toString(),
                            Modifier.fillMaxWidth().testTag("area:$name"), selected = !quick && area == name) {
                            area = name
                            quick = false
                        }
                    }
                }
            }
            Column(Modifier.weight(0.58f), verticalArrangement = Arrangement.spacedBy(gap)) {
                if (!searching) Heading(if (quick) "Часто выбираете" else area ?: "Без территории",
                    rows.size.quantity("город", "города", "городов"))
                if (rows.isEmpty()) ParkingText("Ничего не найдено")
                LazyColumn(Modifier.fillMaxWidth().testTag("settings-regions"), state = right,
                    verticalArrangement = Arrangement.spacedBy(tokenDp("space.plateGap"))) {
                    items(rows, key = if (quick) null else { city -> city.id }) { city ->
                        val selected = city.id == screen.activeRegionId
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            PickerRow(city.name + city.mark + if (selected) " ✓" else "",
                                city.stationCount?.quantity("станция", "станции", "станций"),
                                Modifier.weight(1f).testTag("city:${city.id}"), selected,
                                subtitle = city.areaName.takeIf { searching || quick }, enabled = Control.SelectRegion in enabled) {
                                send(RadioAction.SelectRegion(city.id))
                            }
                            if (city.obsolete) Control("Удалить", Control.DeleteObsoleteRegion in enabled, {
                                focus.clearFocus()
                                deleting = city
                            }, Modifier.width(tokenDp("size.setSwitcher.width")).pickerFocus(colors["text"]), description = "Удалить Регион ${city.place}", settings = true)
                        }
                    }
                }
            }
        }
        deleting?.let { target ->
            ParkingText("Удалить Регион «${target.place}» и все его Подборки?")
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                Control("Отмена", true, { deleting = null }, Modifier.weight(1f).pickerFocus(colors["text"]), settings = true)
                Control("Удалить Регион и Подборки", Control.DeleteObsoleteRegion in enabled, {
                    send(RadioAction.DeleteObsoleteRegion(target.id))
                    deleting = null
                }, Modifier.weight(1f).pickerFocus(colors["text"]), settings = true)
            }
        }
    }
}

@Composable
private fun Heading(title: String, count: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(tokenDp("space.section"))) {
        ParkingHeading(title, Modifier.weight(1f))
        ParkingNote(count, LocalAppearanceColors.current["muted"])
    }
}

@Composable
private fun PickerRow(title: String, count: String?, modifier: Modifier, selected: Boolean,
                      subtitle: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = LocalAppearanceColors.current
    val focusColor = colors[if (selected) "accentText" else "text"]
    Control(title, enabled, onClick, modifier.pickerFocus(focusColor), selected = selected, settings = true) { color ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(tokenDp("size.settings.gap"))) {
            Column(Modifier.weight(1f)) {
                ParkingText(title, color)
                if (subtitle != null) ParkingNote(subtitle, if (selected) color else colors["muted"])
            }
            if (count != null) BasicText(count, Modifier.widthIn(min = tokenDp("size.touch.min")),
                style = designTextStyle("settingsNote", color).copy(textAlign = TextAlign.End))
        }
    }
}

@Composable
private fun Modifier.pickerFocus(color: Color): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }.drawWithContent {
        drawContent()
        if (focused) {
            val width = tokenDp("line.focus").toPx()
            val inset = tokenDp("line.focusOffset").toPx() + width / 2
            drawRoundRect(color, Offset(inset, inset), Size(size.width - 2 * inset, size.height - 2 * inset),
                CornerRadius(tokenDp("radius.m").toPx() - inset), style = Stroke(width))
        }
    }
}
