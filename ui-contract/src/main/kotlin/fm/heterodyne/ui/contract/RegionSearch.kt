package fm.heterodyne.ui.contract

import java.text.Normalizer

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
