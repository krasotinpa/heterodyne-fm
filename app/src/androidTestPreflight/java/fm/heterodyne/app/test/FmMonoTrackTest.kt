package fm.heterodyne.app.test

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fm.heterodyne.app.DiagnosticLog
import fm.heterodyne.app.audio.*
import fm.heterodyne.ui.contract.FocusEffect
import java.io.File
import java.util.concurrent.atomic.AtomicReference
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
        val sink = AudioTrackSink()
        val manager = instrumentation.targetContext.getSystemService(AudioManager::class.java)
        val effect = AtomicReference(FocusEffect.None)
        val focus = AudioFocusController(AndroidAudioFocusManager(manager), sink, log, effectChanged = effect::set)
        val playback = AudioPlayback({ true }, source, sink, null, log, focus,
            threadFactory = { Thread(it, "Fixture audio") },
            onMain = { action -> instrumentation.runOnMainSync { action() } })
        repeat(2) { cycle ->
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
                if (cycle == 0) {
                    assertTrue("Radio audio focus was not granted", "фокус=granted" in focus.status)
                    val navigation = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                        .setAudioAttributes(AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).build())
                        .setOnAudioFocusChangeListener({}, Handler(Looper.getMainLooper())).build()
                    try {
                        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, manager.requestAudioFocus(navigation))
                        await("Mono playback did not mute on transient loss") { effect.get() == FocusEffect.Muted }
                        val mutedBytes = playback.snapshot.bytes
                        await("Mono PCM did not advance while muted") { playback.snapshot.bytes > mutedBytes }
                        assertEquals(AudioState.Playing, playback.snapshot.state)
                    } finally { manager.abandonAudioFocusRequest(navigation) }
                    await("Mono playback did not regain audio focus") { effect.get() == FocusEffect.Normal }
                    assertEquals(AudioState.Playing, playback.snapshot.state)
                    instrumentation.sendStatus(0, Bundle().apply {
                        putString("stream", "FM_MONO_FOCUS TRANSIENT mute, PCM advanced, GAIN restored without restart\n")
                    })
                }
            } finally { assertTrue(playback.stop()) }
            assertNull(input.reader)
            assertEquals(AudioState.Stopped, playback.snapshot.state)
            assertEquals(FocusEffect.None, effect.get())
        }
    }

    private fun await(message: String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (!ready() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(10)
        assertTrue(message, ready())
    }
}
