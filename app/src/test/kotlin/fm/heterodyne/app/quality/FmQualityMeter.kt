package fm.heterodyne.app.quality

internal data class QualityReading(
    val frequencyHz: Int,
    val startPair: Long,
    val endPair: Long,
    val status: QualityStatus,
    val snrDb: Double?,
    val powerDbfs: Double,
    val railPairs: Int,
)

/** Single-threaded replay of complete CU8 pairs. Pair positions use the original replay timeline. */
internal class FmQualityMeter(private val publish: (QualityReading) -> Unit = {}) {
    private var frequencyHz: Int? = null
    private var nextPair = 0L
    private var count = 0
    private var moments = FmPowerMoments()

    var latest: QualityReading? = null
        private set

    fun tune(frequencyHz: Int, atPair: Long) {
        require(frequencyHz > 0 && atPair >= nextPair)
        this.frequencyHz = frequencyHz
        gap(atPair)
    }

    fun gap(nextPair: Long) {
        require(nextPair >= this.nextPair)
        this.nextPair = nextPair
        latest = null
        resetWindow()
    }

    fun stop() {
        frequencyHz = null
        gap(nextPair)
    }

    fun accept(iq: ByteArray, length: Int, firstPair: Long) {
        val frequency = frequencyHz ?: return
        require(length in 0..iq.size && length % 2 == 0 && firstPair >= nextPair)
        if (firstPair > nextPair) gap(firstPair)

        for (position in 0 until length step 2) {
            val i = iq[position].toInt() and 255
            val q = iq[position + 1].toInt() and 255
            moments.add(i, q)
            nextPair++
            if (++count == WINDOW) {
                val result = estimate(frequency)
                latest = result
                resetWindow()
                publish(result)
            }
        }
    }

    private fun resetWindow() {
        count = 0
        moments = FmPowerMoments()
    }

    private fun estimate(frequencyHz: Int) = QualityReading(
        frequencyHz, nextPair - WINDOW, nextPair, moments.status, moments.snrDb,
        moments.powerDbfs, moments.railPairs,
    )

    companion object {
        const val WINDOW = FmPowerMoments.WINDOW
    }
}
