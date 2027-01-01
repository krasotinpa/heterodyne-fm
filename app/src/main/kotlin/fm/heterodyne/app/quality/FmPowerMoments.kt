package fm.heterodyne.app.quality

import fm.heterodyne.app.audio.FmMonoDemodulator
import kotlin.math.log10
import kotlin.math.sqrt

internal enum class QualityStatus { ESTIMATED, UNRESOLVED_SIGNAL, UNRESOLVED_NOISE, RAIL_HIT }

/** M₂M₄ control from #540. Read only after WINDOW complete pairs. */
internal class FmPowerMoments {
    private var sumPower = 0.0
    private var sumPowerSquared = 0.0
    var railPairs = 0
        private set

    fun add(i: Int, q: Int) {
        val centeredI = i - 127.5
        val centeredQ = q - 127.5
        val power = centeredI * centeredI + centeredQ * centeredQ
        sumPower += power
        sumPowerSquared += power * power
        if (i == 0 || i == 255 || q == 0 || q == 255) railPairs++
    }

    private val meanPower get() = sumPower / WINDOW
    private val signalSquared get() = 2.0 * meanPower * meanPower - sumPowerSquared / WINDOW
    val powerDbfs get() = 10 * log10(meanPower / (2 * 127.5 * 127.5))
    val status get() = when {
        railPairs > 0 -> QualityStatus.RAIL_HIT
        signalSquared <= 6.0 * meanPower * meanPower / sqrt(WINDOW.toDouble()) -> QualityStatus.UNRESOLVED_SIGNAL
        sqrt(signalSquared) >= meanPower -> QualityStatus.UNRESOLVED_NOISE
        else -> QualityStatus.ESTIMATED
    }
    val snrDb: Double? get() {
        if (status != QualityStatus.ESTIMATED) return null
        val signal = sqrt(signalSquared)
        return 10 * log10(signal / (meanPower - signal))
    }

    companion object {
        const val WINDOW = FmMonoDemodulator.IQ_RATE / 2
    }
}
