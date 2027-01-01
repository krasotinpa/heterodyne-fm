package fm.heterodyne.app

import android.app.Application
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import fm.heterodyne.ui.compose.RadioContent
import fm.heterodyne.ui.contract.RadioUi
import fm.heterodyne.app.audio.PlaybackService
import fm.heterodyne.app.receiver.ReceiverProfiles
import fm.heterodyne.app.sdr.SdrProfile
import fm.heterodyne.app.host.AndroidDrivingSpeedSource
import fm.heterodyne.app.host.DrivingMonitor
import fm.heterodyne.app.host.DrivingSpeedSource

/** Wires process-wide storage, module control and diagnostics. */
open class StationsApplication : Application() {
    protected open fun receiverFixture(): fm.heterodyne.app.receiver.ReceiverFixture? = null
    protected open fun receiverFixtures(): List<fm.heterodyne.app.receiver.Receiver> = emptyList()
    protected open fun onlineCatalog(): fm.heterodyne.app.stations.CatalogReader = fm.heterodyne.app.stations.HttpsCatalogReader()
    lateinit var session: StationsSession
        private set
    lateinit var module: StationsModule
        private set
    lateinit var diagnostics: StationsDiagnostics
        private set

    lateinit var radio: ApplicationAdapter
        private set

    // Keep the GPS subscription and R21 timers across a foreground screen recreation.
    protected open fun speedSource(changed: () -> Unit): DrivingSpeedSource =
        AndroidDrivingSpeedSource(this, Handler(mainLooper), changed)

    internal val drivingMonitor: DrivingMonitor by lazy {
        DrivingMonitor(speedSource { drivingMonitor.poll() }, android.os.SystemClock::elapsedRealtime,
            module::updateDriving, diagnostics::drivingEvent)
    }

    @Composable
    internal open fun RenderRadio(radio: RadioUi, onToolsClosed: () -> Unit) {
        RadioContent(radio, onToolsClosed = onToolsClosed)
    }

    internal open fun beforeRadioOpen(reused: Boolean) = Unit
    internal open fun radioScreenStarted() = Unit
    internal open fun radioScreenStopped() = Unit
    internal open fun playbackServiceChanged(active: Boolean) = Unit

    override fun onCreate() {
        super.onCreate()
        val main = Handler(Looper.getMainLooper())
        session = StationsSession(this, main, onlineCatalog = ::onlineCatalog)
        val fixture = receiverFixture()
        // The preflight application must never discover or open a physical SDR.
        val fakeReceivers = if (fixture == null) emptyList() else receiverFixtures()
        val profiles = if (fixture == null || fakeReceivers.any { it.kind == SdrProfile.kind })
            ReceiverProfiles.Module.withProfile(SdrProfile) else ReceiverProfiles.Module
        module = StationsModule(this, main, session, profiles = profiles, additionalReceivers = fakeReceivers, fixture = fixture) {
            startForegroundService(Intent(this, PlaybackService::class.java))
        }
        diagnostics = StationsDiagnostics(this, main, module.usb)
        radio = ApplicationAdapter(this, module, session, diagnostics)
        session.load {
            main.post { module.usb.start() }
        }
    }
}
