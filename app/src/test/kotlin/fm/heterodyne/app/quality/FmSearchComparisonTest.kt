package fm.heterodyne.app.quality

import fm.heterodyne.app.audio.FmMonoDemodulator
import fm.heterodyne.app.rds.RdsDecoder
import java.io.BufferedWriter
import java.io.File
import java.lang.management.ManagementFactory
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Random
import java.util.zip.ZipFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class FmSearchComparisonTest {
    @Test fun offlineComparison() {
        val path = System.getenv("FM_SEARCH_OUTPUT")
        assumeTrue("Set FM_SEARCH_OUTPUT to replay the experiment", path != null)
        val dir = File(checkNotNull(path))
        require(dir.isAbsolute && dir.mkdir())
        dir.resolve("windows.tsv").bufferedWriter().use { windows ->
            dir.resolve("trials.tsv").bufferedWriter().use { trials ->
                dir.resolve("probes.tsv").bufferedWriter().use { probes ->
                    compare(windows, trials, probes)
                }
            }
        }
        // Every independent tuning has one outcome per method.
        val rows = dir.resolve("trials.tsv").readLines().drop(1)
        assertEquals(if (System.getenv("FM_SEARCH_ZIP") == null) 46 else 84, rows.size)
        assertTrue(rows.groupingBy { it.substringBefore('\t') }.eachCount().values.all { it == 2 })
    }

    private fun compare(windows: BufferedWriter, trials: BufferedWriter, probes: BufferedWriter) {
        probes.appendLine("id\tmethod\tleft\tright\treturn_ms")
        windows.appendLine("id\tend_ms\tphase\tspectrum\tphase_center\tspectrum_center\tsnr_db_500ms")
        trials.appendLine("id\tmethod\thz\tlabel\tquality\tfirst_ms\tresult\tat_ms\tcpu_ms\ta\tb\tc\tpilot_hz\trds_groups\tsha256")
        val clock = ManagementFactory.getThreadMXBean()
        if (!clock.isThreadCpuTimeEnabled) clock.isThreadCpuTimeEnabled = true

        fun replay(id: String, iq: ByteArray, label: String, hz: Int = 90_200_000, quality: String = "model", delay: Int = 35) {
            require(iq.size % BYTES == 0)
            val meter = FmQualityMeter()
            meter.tune(hz, 0)
            for (start in iq.indices step BYTES) {
                val chunk = iq.copyOfRange(start, start + BYTES)
                val end = start / BYTES + 1
                meter.accept(chunk, BYTES, start / 2L)
                val snr = if (end % 5 == 0) meter.latest?.snrDb ?: "NA" else ""
                val phase = evaluate(chunk, Method.PHASE)
                val spectrum = evaluate(chunk, Method.SPECTRUM)
                windows.appendLine("$id\t${end * 100}\t${phase.result}\t${spectrum.result}\t${phase.centered}\t${spectrum.centered}\t$snr")
            }
            val hash = sha256(iq)
            val extra = advisory(iq)
            val tones = if (id.startsWith("mix") || id == "buried") {
                listOf(1_000, 2_500, 3_500).joinToString("\t") { toneFraction(iq, it).toString() }
            } else "\t\t"

            val results = Method.entries.associateWith { decide(iq, it, delay) }
            val times = Method.entries.associateWith { mutableListOf<Double>() }
            repeat(5) { n ->
                for (method in if (n % 2 == 0) Method.entries else Method.entries.reversed()) {
                    val begin = clock.currentThreadCpuTime
                    val trial = decide(iq, method, delay)
                    times.getValue(method).add((clock.currentThreadCpuTime - begin) / 1e6)
                    assertEquals(results[method], trial)
                }
            }
            for ((method, trial) in results) {
                val cpu = times.getValue(method).sorted()[2]
                trials.appendLine("$id\t$method\t$hz\t$label\t$quality\t$delay\t${trial.observation}\t${trial.atMs}\t$cpu\t$tones\t${extra.pilotHz}\t${extra.groups}\t$hash")
            }
        }

        val pairs = 40 * PAIRS
        replay("clean", toneIq(pairs, 50.0, 1.0), "STOP")
        replay("weak", toneIq(pairs, 4.0, 0.8), "STOP")
        replay("same-snr", toneIq(pairs, 40.0, 8.0), "STOP")
        replay("equal-power", toneIq(pairs, 20.0, 14.1421356237), "STOP")
        replay("clipped", toneIq(pairs, 170.0, 2.0), "STOP")
        replay("noise", toneIq(pairs, 0.0, 20.0), "PASS")
        replay("carrier", toneIq(pairs, 20.0, 2.0, 0, 5_000), "PASS")
        replay("adjacent", toneIq(pairs, 50.0, 1.0, 15_000, 100_000), "PASS")
        replay("clipped-adjacent", toneIq(pairs, 170.0, 2.0, 15_000, 100_000), "PASS")
        val pause = toneIq(10 * PAIRS, 20.0, 1.0, 0)
        replay("pause", pause, "PASS")
        replay("resume", pause.copyOf(5 * BYTES) + toneIq(5 * PAIRS, 20.0, 1.0), "STOP")
        replay("pilot-only", pilotOnly(10 * PAIRS), "PASS")
        replay("flat", ByteArray(10 * BYTES), "UNAVAILABLE")
        replay("buried", toneIq(10 * PAIRS, 1.0, 20.0), "PASS")
        for (side in -1..1) {
            for (level in listOf(0, 6, 22)) {
                val label = when {
                    level == 0 -> "PASS"
                    side == 0 -> "UNKNOWN"
                    level == 6 -> "PASS"
                    else -> "STOP"
                }
                val id = "mix-$side-$level"
                val target = mixture(level, side, pairs = 10 * PAIRS)
                replay(id, target, label)
                for (method in Method.entries) {
                    val result = probe(target, method, 35) { mixture(level, side, tuned = it) } ?: continue
                    probes.appendLine("$id\t$method\t${result.left}\t${result.right}\t${result.returnMs}")
                }
            }
        }

        val archive = System.getenv("FM_SEARCH_ZIP") ?: return
        val manifest = StringBuilder()
        ZipFile(archive).use { zip ->
            val session = zip.getInputStream(zip.getEntry("session.json")).bufferedReader().use { JSONObject(it.readText()) }
            require(session.getString("receiver") == "SDR6 V4" && session.getString("gain") == "AUTO")
            require(session.getInt("sample_rate_pairs_per_second") == 240_000 && session.getString("iq_format") == "CU8")
            require(session.getString("direction") == "RX")
            val attempts = session.getJSONArray("attempts")
            for (n in 0 until attempts.length()) {
                val attempt = attempts.getJSONObject(n)
                val capture = attempt.optJSONObject("capture") ?: continue
                require(capture.getString("end_reason") == "Complete" && !capture.getBoolean("insufficient_duration"))
                val entry = zip.getEntry(capture.getString("file"))
                require(entry.size == attempt.getLong("duration_seconds") * 10 * BYTES && entry.size in 10L * BYTES..300L * BYTES)
                val iq = zip.getInputStream(entry).use { it.readBytes() }
                val hz = capture.getInt("confirmed_khz") * 1_000
                val rating = attempt.getJSONObject("rating")
                val reference = rating.getString("presence")
                val delay = capture.getJSONObject("first_block").getLong("elapsed_ms") - capture.getLong("tune_confirmed_elapsed_ms")
                val digest = sha256(iq)
                require(capture.getString("sha256") == digest && capture.getInt("bytes") == iq.size)
                manifest.appendLine("${n + 1} $hz $reference $digest")
                replay("hu-${n + 1}", iq, reference, hz, rating.getString("quality"), Math.toIntExact(delay))
            }
        }
        assertEquals("3b755d51f3c0e73bd5367c6a55fc86fabffd198b682c2e76b29a31f9d30c8048", sha256(manifest.toString().toByteArray()))
    }

    private fun sha256(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    @Test fun disputedChannelCanProbeBothNeighboursOnlyWithinOriginalDeadline() {
        val own = toneIq(3 * PAIRS, 20.0, 1.0)
        val disputed = mixture(22, 1, pairs = 3 * PAIRS)
        for (method in Method.entries) {
            assertEquals(null, probe(own, method, 35) { error("Clear channel") })
            assertEquals(null, probe(disputed, method, 158) { error("Too late to return") })
            val incomplete = disputed.copyOf(2 * BYTES)
            assertEquals(null, probe(incomplete + ByteArray(BYTES), method, 35) { error("Unavailable window") })
            val requested = mutableListOf<Int>()
            val probes = probe(disputed, method, 157) {
                requested.add(it)
                mixture(22, 1, tuned = it)
            }
            assertEquals(listOf(-1, 1), requested)
            assertEquals(1_000, probes?.returnMs)
        }
    }

    @Test fun strongerNeighbourCanLeaveEitherProgrammeDominantInTheActualPcm() {
        for (side in listOf(-1, 1)) {
            val own = mixture(22, side)
            val neighbour = mixture(6, side)
            assertTrue(toneFraction(own, 1_000) > 0.7)
            assertTrue(toneFraction(neighbour, 2_500) > 0.5)
            for (method in Method.entries) {
                // Both candidates miss this known target. Keep the counterexample reproducible.
                assertEquals(Observation.NOISY, observe(own, method))
                for (input in listOf(neighbour, mixture(0, side), mixture(0, 0))) {
                    assertTrue(decide(input, method).observation != Observation.STOP)
                }
            }
        }
    }

    @Test fun pauseMayEndBeforeDeadlineButGapsAndRetunesNeverJoinFragments() {
        val tone = toneIq(PAIRS, 50.0, 1.0)
        val pause = toneIq(PAIRS, 20.0, 2.0, 0)
        val half = tone.copyOf(tone.size / 2)
        val tail = tone.copyOfRange(half.size, tone.size)
        for (method in Method.entries) {
            assertEquals(Decision(Observation.STOP, 160), decide(tone, method))
            assertEquals(Decision(Observation.STOP, 260), decide(pause + tone, method))
            assertEquals(Decision(Observation.WAIT, 1_000), decide(pause, method))
            assertEquals(Decision(Observation.UNAVAILABLE, 1_000), decide(half, method))
            // End the capture at a gap. Restart the clock only on a fresh target.
            assertEquals(Decision(Observation.UNAVAILABLE, 1_000), decide(tail, method, 500))
            assertEquals(Decision(Observation.UNAVAILABLE, 1_000), decide(tail, method))
            assertEquals(Decision(Observation.STOP, 625), decide(tone, method, 500))
            assertEquals(Decision(Observation.STOP, 1_000), decide(tone, method, 875))
            assertEquals(Decision(Observation.UNAVAILABLE, 1_000), decide(tone, method, 876))
            assertEquals(Decision(Observation.WAIT, 1_000), decide(ByteArray(9 * pause.size) {
                pause[it % pause.size]
            } + tone, method))
        }
    }

    @Test fun detectOffsetOnBothSidesEvenWithClipping() {
        for (method in Method.entries) {
            assertEquals(Observation.STOP, observe(toneIq(PAIRS, 170.0, 2.0), method))
            for (sign in listOf(-1, 1)) {
                for (offset in listOf(30_000, 100_000)) {
                    val iq = toneIq(PAIRS, 170.0, 2.0, 15_000, sign * offset)
                    assertEquals("$method at ${sign * offset}", Observation.OFF_CENTER, observe(iq, method))
                }
            }
        }
    }

    @Test fun pilotAloneIsNotUsefulAudioAndMonoNeedsNoRds() {
        val pilot = pilotOnly(PAIRS)
        val mono = toneIq(PAIRS, 20.0, 1.0)
        assertEquals(6_750.0, advisory(pilot).pilotHz, 25.0)
        assertTrue(advisory(mono).pilotHz < 25.0)
        assertEquals(0, advisory(mono).groups)
        for (method in Method.entries) {
            assertEquals(Observation.WAIT, observe(pilot, method))
            assertEquals(Observation.STOP, observe(mono, method))
        }
    }

    @Test fun centerAloneDoesNotProveModulation() {
        val carrier = toneIq(PAIRS, 20.0, 2.0, 0, 5_000)
        val buried = toneIq(PAIRS, 1.0, 20.0)
        assertTrue(toneFraction(buried, 1_000) < 0.01)
        for (method in Method.entries) {
            assertEquals(true, evaluate(carrier, method).centered)
            assertEquals(Observation.WAIT, observe(carrier, method))
            assertEquals(Observation.NOISY, observe(buried, method))
        }
    }

    @Test fun weakMonoCanStopWithoutRdsButNoiseAndCarriersCannot() {
        for (method in Method.entries) {
            assertEquals(Observation.STOP, observe(toneIq(PAIRS, 4.0, 0.8), method))
            assertEquals(Observation.NOISY, observe(toneIq(PAIRS, 0.0, 20.0), method))
            assertEquals(Observation.WAIT, observe(toneIq(PAIRS, 20.0, 2.0, 0, 5_000), method))
            assertEquals(Observation.UNAVAILABLE, observe(ByteArray(PAIRS * 2), method))
        }
    }
}

private data class Advisory(val pilotHz: Double, val groups: Int)
// No look-ahead in decide(). These diagnostics describe a separate pass over at most 900 ms.
private fun advisory(iq: ByteArray): Advisory {
    val rds = RdsDecoder { 0L }
    val count = minOf(iq.size / 2, 9 * PAIRS)
    var c = 0.0
    var s = 0.0
    var previousI = 0.0
    var previousQ = 0.0
    for (n in 0 until count) {
        val i = (iq[2 * n].toInt() and 255) - 127.5
        val q = (iq[2 * n + 1].toInt() and 255) - 127.5
        val delta = if (n == 0) 0.0 else atan2(previousI * q - previousQ * i, previousI * i + previousQ * q)
        rds.sample(delta)
        val angle = n * 19_000.0 / HZ_PER_RADIAN
        c += delta * cos(angle)
        s += delta * sin(angle)
        previousI = i
        previousQ = q
    }
    rds.publishBlock()
    return Advisory(2 * hypot(c, s) * HZ_PER_RADIAN / count, rds.readout().accepted)
}

private fun pilotOnly(pairs: Int): ByteArray {
    var phase = 0.0
    return ByteArray(2 * pairs) { n ->
        if (n % 2 == 0) phase += 6_750 * sin(n / 2 * 19_000.0 / HZ_PER_RADIAN) / HZ_PER_RADIAN
        (127.5 + 50 * if (n % 2 == 0) cos(phase) else sin(phase)).roundToInt().toByte()
    }
}

private data class Probes(val left: Observation, val right: Observation, val returnMs: Int)
// Independent, optional experiment. A station at the next frequency cannot confirm the target.
private fun probe(iq: ByteArray, method: Method, delayMs: Int, retune: (Int) -> ByteArray): Probes? {
    require(iq.size >= 3 * BYTES && delayMs >= 0)
    val ready = delayMs + 300L + COMPUTE_MS
    val returnMs = ready + 2 * (66 + 35 + 100 + COMPUTE_MS) + 66
    if (returnMs > 1_000) return null
    for (n in 0 until 3) {
        val target = observe(iq.copyOfRange(n * BYTES, (n + 1) * BYTES), method)
        if (target != Observation.NOISY && target != Observation.OFF_CENTER) return null
    }
    return Probes(observe(retune(-1), method), observe(retune(1), method), returnMs.toInt())
}

private data class Decision(val observation: Observation, val atMs: Int)
// One contiguous capture only. A gap ends it. For a later fragment delayMs still starts at confirmation.
private fun decide(iq: ByteArray, method: Method, delayMs: Int = 35): Decision {
    require(delayMs >= 0 && iq.size % 2 == 0)
    var outcome = Observation.UNAVAILABLE
    for (n in 1..minOf(iq.size / BYTES, (1_000 - delayMs - COMPUTE_MS) / 100)) {
        val observation = observe(iq.copyOfRange((n - 1) * BYTES, n * BYTES), method)
        if (observation == Observation.STOP) return Decision(observation, delayMs + n * 100 + COMPUTE_MS)
        if (observation != Observation.UNAVAILABLE) outcome = observation
    }
    return Decision(outcome, 1_000)
}

private const val COMPUTE_MS = 25
private const val PAIRS = FmMonoDemodulator.IQ_RATE / 10
private const val BYTES = PAIRS * 2
private enum class Method { PHASE, SPECTRUM }
private enum class Observation { STOP, WAIT, OFF_CENTER, NOISY, UNAVAILABLE }

private const val BLOCK = 24
private const val HZ_PER_RADIAN = FmMonoDemodulator.IQ_RATE / (2 * PI)

private data class Window(val result: Observation, val centered: Boolean?)
private fun observe(iq: ByteArray, method: Method) = evaluate(iq, method).result

private fun evaluate(iq: ByteArray, method: Method): Window {
    require(iq.size == BYTES)
    fun sample(i: Int) = (iq[i].toInt() and 255) - 127.5

    var previousI = sample(0)
    var previousQ = sample(1)
    var cross = 0.0
    var dot = 0.0
    var mean = 0.0
    var power = 0.0
    var noise = 0.0
    for (start in 0 until PAIRS step BLOCK) {
        var low = 0.0
        var high = 0.0
        for (pair in start until start + BLOCK) {
            val i = sample(2 * pair)
            val q = sample(2 * pair + 1)
            val imaginary = previousI * q - previousQ * i
            val real = previousI * i + previousQ * q
            if (method == Method.PHASE && pair > 0) {
                cross += imaginary
                dot += real
            }
            val delta = atan2(imaginary, real)
            low += delta
            high += if (pair % 2 == 0) delta else -delta
            previousI = i
            previousQ = q
        }
        mean += low
        power += low * low
        noise += high * high
    }
    if (power == 0.0 && noise == 0.0) return Window(Observation.UNAVAILABLE, null)
    // Variance of the 24-pair sums excludes DC. Alternating signs measure the opposite band.
    val blocks = PAIRS / BLOCK
    val modulation = power - mean * mean / blocks
    val minimum = 1_000 * BLOCK / HZ_PER_RADIAN
    val centered = when (method) {
        Method.PHASE -> abs(atan2(cross, dot) * HZ_PER_RADIAN) <= 15_000
        Method.SPECTRUM -> spectralCenter(iq)
    }
    val result = when {
        modulation < blocks * minimum * minimum -> Observation.WAIT
        modulation < noise * 1.5 -> Observation.NOISY
        !centered -> Observation.OFF_CENTER
        else -> Observation.STOP
    }
    return Window(result, centered)
}

private val cosine = DoubleArray(BLOCK) { cos(2 * PI * it / BLOCK) }
private val sine = DoubleArray(BLOCK) { sin(2 * PI * it / BLOCK) }

// 10 kHz bins. Compare the central band with both visible sides before testing its centroid.
private fun spectralCenter(iq: ByteArray): Boolean {
    var center = 0.0
    var weighted = 0.0
    var left = 0.0
    var right = 0.0
    for (bin in -11..11) {
        if (abs(bin) in 5..7) continue
        var energy = 0.0
        for (start in 0 until PAIRS step BLOCK) {
            var real = 0.0
            var imaginary = 0.0
            for (n in 0 until BLOCK) {
                val index = n * (bin + BLOCK) % BLOCK
                val i = (iq[(start + n) * 2].toInt() and 255) - 127.5
                val q = (iq[(start + n) * 2 + 1].toInt() and 255) - 127.5
                real += i * cosine[index] + q * sine[index]
                imaginary += q * cosine[index] - i * sine[index]
            }
            energy += real * real + imaginary * imaginary
        }
        when {
            bin <= -8 -> left += energy
            bin >= 8 -> right += energy
            else -> {
                center += energy
                weighted += bin * energy
            }
        }
    }
    return center / 9 > maxOf(left, right) / 4 && abs(weighted * 10_000 / center) <= 15_000
}

// Positions in 100 kHz steps. side == 0 supplies both neighbours.
private fun mixture(amplitude: Int, side: Int, tuned: Int = 0, pairs: Int = PAIRS): ByteArray {
    val result = ByteArray(2 * pairs)
    val random = Random(159L + tuned)
    val phase = DoubleArray(3)
    fun cu8(x: Double) = (127.5 + x + random.nextGaussian()).roundToInt().coerceIn(0, 255).toByte()
    for (n in 0 until pairs) {
        var i = 0.0
        var q = 0.0
        for (channel in -1..1) {
            if ((channel != 0 && side != 0 && channel != side) || abs(channel - tuned) > 1) continue
            val level = if (channel == 0) amplitude else 24
            val tone = when {
                channel == 0 -> 1_000
                side == 0 && channel == 1 -> 3_500
                else -> 2_500
            }
            val offset = (channel - tuned) * 100_000
            phase[channel + 1] += (offset + 15_000 * sin(n * tone / HZ_PER_RADIAN)) / HZ_PER_RADIAN
            i += level * cos(phase[channel + 1])
            q += level * sin(phase[channel + 1])
        }
        result[2 * n] = cu8(i)
        result[2 * n + 1] = cu8(q)
    }
    return result
}

private fun toneFraction(iq: ByteArray, hz: Int): Double {
    val pcm = ShortArray(iq.size / 10)
    FmMonoDemodulator().process(iq, iq.size, pcm)
    // Skip the first 20 ms and project the AC power onto the known source tone.
    val skip = 960
    var sum = 0.0
    var energy = 0.0
    var c = 0.0
    var s = 0.0
    for (n in skip until pcm.size) {
        val x = pcm[n].toDouble()
        val angle = 2 * PI * hz * n / 48_000
        sum += x
        energy += x * x
        c += x * cos(angle)
        s += x * sin(angle)
    }
    val ac = energy * (pcm.size - skip) - sum * sum
    return if (ac > 0) 2 * (c * c + s * s) / ac else 0.0
}
