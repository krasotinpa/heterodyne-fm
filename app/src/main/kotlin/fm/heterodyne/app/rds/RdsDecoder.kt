package fm.heterodyne.app.rds

import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

internal data class RdsReadout(val pi: Int?, val ps: String?, val rt: String?, val accepted: Int, val possible: Int,
                               val display: ProgrammeFields? = null)

/** One tuning epoch. Input is the discriminator output at 240 kHz, before audio filtering. */
internal class RdsDecoder(private val millis: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val text = RdsText()
    private val publication = RdsPublication()
    private data class Bucket(val second: Long, val ticks: Long, val accepted: Int)
    private val buckets = AtomicReferenceArray<Bucket>(60)
    private var publishedTicks = 0L
    private var newGroups = 0
    private var textChanged = false
    @Volatile private var fields = RdsReadout(null, null, null, 0, 0)
    private var ticks = 0L
    private var pendingSince = 0L
    private var best = -1
    private var a: Int? = null
    private var b: Int? = null
    private var c: Int? = null
    private var d: Int? = null
    private val lanes = Array(16) { RdsBlocks(::candidate) }
    private val previousI = DoubleArray(16)
    private val previousQ = DoubleArray(16)
    private val iBins = DoubleArray(16)
    private val qBins = DoubleArray(16)
    private var index = 0
    private var oscillator = 0
    private var clock = 0
    private var i1 = 0.0
    private var i2 = 0.0
    private var i3 = 0.0
    private var q1 = 0.0
    private var q2 = 0.0
    private var q3 = 0.0
    private var iSum = 0.0
    private var qSum = 0.0

    fun sample(mpx: Double) {
        // 57/240 = 19/80. Differential detection also works with an unknown carrier phase.
        i1 += alpha * (mpx * cosine[oscillator] - i1)
        q1 += alpha * (mpx * sine[oscillator] - q1)
        i2 += alpha * (i1 - i2)
        q2 += alpha * (q1 - q2)
        i3 += alpha * (i2 - i3)
        q3 += alpha * (q2 - q3)
        oscillator += 19
        if (oscillator >= 80) oscillator -= 80
        iSum += i3
        qSum += q3
        clock += 19
        if (clock < 240) return
        clock -= 240

        // 19 kHz = 16 bins per 1187.5 bit/s symbol. Test all timing phases.
        iBins[index] = iSum
        qBins[index] = qSum
        iSum = 0.0
        qSum = 0.0
        var i = 0.0
        var q = 0.0
        for (n in 0 until 8) {
            val early = (index + 1 + n) and 15
            val late = (early + 8) and 15
            i += iBins[late] - iBins[early]
            q += qBins[late] - qBins[early]
        }
        lanes[index].bit(if (i * previousI[index] + q * previousQ[index] < 0) 1 else 0)
        previousI[index] = i
        previousQ[index] = q
        index = (index + 1) and 15
        ticks++
        if (best >= 0 && ticks - pendingSince >= 32) {
            text.group(a, b, c, d)
            publication.group(a, b, c, d, millis())
            textChanged = true
            if (a != null && b != null && c != null && d != null) newGroups++
            best = -1
        }
        if (text.pi != null && ticks % GROUP_TICKS == 0L && best < 0 && lanes.none { it.locked }) {
            text.clear()
            publication.lostSync()
            textChanged = true
        }
    }

    private fun candidate(a: Int?, b: Int?, c: Int?, d: Int?, score: Int) {
        // Adjacent phases often decode the same physical group. Count only the best checked copy.
        if (best < 0) pendingSince = ticks
        if (score > best) {
            this.a = a; this.b = b; this.c = c; this.d = d
            best = score
        }
    }

    /** Single IQ writer publishes after a block. Diagnostics can read even while input is stalled. */
    fun publishBlock() {
        val now = millis() / 1000
        val slot = Math.floorMod(now, 60L).toInt()
        val previous = buckets[slot]?.takeIf { it.second == now }
        buckets.set(slot, Bucket(now, (previous?.ticks ?: 0) + ticks - publishedTicks, (previous?.accepted ?: 0) + newGroups))
        publishedTicks = ticks
        newGroups = 0
        if (textChanged) {
            fields = RdsReadout(text.pi, text.ps, text.rt, 0, 0)
            textChanged = false
        }
    }

    fun readout(): RdsReadout {
        val time = millis()
        val now = time / 1000
        var bins = 0L
        var accepted = 0
        for (index in 0 until buckets.length()) {
            val bucket = buckets[index] ?: continue
            if (now - bucket.second in 0..59) {
                bins += bucket.ticks
                accepted += bucket.accepted
            }
        }
        val possible = ((bins + GROUP_TICKS - 1) / GROUP_TICKS).toInt()
        return fields.copy(accepted = accepted, possible = possible, display = publication.at(time))
    }

    private companion object {
        const val GROUP_TICKS = 16 * 104
        val cosine = DoubleArray(80) { cos(2 * PI * it / 80) }
        val sine = DoubleArray(80) { -sin(2 * PI * it / 80) }
        val alpha = 1 - exp(-2 * PI * 3600 / 240000)
    }
}
