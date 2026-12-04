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
        val input = object : FmIqInput {
            var reader: Thread? = null
            override fun startIq(sampleRate: Int, samples: (ByteArray, Int) -> Unit, failed: () -> Unit) {
                check(sampleRate == 240_000 && reader == null)
                val block = ByteArray(4800) // 10 ms, 1 kHz tone with a 30 kHz peak deviation.
                var phase = 0.0
                for (n in 0 until block.size / 2) {
                    phase += 2 * PI * 30_000 / sampleRate * sin(2 * PI * 1000 * n / sampleRate)
                    block[2 * n] = (127.5 + 100 * cos(phase)).roundToInt().toByte()
                    block[2 * n + 1] = (127.5 + 100 * sin(phase)).roundToInt().toByte()
                }
                reader = Thread({
                    try {
                        while (!Thread.currentThread().isInterrupted) {
                            samples(block, block.size)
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
        val playback = AudioPlayback({ true }, FmPcmSource(input), AudioTrackSink(), null, log,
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
                instrumentation.sendStatus(0, Bundle().apply {
                    putString("stream", "FM_MONO input=240000 output=48000 channels=1 bytes=${playback.snapshot.bytes}\n")
                })
            } finally { assertTrue(playback.stop()) }
            assertNull(input.reader)
            assertEquals(AudioState.Stopped, playback.snapshot.state)
        }
    }
}
