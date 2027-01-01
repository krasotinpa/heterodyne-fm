package fm.heterodyne.app.quality

import fm.heterodyne.app.audio.FmMonoDemodulator
import fm.heterodyne.app.quality.FmReceptionQuality.Companion.WINDOW_BYTES
import fm.heterodyne.app.quality.FmReceptionQualityTest.Companion.signal
import java.io.File
import java.lang.management.ManagementFactory
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class FmReceptionReplayTest {
    @Test fun measurementDoesNotChangePcm() {
        val raw = signal(multiplex = true, noise = 8.0)
        assertArrayEquals(decode(raw, null), decode(raw, monitor()))
    }

    /** JVM CPU includes the worker inline for reproducible paired comparisons. No Android scheduling. */
    @Test fun compareArchive() {
        val root = System.getenv("FM_RECEPTION_IQ")
        assumeTrue("Set FM_RECEPTION_IQ for the local comparison", root != null)
        val input = File(checkNotNull(root))
        val out = File(checkNotNull(System.getenv("FM_RECEPTION_OUTPUT")))
        require(input.isAbsolute && out.isAbsolute && out.mkdir())
        val cpu = ManagementFactory.getThreadMXBean()
        require(cpu.isCurrentThreadCpuTimeSupported && cpu.isThreadCpuTimeEnabled)
        val estimator = FmReceptionQuality()
        val rows = mutableListOf("step\twindow\tpower_dbfs\tnoise_db\trail_fraction\tm2m4_db\tlevel\tsnr_db")
        val times = mutableListOf("step\tpair\toff_ns\ton_ns")
        fun compare(step: String, hz: Int, raw: ByteArray) {
            require(raw.isNotEmpty() && raw.size % WINDOW_BYTES == 0)
            val old = FmQualityMeter().also { it.tune(hz, 0) }
            for (p in raw.indices step WINDOW_BYTES) {
                val window = raw.copyOfRange(p, p + WINDOW_BYTES)
                old.accept(window, window.size, p / 2L)
                val result = estimator.estimate(window)
                rows.add(listOf(step, p / WINDOW_BYTES, result.channelPowerDbfs, result.discriminatorNoiseDb,
                    result.railFraction, old.latest?.snrDb, result.level, result.snrDb).joinToString("\t") { it?.toString().orEmpty() })
            }
            val baseline = decode(raw, null)
            assertArrayEquals(baseline, decode(raw, monitor()))
            fun time(enabled: Boolean): Long {
                val monitor = if (enabled) monitor() else null
                val start = cpu.currentThreadCpuTime
                val pcm = decode(raw, monitor)
                val elapsed = cpu.currentThreadCpuTime - start
                assertArrayEquals(baseline, pcm)
                return elapsed
            }
            repeat(3) { pair ->
                val first = time(pair % 2 == 0)
                val second = time(pair % 2 != 0)
                times.add("$step\t$pair\t" + if (pair % 2 == 0) "$second\t$first" else "$first\t$second")
            }
        }
        for ((name, raw) in mapOf(
            "clean" to signal(), "noisy" to signal(noise = 8.0), "weak" to signal(noise = 16.0),
            "noise" to signal(amplitude = 0.0, noise = 24.0), "strong-noise" to signal(amplitude = 0.0, noise = 110.0),
            "carrier" to signal(modulation = false, noise = 1.0), "adjacent" to signal(offset = 100_000.0),
            "offset-carrier" to toneIq(FmQualityMeter.WINDOW, 20.0, 2.0, deviationHz = 0, offsetHz = 5_000),
            "clipped" to signal(amplitude = 500.0), "internal" to signal(amplitude = 500.0, low = 48, high = 207),
            "multiplex" to signal(multiplex = true), "pilot-only" to signal(modulation = false, multiplex = true),
        )) compare(name, 90_300_000, raw)
        for (line in input.resolve("inputs.txt").readLines()) {
            val (step, hz, _, digest) = line.split(' ')
            val file = input.resolve("${step.toInt()}.cu8")
            require(file.length() in WINDOW_BYTES..120L * WINDOW_BYTES)
            val raw = file.readBytes()
            assertEquals(digest, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw)))
            compare(step, hz.toInt(), raw)
        }
        out.resolve("windows.tsv").writeText(rows.joinToString("\n"))
        out.resolve("cpu.tsv").writeText(times.joinToString("\n"))
    }

    private fun monitor() = SdrReceptionQuality({ 0L }, Executor { it.run() })

    private fun decode(raw: ByteArray, monitor: SdrReceptionQuality?): ShortArray {
        val demodulator = FmMonoDemodulator()
        val block = ByteArray(16_384)
        val frames = ShortArray(block.size / 10 + 1)
        val pcm = ShortArray(raw.size / 10)
        var written = 0
        for (start in raw.indices step block.size) {
            val count = minOf(raw.size - start, block.size)
            raw.copyInto(block, 0, start, start + count)
            val size = demodulator.process(block, count, frames)
            monitor?.accept(1, block, count)
            frames.copyInto(pcm, written, 0, size)
            written += size
        }
        assertEquals(pcm.size, written)
        return pcm
    }
}
