package fm.heterodyne.app.stations

import java.util.Collections
import org.json.JSONObject

data class Region(val id: String, val name: String, val areaName: String? = null, val areaId: String? = null)
data class CatalogSource(val text: String, val url: String)
data class CatalogStation(val id: String, val name: String, val frequencyKhz: Int) {
    fun copyEntry() = StationEntry(frequencyKhz, name, id)
}
data class StationEntry(val frequencyKhz: Int, val name: String? = null, val catalogId: String? = null)

data class Catalog(
    val schema: Int,
    val revision: String,
    val region: Region,
    val source: CatalogSource,
    val stations: List<CatalogStation>,
) {
    companion object {
        fun parse(text: String): Catalog {
            val root = JSONObject(text)
            require(root.getInt("schema") == 1)
            val region = root.getJSONObject("region")
            val source = root.getJSONObject("source")
            val rows = root.getJSONArray("stations")
            val stations = (0 until rows.length()).mapNotNull { index ->
                val row = rows.getJSONObject(index)
                if (row.getString("band") != "FM") return@mapNotNull null
                CatalogStation(row.getString("id"), row.getString("name"), row.getInt("frequencyKhz"))
            }
            require(stations.map { it.id }.distinct().size == stations.size)
            return Catalog(1, root.getString("revision"), Region(region.getString("id"), region.getString("name")),
                CatalogSource(source.getString("text"), source.getString("url")), Collections.unmodifiableList(stations))
        }
    }
}

enum class ChangeError { DUPLICATE_NAME, INVALID_NAME, INVALID_FREQUENCY, DUPLICATE_FREQUENCY, NOT_FOUND, LAST_SELECTION }
data class Change<out T>(val value: T? = null, val error: ChangeError? = null)

// Private construction keeps duplicate entries out of every aggregate instance.
@ConsistentCopyVisibility
data class StationSelection private constructor(val name: String, val entries: List<StationEntry>) {
    init {
        require(name.isNotBlank())
        require(entries.distinctBy { it.frequencyKhz }.size == entries.size)
    }
    fun add(entry: StationEntry): Change<StationSelection> {
        if (entries.any { it.frequencyKhz == entry.frequencyKhz }) {
            return Change(error = ChangeError.DUPLICATE_FREQUENCY)
        }
        return Change(StationSelection(name, Collections.unmodifiableList(entries + entry.copy())))
    }
    fun rename(name: String): Change<StationSelection> = if (name.isBlank()) Change(error = ChangeError.INVALID_NAME)
        else Change(StationSelection(name, entries))

    fun editStation(entry: StationEntry, name: String): Change<StationSelection> {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.length > 32) return Change(error = ChangeError.INVALID_NAME)
        val index = entries.indexOfFirst { it.frequencyKhz == entry.frequencyKhz }
        if (index < 0) return Change(error = ChangeError.NOT_FOUND)
        return Change(StationSelection(this.name, Collections.unmodifiableList(entries.mapIndexed { i, existing ->
            if (i == index) existing.copy(name = trimmed) else existing
        })))
    }

    fun remove(entry: StationEntry): Change<StationSelection> {
        val index = entries.indexOfFirst { it.frequencyKhz == entry.frequencyKhz }
        if (index < 0) return Change(error = ChangeError.NOT_FOUND)
        return Change(StationSelection(name, Collections.unmodifiableList(entries.filterIndexed { i, _ -> i != index })))
    }
    fun move(from: Int, to: Int): Change<StationSelection> {
        if (from !in entries.indices || to !in entries.indices) return Change(error = ChangeError.NOT_FOUND)
        val reordered = entries.toMutableList()
        reordered.add(to, reordered.removeAt(from))
        return Change(StationSelection(name, Collections.unmodifiableList(reordered)))
    }
    companion object {
        fun empty(name: String): StationSelection = StationSelection(name, emptyList())
    }
}

@ConsistentCopyVisibility
data class RegionSelections private constructor(val selections: List<StationSelection>, val activeName: String) {
    init {
        require(selections.isNotEmpty())
        require(selections.map { it.name }.distinct().size == selections.size)
        require(selections.count { it.name == activeName } == 1)
    }
    val active: StationSelection get() = selections.first { it.name == activeName }
    fun createSelection(name: String): Change<RegionSelections> = when {
        name.isBlank() -> Change(error = ChangeError.INVALID_NAME)
        selections.any { it.name == name } -> Change(error = ChangeError.DUPLICATE_NAME)
        else -> Change(RegionSelections(Collections.unmodifiableList(selections + StationSelection.empty(name)), activeName))
    }
    fun activate(name: String): Change<RegionSelections> = if (selections.none { it.name == name }) {
        Change(error = ChangeError.NOT_FOUND)
    } else Change(RegionSelections(selections, name))
    fun replaceActive(selection: StationSelection): RegionSelections {
        require(selection.name == activeName)
        return RegionSelections(Collections.unmodifiableList(selections.map { if (it.name == activeName) selection else it }), activeName)
    }
    fun rename(name: String, newName: String): Change<RegionSelections> = when {
        selections.none { it.name == name } -> Change(error = ChangeError.NOT_FOUND)
        newName.isBlank() -> Change(error = ChangeError.INVALID_NAME)
        newName != name && selections.any { it.name == newName } -> Change(error = ChangeError.DUPLICATE_NAME)
        else -> Change(RegionSelections(Collections.unmodifiableList(selections.map {
            if (it.name == name) it.rename(newName).value!! else it
        }), if (activeName == name) newName else activeName))
    }
    fun delete(name: String): Change<RegionSelections> = when {
        selections.none { it.name == name } -> Change(error = ChangeError.NOT_FOUND)
        selections.size == 1 -> Change(error = ChangeError.LAST_SELECTION)
        else -> {
            val remaining = selections.filter { it.name != name }
            Change(RegionSelections(Collections.unmodifiableList(remaining),
                if (activeName == name) remaining.first().name else activeName))
        }
    }
    companion object {
        internal fun restore(selections: List<StationSelection>, activeName: String) = RegionSelections(Collections.unmodifiableList(selections.toList()), activeName)
        fun defaults() = RegionSelections(listOf(StationSelection.empty("Основной")), "Основной")
    }
}

data class SessionStation(val frequencyKhz: Int) {
    init {
        require(fm.heterodyne.app.module.isSelectableFrequency(
            fm.heterodyne.app.module.Band.FM, frequencyKhz))
    }
}

data class CityVisit(val id: String, val count: Long)

data class StationsState(
    val selectedRegion: String?,
    val regions: Map<String, RegionSelections>,
    val lastStation: SessionStation? = null,
    val lastPlayed: Boolean = false,
    val regionNames: Map<String, String> = emptyMap(),
    val regionAreaNames: Map<String, String> = emptyMap(),
    // Newest first. Stable sorting resolves ties without relying on the device clock.
    val cityVisits: List<CityVisit> = emptyList(),
) {
    val frequentIds: List<String> = Collections.unmodifiableList(cityVisits.sortedByDescending { it.count }.take(5).map { it.id })

    fun selectCity(id: String): StationsState {
        if (id == selectedRegion) return this
        val count = cityVisits.firstOrNull { it.id == id }?.count ?: 0L
        return copy(selectedRegion = id, regions = regions + (id to regionSelections(id)),
            cityVisits = listOf(CityVisit(id, count + 1)) + cityVisits.filterNot { it.id == id })
    }

    fun regionSelections(id: String?): RegionSelections = regions[id] ?: RegionSelections.defaults()

    companion object {
        fun defaults() = StationsState(null, emptyMap())
    }
}
