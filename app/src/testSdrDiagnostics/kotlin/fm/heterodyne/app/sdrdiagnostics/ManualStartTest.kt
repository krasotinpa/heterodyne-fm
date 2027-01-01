package fm.heterodyne.app.sdrdiagnostics

import android.app.Application
import fm.heterodyne.app.AdapterFixture
import fm.heterodyne.app.audio.SdrAudioObserver
import fm.heterodyne.app.module.DeviceProfile
import fm.heterodyne.app.receiver.ReceiverProfiles
import fm.heterodyne.app.sdr.SdrBackend
import fm.heterodyne.app.sdr.SdrProfile
import fm.heterodyne.app.sdr.SdrReceiver
import fm.heterodyne.ui.contract.Admission
import fm.heterodyne.ui.contract.RadioAction
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = ManualStartTest.App::class, sdk = [35])
class ManualStartTest {
    class App : Application(), SdrAudioObserver.Provider {
        var clock = 10L
        internal val requests = StartRequests { clock }
        val presses = mutableListOf<Long?>()
        override fun manualLaunch() = requests.bind(::ready)
        override fun stationReady(): SdrAudioObserver = ready(null)
        private fun ready(pressed: Long?): SdrAudioObserver {
            presses.add(pressed)
            error("End the model before starting audio")
        }
    }

    private fun exercise(block: AdapterFixture.(App) -> Unit) {
        val backend = object : SdrBackend {
            override fun current(deviceId: String) = true
            override fun open(deviceId: String, frequencyKhz: Int, attached: AtomicBoolean) = false
            override fun tune(frequencyKhz: Int) = false
            override fun read(data: ByteArray) = error("No IQ in this test")
            override fun close(connected: Boolean) = true
        }
        val receiver = SdrReceiver(backend, {}, { 0L })
        with(AdapterFixture(ReceiverProfiles(listOf(SdrProfile)), otherDevice = DeviceProfile("fake", SdrProfile.kind),
                otherReceiver = receiver)) {
            try {
                connect()
                block(context as App)
            } finally { close() }
        }
    }

    private fun AdapterFixture.start(app: App) {
        val result = runBlocking { app.requests.dispatch(RadioAction.Start, true, radio::dispatch) }
        assertEquals(Admission.Accepted, result)
    }

    @Test fun repeatedStartBeforeWorkerCannotReplaceTheOriginalTime() = exercise { app ->
        start(app)
        app.clock = 20L
        start(app)
        assertEquals(1, starts)
        drainWorker()
        assertEquals(listOf(10L), app.presses)
    }

    @Test fun repeatedStartAfterWorkerCannotLeaveATimeForAnUnrelatedSession() = exercise { app ->
        start(app)
        drainWorker()
        assertEquals(listOf(10L), app.presses)
        app.clock = 20L
        start(app)
        assertEquals(1, starts)
        assertNull(app.requests.take())
    }

    @Test fun stopBeforeTheWorkerCancelsThePressAndANewStartHasItsOwnTime() = exercise { app ->
        start(app)
        module.userStop()
        drainWorker()
        assertTrue(app.presses.isEmpty())
        assertNull(app.requests.take())
        app.clock = 30L
        start(app)
        drainWorker()
        assertEquals(listOf(30L), app.presses)
    }

    @Test fun disconnectedReceiverCannotPassAnOldPressToTheNextSession() = exercise { app ->
        module.usb.setFixtureConnected(false)
        start(app)
        drainWorker()
        idleMain()
        assertTrue(app.presses.isEmpty())
        assertNull(app.requests.take())
        module.usb.setFixtureConnected(true)
        drainWorker()
        idleMain()
        app.clock = 40L
        start(app)
        drainWorker()
        assertEquals(listOf(40L), app.presses)
    }

    @Test fun previousServiceMayFinishBeforeTheNewCommandWithoutLosingItsPress() = exercise { app ->
        module.updatePlaybackService(true)
        deferServiceStart = true
        start(app)
        assertEquals(1, starts)
        assertTrue(app.presses.isEmpty())

        // onDestroy of the old service, then onCreate and onStartCommand of the new one.
        module.updatePlaybackService(false)
        module.stopAudio()
        module.updatePlaybackService(true)
        module.playAudio(stopped = {})
        drainWorker()
        assertEquals(listOf(10L), app.presses)

        // The probe fails before audio opens. An unrelated launch must not reuse its time.
        module.playAudio(stopped = {})
        drainWorker()
        assertEquals(listOf(10L, null), app.presses)
    }

    @Test fun stopBeforeDelayedServiceRejectsTheCommandAndLeavesNoPressForTheNextLaunch() = exercise { app ->
        deferServiceStart = true
        start(app)
        module.updatePlaybackService(false)
        module.userStop()
        module.updatePlaybackService(true)
        var refused = false
        module.playAudio(stopped = { refused = true })
        drainWorker()
        assertTrue(refused)
        assertTrue(app.presses.isEmpty())
        module.startAudio(reclaim = true)
        module.playAudio(stopped = {})
        drainWorker()
        assertEquals(listOf(null), app.presses)
    }

    @Test fun secondRequestAfterOldServiceFinishesCannotReplaceTheFirstUndeliveredPress() = exercise { app ->
        module.updatePlaybackService(true)
        deferServiceStart = true
        start(app)
        module.updatePlaybackService(false)
        module.stopAudio()
        app.clock = 20L
        start(app)
        assertEquals(2, starts) // Existing service dispatch policy is unchanged.
        module.updatePlaybackService(true)
        module.playAudio(stopped = {})
        module.playAudio(stopped = {})
        drainWorker()
        assertEquals(listOf(10L, null), app.presses)
    }
}
