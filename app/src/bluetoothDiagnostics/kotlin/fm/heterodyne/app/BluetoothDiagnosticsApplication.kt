package fm.heterodyne.app

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.SystemClock

/** Main looper only. No callback controls playback or identifies the source. */
open class BluetoothDiagnosticsApplication : StationsApplication() {
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private var closed = false
    private var visible = false
    private var returning = false
    private var service = false
    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            if (!closed) observe("playback=change") { recordPlayback("change", configs) }
        }
    }
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) {
            if (!closed) observe("devices=added") { recordDevices("added", added) }
        }
        override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) {
            if (!closed) observe("devices=removed") { recordDevices("removed", removed) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        event("process=start gap=unknown unixMs=${System.currentTimeMillis()}")
        val main = Handler(mainLooper)
        observe("playback=register") {
            audio.registerAudioPlaybackCallback(playback, main)
            event("playback=registered")
        }
        observe("devices=register") {
            audio.registerAudioDeviceCallback(devices, main)
            event("devices=registered")
        }
        snapshot("initial")
    }

    override fun beforeRadioOpen(reused: Boolean) {
        event("activity=open reused=$reused unixMs=${System.currentTimeMillis()}")
        snapshot("before-open")
    }

    override fun radioScreenStarted() {
        visible = true
        event("activity=foreground unixMs=${System.currentTimeMillis()}")
        if (returning) snapshot("return")
    }

    override fun radioScreenStopped() {
        visible = false
        returning = true
        event("activity=background gap=unknown")
    }

    override fun playbackServiceChanged(active: Boolean) {
        service = active
        event("serviceChanged")
    }

    private fun snapshot(reason: String) {
        // Callbacks carry no source timestamp and may still be queued on the main looper.
        event("snapshot=$reason begin order=unknown")
        observe("playback=$reason") { recordPlayback(reason, audio.activePlaybackConfigurations) }
        observe("devices=$reason") { recordDevices(reason, audio.getDevices(AudioManager.GET_DEVICES_ALL)) }
        event("snapshot=$reason end")
    }

    private inline fun observe(step: String, action: () -> Unit) {
        try {
            action()
        } catch (_: SecurityException) {
            event("$step error=denied gap=unknown")
        } catch (_: RuntimeException) {
            event("$step error=unavailable gap=unknown")
        }
    }

    // Android can kill the process without calling onTerminate. The next start marks a gap.
    override fun onTerminate() {
        if (!closed) {
            closed = true
            observe("playback=unregister") {
                audio.unregisterAudioPlaybackCallback(playback)
                event("playback=unregistered")
            }
            observe("devices=unregister") {
                audio.unregisterAudioDeviceCallback(devices)
                event("devices=unregistered")
            }
            event("process=stop gap=unknown")
        }
        super.onTerminate()
    }

    private fun recordDevices(reason: String, devices: Array<AudioDeviceInfo>) {
        val at = SystemClock.elapsedRealtime()
        val types = devices.joinToString(",") {
            val direction = when {
                it.isSource -> "in"
                it.isSink -> "out"
                else -> "unknown"
            }
            "${it.type}/$direction"
        }
        event("devices=$reason count=${devices.size} types=[$types] order=unknown", at)
    }

    private fun recordPlayback(reason: String, configs: List<AudioPlaybackConfiguration>) {
        val at = SystemClock.elapsedRealtime()
        val categories = configs.joinToString(",") {
            val attributes = it.audioAttributes
            "${attributes.usage}/${attributes.contentType}"
        }
        event("playback=$reason count=${configs.size} categories=[$categories] order=unknown", at)
    }

    private fun event(text: String, at: Long = SystemClock.elapsedRealtime()) {
        module.usb.probeEvent("bt420 observedAtMs=$at $text visible=$visible service=$service " +
            "stream=${module.audioState} focusEffect=${module.focusEffect}")
    }
}
