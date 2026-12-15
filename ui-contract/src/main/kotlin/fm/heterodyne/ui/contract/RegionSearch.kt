package fm.heterodyne.ui.contract

import java.text.Normalizer

/** The publisher groups the sorted rows once when a snapshot or its obsolete cities change. */
data class RegionIndex(val cities: List<RegionView>) {
    val areas: Map<String?, List<RegionView>> = java.util.Collections.unmodifiableMap(
        cities.groupBy { it.areaName }.mapValues { java.util.Collections.unmodifiableList(it.value) })
    val byId: Map<String, RegionView> = java.util.Collections.unmodifiableMap(cities.associateBy { it.id })
}

private val word = Regex("[\\p{L}\\p{N}]+")

fun normalizedRegionName(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFC).lowercase().replace('ё', 'е')

internal fun regionWords(text: String) = word.findAll(normalizedRegionName(text)).map { it.value }.toList()

/** Keeps territory/city order within exact city names and other prefix matches. */
fun List<RegionView>.matchingRegions(query: String): List<RegionView> {
    if (query.isBlank()) return this
    val terms = regionWords(query)
    if (terms.isEmpty()) return this
    val exact = mutableListOf<RegionView>()
    val other = mutableListOf<RegionView>()
    for (region in this) {
        if (terms.all { term -> region.searchableWords.any { it.startsWith(term) } }) {
            if (terms.containsAll(region.cityWords)) exact.add(region) else other.add(region)
        }
    }
    return exact + other
}
