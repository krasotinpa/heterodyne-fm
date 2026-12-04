package fm.heterodyne.ui.compose

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import fm.heterodyne.ui.contract.*

internal val RegionView.displayName: String get() {
    val place = areaName?.let { "$it / $name" } ?: name
    val count = stationCount ?: return place
    val unit = when {
        count % 100 in 11..14 -> "станций"
        count % 10 == 1 -> "станция"
        count % 10 in 2..4 -> "станции"
        else -> "станций"
    }
    return "$place · $count $unit"
}

@Composable
internal fun ColumnScope.RegionPicker(screen: StationsView, enabled: Set<Control>, firstChoice: Boolean,
                                      send: (RadioAction) -> Unit, close: () -> Unit) {
    val gap = tokenDp("size.settings.gap")
    val colors = LocalAppearanceColors.current
    val focus = LocalFocusManager.current
    var query by remember { mutableStateOf("") }
    var deleting by remember(query) { mutableStateOf<RegionView?>(null) }
    val rows = remember(screen.regions, query) { screen.regions.matchingRegions(query) }
    val list = remember(rows, query, screen.activeRegionId) {
        val first = if (query.isBlank()) rows.indexOfFirst { it.id == screen.activeRegionId }.coerceAtLeast(0) else 0
        LazyListState(first)
    }

    BackHandler { if (deleting != null) deleting = null else close() }
    if (firstChoice) Label("Выберите город", 24)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
        Control(if (firstChoice) "Пропустить" else "← Настройки", true, close, Modifier.width(tokenDp("size.setSwitcher.width")), settings = true)
        val hint = "Поиск по региону и городу"
        BasicTextField(query, { query = it }, Modifier.weight(1f).testTag("city-query").semantics { contentDescription = hint },
            textStyle = designTextStyle("settingsBody", colors["text"]), cursorBrush = SolidColor(colors["text"]), singleLine = true,
            decorationBox = { field ->
                Box(Modifier.fillMaxWidth().heightIn(min = tokenDp("size.settings.target")).background(colors["surface2"])
                    .padding(horizontal = tokenDp("space.section")), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Label(hint, 18, colors["muted"])
                    field()
                }
            })
        if (query.isNotEmpty()) Control("Очистить", true, { query = ""; focus.clearFocus() },
            Modifier.width(tokenDp("size.setSwitcher.width")), settings = true)
    }
    if (rows.isEmpty()) Label("Ничего не найдено", 18)
    LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("settings-regions"), state = list) {
        items(rows, key = { it.id }) { option ->
            val selected = option.id == screen.activeRegionId
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                val label = option.displayName + (if (option.obsolete) " · устарел" else "") + (if (selected) " ✓" else "")
                Control(label, Control.SelectRegion in enabled, {
                    send(RadioAction.SelectRegion(option.id))
                    close()
                }, Modifier.weight(1f).heightIn(min = tokenDp("size.settings.regionRow")),
                    selected = selected, settings = true, settingsCard = true)
                if (option.obsolete) Control("Удалить", Control.DeleteObsoleteRegion in enabled, { deleting = option },
                    Modifier.width(tokenDp("size.settings.regionRow") * 2), description = "Удалить Регион ${option.displayName}", settings = true)
            }
        }
    }
    deleting?.let { target ->
        Label("Удалить Регион «${target.displayName}» и все его Подборки?", 18)
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            Control("Отмена", true, { deleting = null }, Modifier.weight(1f), settings = true)
            Control("Удалить Регион и Подборки", Control.DeleteObsoleteRegion in enabled, {
                send(RadioAction.DeleteObsoleteRegion(target.id))
                deleting = null
            }, Modifier.weight(1f), settings = true)
        }
    }
}
