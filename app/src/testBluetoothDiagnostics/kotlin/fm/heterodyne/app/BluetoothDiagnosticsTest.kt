package fm.heterodyne.app

import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import fm.heterodyne.app.audio.AudioState
import fm.heterodyne.app.audio.PlaybackService
import fm.heterodyne.app.module.DeviceProfile
import fm.heterodyne.app.preflight.FakeModuleTransport
import fm.heterodyne.app.preflight.SyntheticPcmSource
import fm.heterodyne.app.receiver.ReceiverFixture
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowAudioManager
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class BluetoothDiagnosticsTest {
    private val app = RuntimeEnvironment.getApplication() as StationsApplication
    private val audio = shadowOf(app.getSystemService(AudioManager::class.java))

    @After fun close() = app.module.usb.close()

    private fun journal(): String {
        val result = CompletableFuture<String>()
        app.module.usb.readJournal { result.complete(it) }
        return result.get(5, TimeUnit.SECONDS)
    }

    private fun await(ready: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        do {
            shadowOf(app.mainLooper).idle()
            if (ready()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        fail(journal())
    }

    @Config(application = SimulatedRadio::class)
    @Test fun launchReadsBeforeAutostartAndBackgroundObservationSurvivesStreamAndServiceStop() {
        val launch = Intent(Intent.ACTION_MAIN)
        Robolectric.buildActivity(MainActivity::class.java, launch).use { activity ->
            activity.setup()
            await { "autostart reason=application-open result=skipped" in journal() }
            val first = journal().substringBefore("autostart reason=application-open")
            assertTrue(first, "playback=before-open" in first && "devices=before-open" in first)
            assertNull(audio.lastAudioFocusRequest)
            val service = Robolectric.buildService(PlaybackService::class.java).create()
            try {
                service.startCommand(0, 1)
                await { app.module.audioState == AudioState.Playing }
                activity.pause().stop()
                audio.setActivePlaybackConfigurationsFor(listOf(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build(),
                ), true)
                assertEquals(AudioState.Playing, app.module.audioState)
                app.module.userStop()
                await { app.module.audioState == AudioState.Stopped }
            } finally {
                service.destroy()
            }
            audio.setActivePlaybackConfigurationsFor(emptyList(), true)
            activity.restart().start().newIntent(launch).resume()
            val records = journal()
            assertTrue(records, records.lines().any { "playback=change count=1" in it &&
                "visible=false service=true stream=Playing" in it })
            assertTrue(records, records.lines().any { "playback=change count=0" in it &&
                "visible=false service=false stream=Stopped" in it })
            assertTrue("activity=background gap=unknown" in records)
            assertTrue("playback=return count=0" in records)
            assertEquals(2, records.lines().count { "playback=before-open" in it })
            assertTrue("focus abandon observedAtMs=" in records)
            assertTrue("Audio stop observedAtMs=" in records)
            assertTrue("autostart reason=application-open result=skipped observedAtMs=" in records)
            assertEquals(1, records.lines().count { "Audio start" in it })
        }
    }

    @Config(shadows = [ChangingPlayback::class])
    @Test fun changeDuringFirstSnapshotIsRecordedWithoutInferringOrderOrRequestingFocus() {
        val entries = journal().lines().filter { "bt420 " in it }
        assertTrue(entries.toString(), entries.any { "process=start" in it && "unixMs=" in it })
        assertTrue(entries.toString(), entries.any { "playback=change count=1 categories=[1/0]" in it })
        assertTrue(entries.toString(), entries.any { "playback=initial" in it && "count=0" in it })
        val begin = entries.indexOfFirst { "snapshot=initial begin order=unknown" in it }
        val end = entries.indexOfFirst { "snapshot=initial end" in it }
        assertTrue(entries.toString(), begin >= 0 && entries.indexOfFirst { "playback=change" in it } in (begin + 1) until end)
        assertTrue(entries.all { "observedAtMs=" in it })
        assertNull(audio.lastAudioFocusRequest)
    }

    @Config(shadows = [TrackingCallbacks::class])
    @Test fun deviceDeltasAreSeparateFromPlaybackAndBothRegistrationsEndTogether() {
        val speaker = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).build()
        audio.addOutputDevice(speaker, true)
        audio.removeOutputDevice(speaker, true)
        val records = journal()
        assertTrue(records, "devices=initial count=0" in records)
        assertTrue(records, "devices=added count=1 types=[2/" in records)
        assertTrue(records, "devices=removed count=1 types=[2/" in records)
        assertFalse("playback=change" in records)
        app.onTerminate()
        assertEquals(2, (audio as TrackingCallbacks).removals)
        audio.addOutputDevice(speaker, true)
        audio.setActivePlaybackConfigurationsFor(emptyList(), true)
        val stopped = journal()
        assertTrue("playback=unregistered" in stopped && "devices=unregistered" in stopped)
        val after = stopped.substringAfter("process=stop gap=unknown")
        assertFalse("bt420 " in after)
    }

    @Config(shadows = [DeniedPlayback::class])
    @Test fun oneUnavailableSourceDoesNotMaskOtherSignalsOrLeakAnException() {
        val records = journal()
        assertTrue(records, "playback=register error=denied gap=unknown" in records)
        assertTrue(records, "playback=initial error=unavailable gap=unknown" in records)
        assertFalse("playback=initial count=0" in records)
        assertFalse("private" in records)
        assertTrue("devices=initial count=0" in records)
        assertNull(audio.lastAudioFocusRequest)
    }
}

@Implements(AudioManager::class)
class TrackingCallbacks : ShadowAudioManager() {
    var removals = 0

    @Implementation
    override fun unregisterAudioPlaybackCallback(callback: AudioManager.AudioPlaybackCallback) {
        super.unregisterAudioPlaybackCallback(callback)
        removals++
    }

    @Implementation
    override fun unregisterAudioDeviceCallback(callback: AudioDeviceCallback) {
        super.unregisterAudioDeviceCallback(callback)
        removals++
    }
}

class SimulatedRadio : BluetoothDiagnosticsApplication() {
    override fun receiverFixture(): ReceiverFixture {
        val fake = FakeModuleTransport()
        return ReceiverFixture(DeviceProfile("synthetic"), fake, SyntheticPcmSource(), fake)
    }
}

@Implements(AudioManager::class)
class DeniedPlayback : ShadowAudioManager() {
    @Implementation
    override fun registerAudioPlaybackCallback(callback: AudioManager.AudioPlaybackCallback, handler: Handler?) {
        throw SecurityException("private address")
    }

    @Implementation
    override fun getActivePlaybackConfigurations(): List<AudioPlaybackConfiguration> =
        throw IllegalStateException("private package")
}

@Implements(AudioManager::class)
class ChangingPlayback : ShadowAudioManager() {
    @Implementation
    override fun getActivePlaybackConfigurations(): List<AudioPlaybackConfiguration> {
        val initial = super.getActivePlaybackConfigurations().toList()
        setActivePlaybackConfigurationsFor(listOf(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build(),
        ), true)
        return initial
    }
}
