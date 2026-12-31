package fm.heterodyne.app.quality

import fm.heterodyne.app.audio.FmMonoDemodulator
import fm.heterodyne.app.rds.RdsDecoder
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class FmQualityReplayTest {
    @Test fun measuringLeavesTheRealDemodulatorPcmBitIdentical() {
        val iq = toneIq(RATE, amplitude = 20.0, noiseSigma = 14.1421356237)
        val withMeter = decode(iq, FmQualityMeter().also { it.tune(90_300_000, 0) })
        assertEquals(PCM_RATE, withMeter.size)
        assertArrayEquals(decode(iq), withMeter)
    }

    @Test fun clippedCenteredAndAdjacentFmHaveDifferentFrequencyEvidenceWithoutSnr() {
        val window = FmQualityMeter.WINDOW
        val centered = toneIq(window, amplitude = 170.0, noiseSigma = 2.0)
        val adjacent = toneIq(window, amplitude = 170.0, noiseSigma = 2.0, deviationHz = 15_000, offsetHz = 100_000)
        val meter = FmQualityMeter()
        meter.tune(90_300_000, 0)
        listOf(centered, adjacent).forEachIndexed { index, iq ->
            meter.accept(iq, iq.size, index.toLong() * window)
            assertEquals(QualityStatus.RAIL_HIT, meter.latest?.status)
            assertNull(meter.latest?.snrDb)
        }

        val centeredEvidence = checkNotNull(frequencyEvidence(centered, 0, window))
        val adjacentEvidence = checkNotNull(frequencyEvidence(adjacent, 0, window))
        assertTrue("Centered FM must rank above adjacent FM", centeredEvidence > adjacentEvidence)
        assertNull(frequencyEvidence(ByteArray(window * 2) { 128.toByte() }, 0, window))
    }

    @Test fun offlineReport() {
        val outputPath = System.getenv("FM_QUALITY_OUTPUT")
        assumeTrue("Set FM_QUALITY_OUTPUT to run the offline experiment", outputPath != null)
        val output = File(checkNotNull(outputPath))
        require(output.isAbsolute && output.mkdir()) { "FM_QUALITY_OUTPUT must be a new absolute directory" }

        val cases = listOf(
            Synthetic("clean", SearchReference.STATION, 50.0, 1.0),
            Synthetic("weak", SearchReference.STATION, 4.0, 0.8),
            Synthetic("same-snr-higher-level", SearchReference.STATION, 40.0, 8.0),
            Synthetic("equal-power", SearchReference.STATION, 20.0, 14.1421356237),
            Synthetic("noise-only", SearchReference.NO_STATION, 0.0, 20.0),
            Synthetic("single-interferer", SearchReference.NO_STATION, 20.0, 2.0, deviationHz = 0, offsetHz = 5_000),
            Synthetic("adjacent-fm", SearchReference.NO_STATION, 50.0, 1.0, deviationHz = 15_000, offsetHz = 100_000),
            Synthetic("clipped", SearchReference.STATION, 170.0, 2.0),
            Synthetic("clipped-adjacent", SearchReference.NO_STATION, 170.0, 2.0, deviationHz = 15_000, offsetHz = 100_000),
        )
        var capture: ByteArray? = null
        var captureHz: Int? = null
        val path = System.getenv("FM_QUALITY_IQ")
        val frequency = System.getenv("FM_QUALITY_HZ")
        val reference = System.getenv("FM_QUALITY_REFERENCE")
        require(reference == null || path != null) { "FM_QUALITY_REFERENCE requires an IQ capture" }
        val captureReference = reference?.let(SearchReference::valueOf) ?: SearchReference.UNKNOWN
        require((path == null) == (frequency == null)) { "Set both FM_QUALITY_IQ and FM_QUALITY_HZ" }
        if (path != null) {
            val input = File(path)
            require(input.isAbsolute && input.isFile && input.length() in 2L * FmQualityMeter.WINDOW..120L * RATE) {
                "Replay requires an absolute path to a regular CU8 file of 0.5 to 60 seconds"
            }
            capture = input.readBytes()
            require(capture.size % 2 == 0) { "CU8 input ends in a partial I,Q pair" }
            captureHz = checkNotNull(frequency).toInt().also { require(it > 0) }
        }

        val thresholds = listOf(0, 6, 12, 18, 24, 30)
        val thresholdRows = mutableListOf(
            "input\tfrequency_hz\treference\tthreshold_db\tstop_windows\tbelow_windows\tunavailable_windows\tfalse_stop_windows\tmiss_windows",
        )
        output.resolve("quality.tsv").bufferedWriter().use { quality ->
            output.resolve("audio.tsv").bufferedWriter().use { audio ->
                quality.appendLine("input\tfrequency_hz\tstart_pair\tend_pair_exclusive\tstart_s\tend_s\tstatus\tsnr_db\tpower_dbfs\trail_pairs\tknown_iq_snr_db\tlag_one_iq_correlation")
                audio.appendLine("input\tiq_sha256\tiq_bytes\tpcm_frames\tref_1khz_to_residual_db\tidentical_pcm")
                fun replay(
                    name: String,
                    iq: ByteArray,
                    hz: Int,
                    expectedSnr: Double?,
                    reference: SearchReference,
                    synthetic: Boolean = true,
                ) {
                    val windows = mutableListOf<Double?>()
                    val meter = FmQualityMeter { reading ->
                        windows.add(reading.snrDb)
                        quality.appendLine(listOf(
                            name, reading.frequencyHz, reading.startPair, reading.endPair,
                            reading.startPair.toDouble() / RATE, reading.endPair.toDouble() / RATE,
                            reading.status, reading.snrDb, reading.powerDbfs, reading.railPairs, expectedSnr,
                            frequencyEvidence(iq, reading.startPair.toInt(), reading.endPair.toInt()),
                        ).joinToString("\t") { it?.toString().orEmpty() })
                    }
                    meter.tune(hz, 0)
                    val baseline = decode(iq)
                    val measured = decode(iq, meter)
                    meter.stop()
                    assertArrayEquals(baseline, measured)
                    assertEquals(iq.size / 10, measured.size)
                    writeWav(output.resolve("$name.wav"), measured)
                    val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(iq))
                    val toneDb = if (synthetic) toneToResidualDb(measured) else ""
                    audio.appendLine("$name\t$sha\t${iq.size}\t${measured.size}\t$toneDb\ttrue")
                    for (threshold in thresholds) {
                        val counts = assessSearchThreshold(windows, threshold.toDouble(), reference)
                        thresholdRows.add(listOf(
                            name, hz, reference, threshold, counts.stops, counts.below,
                            counts.unavailable, counts.falseStops, counts.misses,
                        ).joinToString("\t") { it?.toString().orEmpty() })
                    }
                }

                for (test in cases) {
                    val iq = toneIq(4 * RATE, test.amplitude, test.noiseSigma, test.deviationHz, test.offsetHz)
                    // IQ SNR ground truth describes only the desired FM signal before quantization.
                    val expectedSnr = if (test.reference == SearchReference.STATION) {
                        10 * log10(test.amplitude * test.amplitude / (2 * test.noiseSigma * test.noiseSigma))
                    } else null
                    replay(test.name, iq, 90_300_000, expectedSnr, test.reference)
                }
                if (capture != null) {
                    replay("capture", capture, checkNotNull(captureHz), null, captureReference, synthetic = false)
                }
            }
        }
        output.resolve("search-thresholds.tsv").writeText(thresholdRows.joinToString("\n", postfix = "\n"))
        benchmark(output, capture ?: toneIq(8 * RATE, 20.0, 14.1421356237), captureHz ?: 90_300_000)
    }

    private data class Synthetic(
        val name: String,
        val reference: SearchReference,
        val amplitude: Double,
        val noiseSigma: Double,
        val deviationHz: Int = 30_000,
        val offsetHz: Int = 0,
    )
}

