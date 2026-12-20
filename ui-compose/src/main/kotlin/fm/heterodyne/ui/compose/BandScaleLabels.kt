package fm.heterodyne.ui.compose

// The product scale covers FM only.
internal fun bandFraction(frequencyKhz: Int): Float =
    ((frequencyKhz - 87500) / 20500f).coerceIn(0f, 1f)

/** Labels in the approved Variant A ruler, in frequency order. */
internal fun scaleFrequencyLabels(): List<Pair<Int, String>> =
    listOf(87500 to "87,5") + (90000..108000 step 2000).map { it to (it / 1000).toString() }

/** Keep adjacent marks disjoint, including a confirmed frequency outside the catalog. */
internal fun scaleMarkWidth(
    frequencyKhz: Int, frequencies: List<Int>, width: Float,
    preferredWidth: Float, highlighted: Boolean,
): Float {
    val position = bandFraction(frequencyKhz)
    val gap = frequencies.asSequence().filter { it != frequencyKhz }
        .map { kotlin.math.abs(bandFraction(it) - position) * width }
        .minOrNull() ?: return preferredWidth
    return minOf(preferredWidth, gap * if (highlighted) .8f else .4f)
}
