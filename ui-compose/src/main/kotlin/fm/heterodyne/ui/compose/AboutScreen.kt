package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp

@Composable
internal fun AboutScreen(version: String, source: CatalogSourceView?) {
    val uri = LocalUriHandler.current
    var error by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.number("space.section").dp)) {
        ParkingHeading("О приложении")
        ParkingCard(Modifier.fillMaxWidth()) {
            ParkingHeading("Heterodyne FM")
            ParkingText("Версия $version")
        }
        ParkingCard(Modifier.fillMaxWidth()) {
            ParkingText("Справочник Станций")
            val link = source ?: CatalogSourceView("vcfm.ru", "https://vcfm.ru/")
            Control("Источник: ${link.name} ↗", true, {
                try { uri.openUri(link.url) } catch (_: Exception) { error = true }
            }, description = "Открыть источник ${link.name} в браузере", settings = true)
            if (error) ParkingText("Нет приложения для открытия ссылки")
        }
    }
}
