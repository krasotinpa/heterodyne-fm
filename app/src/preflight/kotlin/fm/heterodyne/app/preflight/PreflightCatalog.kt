package fm.heterodyne.app.preflight

import android.content.Context
import fm.heterodyne.app.stations.AssetsCatalogReader
import fm.heterodyne.app.stations.CatalogReader
import fm.heterodyne.app.stations.HttpsCatalogReader

/** Fixture bytes pass the same parser and atomic installation as HTTPS. */
class PreflightCatalog(context: Context, mode: String) : CatalogReader by when (mode) {
    "https" -> HttpsCatalogReader()
    "fixture" -> AssetsCatalogReader { context.assets.open("catalog-fixture/$it") }
    "failure" -> CatalogReader { throw java.io.IOException("Synthetic offline fixture") }
    else -> throw IllegalArgumentException("Unknown preflight catalog mode")
}
