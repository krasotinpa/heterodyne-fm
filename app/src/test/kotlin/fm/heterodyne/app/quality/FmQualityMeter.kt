package fm.heterodyne.app.quality

import fm.heterodyne.app.audio.FmMonoDemodulator
import kotlin.math.log10
import kotlin.math.sqrt

internal enum class QualityStatus { ESTIMATED, UNRESOLVED_SIGNAL, UNRESOLVED_NOISE, RAIL_HIT }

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
    private var sumPower = 0.0
    private var sumPowerSquared = 0.0
    private var railPairs = 0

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
            val centeredI = i - 127.5
            val centeredQ = q - 127.5
            val power = centeredI * centeredI + centeredQ * centeredQ
            sumPower += power
            sumPowerSquared += power * power
            if (i == 0 || i == 255 || q == 0 || q == 255) railPairs++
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
        sumPower = 0.0
        sumPowerSquared = 0.0
        railPairs = 0
    }

    private fun estimate(frequencyHz: Int): QualityReading {
        val meanPower = sumPower / WINDOW
        val meanPowerSquared = meanPower * meanPower
        val signalSquared = 2.0 * meanPowerSquared - sumPowerSquared / WINDOW
        val signal = sqrt(maxOf(0.0, signalSquared))
        val noise = meanPower - signal
        val status = when {
            railPairs > 0 -> QualityStatus.RAIL_HIT
            signalSquared <= 6.0 * meanPowerSquared / sqrt(WINDOW.toDouble()) -> QualityStatus.UNRESOLVED_SIGNAL
            noise <= 0.0 -> QualityStatus.UNRESOLVED_NOISE
            else -> QualityStatus.ESTIMATED
        }
        val snrDb = if (status == QualityStatus.ESTIMATED) 10 * log10(signal / noise) else null
        return QualityReading(
            frequencyHz, nextPair - WINDOW, nextPair, status, snrDb,
            10 * log10(meanPower / (2 * 127.5 * 127.5)), railPairs,
        )
    }

    companion object {
        const val WINDOW = FmMonoDemodulator.IQ_RATE / 2
    }
}