private const val RATE = FmMonoDemodulator.IQ_RATE
private const val PCM_RATE = RATE / 5
private const val BLOCK_BYTES = 16_384

private fun decode(iq: ByteArray, meter: FmQualityMeter? = null, chunkTimes: LongArray? = null): ShortArray {
    val block = ByteArray(BLOCK_BYTES)
    val frames = ShortArray(BLOCK_BYTES / 10 + 1)
    val allPcm = ShortArray(iq.size / 10)
    var pairOffset = 0L
    val demodulator = FmMonoDemodulator(RdsDecoder { pairOffset * 1000 / RATE })
    var written = 0
    for ((blockNumber, start) in iq.indices.step(BLOCK_BYTES).withIndex()) {
        val end = minOf(iq.size, start + BLOCK_BYTES)
        iq.copyInto(block, 0, start, end)
        val length = end - start
        pairOffset = end.toLong() / 2
        val begin = System.nanoTime()
        meter?.accept(block, length, start.toLong() / 2)
        val count = demodulator.process(block, length, frames)
        if (chunkTimes != null) chunkTimes[blockNumber] = System.nanoTime() - begin
        frames.copyInto(allPcm, written, 0, count)
        written += count
    }
    check(written == allPcm.size)
    return allPcm
}

private fun writeWav(file: File, pcm: ShortArray) {
    val size = pcm.size * 2
    val wav = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
    wav.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
    wav.putInt(16).putShort(1).putShort(1).putInt(PCM_RATE).putInt(2 * PCM_RATE).putShort(2).putShort(16)
    wav.put("data".toByteArray()).putInt(size)
    pcm.forEach { wav.putShort(it) }
    file.writeBytes(wav.array())
}

