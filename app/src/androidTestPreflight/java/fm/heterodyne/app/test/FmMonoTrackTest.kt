package fm.heterodyne.app.test

import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fm.heterodyne.app.DiagnosticLog
import fm.heterodyne.app.audio.*
import java.io.File
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FmMonoTrackTest {
    @Test fun receiverThreadFeedsRealMonoAudioTrackAndReleasesItOnBothStops() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Android's asset merger expands .gz files and removes the suffix.
        val subcarrier = instrumentation.context.assets.open("yksi-rds-s8").use { it.readBytes() }
        val input = object : TunedFmIqInput {
            override val tuningEpoch = 1L
            var reader: Thread? = null
            override fun startTunedIq(sampleRate: Int, samples: (Long, ByteArray, Int) -> Unit, failed: () -> Unit) {
                check(sampleRate == 240_000 && reader == null)
                val blocks = Array(subcarrier.size / 2400) { ByteArray(4800) }
                var phase = 0.0
                for (n in subcarrier.indices) {
                    val audio = 30_000 * sin(2 * PI * 1000 * n / sampleRate)
                    phase += 2 * PI / sampleRate * (audio + 4000 * subcarrier[n] / 120.0)
                    val block = blocks[n / 2400]
                    val offset = 2 * (n % 2400)
                    block[offset] = (127.5 + 100 * cos(phase)).roundToInt().toByte()
                    block[offset + 1] = (127.5 + 100 * sin(phase)).roundToInt().toByte()
                }
                reader = Thread({
                    var index = 0
                    try {
                        while (!Thread.currentThread().isInterrupted) {
                            val block = blocks[index]
                            samples(tuningEpoch, block, block.size)
                            index = (index + 1) % blocks.size
                            Thread.sleep(10)
                        }
                    } catch (_: InterruptedException) { /* requested stop */ }
                }, "Fixture IQ").also { it.start() }
            }
            override fun stopIq() {
                reader?.interrupt()
                reader?.join(1000)
                check(reader?.isAlive != true)
                reader = null
            }
        }
        val log = DiagnosticLog(File(instrumentation.targetContext.cacheDir, "mono-track-smoke"))
        val source = FmPcmSource(input)
        val playback = AudioPlayback({ true }, source, AudioTrackSink(), null, log,
            threadFactory = { Thread(it, "Fixture audio") })
        repeat(2) {
            assertTrue(playback.play())
            try {
                val until = SystemClock.elapsedRealtime() + 10_000
                while (playback.snapshot.bytes < 96_000 && SystemClock.elapsedRealtime() < until) {
                    playback.receive()
                    if (playback.snapshot.state == AudioState.Failed) break
                    SystemClock.sleep(10)
                }
                assertEquals(AudioState.Playing, playback.snapshot.state)
                assertTrue(playback.snapshot.bytes >= 96_000)
                val rds = requireNotNull(source.rds)
                assertEquals(0x6201, rds.pi)
                assertEquals("YLE YKSI", rds.ps)
                assertTrue(rds.accepted >= 7)
                instrumentation.sendStatus(0, Bundle().apply {
                    putString("stream", "FM_MONO input=240000 output=48000 channels=1 bytes=${playback.snapshot.bytes} RDS=${rds.accepted}/${rds.possible} PI=6201 PS=${rds.ps}\n")
                })
            } finally { assertTrue(playback.stop()) }
            assertNull(input.reader)
            assertEquals(AudioState.Stopped, playback.snapshot.state)
        }
    }
}