/** Independent PCM projection. Drop the startup transient and exclude DC from the residual. */
private fun toneToResidualDb(pcm: ShortArray): Double {
    var dc = 0.0
    var power = 0.0
    var cosSum = 0.0
    var sinSum = 0.0
    val start = PCM_RATE / 2
    for (frame in start until pcm.size) {
        val sample = pcm[frame].toDouble()
        val phase = 2 * PI * 1000 * frame / PCM_RATE
        dc += sample
        power += sample * sample
        cosSum += sample * cos(phase)
        sinSum += sample * sin(phase)
    }
    val count = pcm.size - start
    val tone = 2 * (cosSum * cosSum + sinSum * sinSum) / count
    return 10 * log10(tone / (power - dc * dc / count - tone))
}

private fun benchmark(output: File, iq: ByteArray, frequencyHz: Int) {
    val thread = ManagementFactory.getThreadMXBean()
    check(thread.isCurrentThreadCpuTimeSupported)
    if (!thread.isThreadCpuTimeEnabled) thread.isThreadCpuTimeEnabled = true
    fun meter() = FmQualityMeter().apply { tune(frequencyHz, 0) }

    // Warm both paths before measuring. Alternate order to limit order bias.
    assertArrayEquals(decode(iq), decode(iq, meter()))
    output.resolve("benchmark.tsv").bufferedWriter().use { out ->
        out.appendLine("pair\tmode\tiq_seconds\tthread_cpu_ms\tchunk_p95_ms\tchunk_max_ms")
        repeat(5) { pair ->
            val modes = if (pair % 2 == 0) listOf(false, true) else listOf(true, false)
            var firstPcm: ShortArray? = null
            for (enabled in modes) {
                val active = if (enabled) meter() else null
                val chunkTimes = LongArray((iq.size + BLOCK_BYTES - 1) / BLOCK_BYTES)
                val start = thread.currentThreadCpuTime
                val pcm = decode(iq, active, chunkTimes)
                val cpu = thread.currentThreadCpuTime - start
                if (firstPcm == null) firstPcm = pcm else assertArrayEquals(firstPcm, pcm)
                chunkTimes.sort()
                val p95 = chunkTimes[(95 * chunkTimes.size + 99) / 100 - 1] / 1e6
                out.appendLine("${pair + 1}\t$enabled\t${iq.size / (2.0 * RATE)}\t${cpu / 1e6}\t$p95\t${chunkTimes.last() / 1e6}")
            }
        }
    }
}

/** Normalized real lag-one correlation after removing the window's mean I and Q. */
private fun frequencyEvidence(iq: ByteArray, startPair: Int, endPair: Int): Double? {
    fun component(index: Int) = iq[index].toInt() and 255

    var sumI = 0L
    var sumQ = 0L
    for (pair in startPair until endPair) {
        sumI += component(2 * pair)
        sumQ += component(2 * pair + 1)
    }
    val count = (endPair - startPair).toDouble()
    val meanI = sumI / count
    val meanQ = sumQ / count

    var previousI = component(2 * startPair) - meanI
    var previousQ = component(2 * startPair + 1) - meanQ
    var previousPower = 0.0
    var currentPower = 0.0
    var correlation = 0.0
    for (pair in startPair + 1 until endPair) {
        val i = component(2 * pair) - meanI
        val q = component(2 * pair + 1) - meanQ
        correlation += previousI * i + previousQ * q
        previousPower += previousI * previousI + previousQ * previousQ
        currentPower += i * i + q * q
        previousI = i
        previousQ = q
    }
    val normalization = sqrt(previousPower * currentPower)
    return if (normalization == 0.0) null else correlation / normalization
}
