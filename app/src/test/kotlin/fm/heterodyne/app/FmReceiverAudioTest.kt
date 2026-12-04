package fm.heterodyne.app

import android.app.Application
import android.media.AudioManager
import fm.heterodyne.app.audio.FmIqInput
import fm.heterodyne.app.audio.WheelController
import fm.heterodyne.app.module.DeviceProfile
import fm.heterodyne.app.receiver.*
import fm.heterodyne.ui.contract.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FmReceiverAudioTest {
    private class Input(val control: FakeReceiver) : Receiver by control, FmIqInput {
        val opened = CountDownLatch(1)
        val closed = CountDownLatch(1)
        @Volatile var refuseStop = false
        override fun startIq(sampleRate: Int, samples: (ByteArray, Int) -> Unit, failed: () -> Unit) {
            opened.countDown()
        }
        override fun stopIq() {
            check(!refuseStop) { "Input worker is still running" }
            closed.countDown()
        }
    }

    @Test fun switchingWaitsForConfirmedIqStopBeforeClosingTheControlBackend() {
        val kind = ReceiverKind("rtl-fixture")
        val input = Input(FakeReceiver(kind))
        val profiles = ReceiverProfiles.Module.withProfile(ReceiverProfile(kind, "FM", 0, 0) { false })
        with(AdapterFixture(profiles, otherDevice = DeviceProfile("synthetic-iq", kind), otherReceiver = input)) {
            try {
                connect()
                fun select(id: ReceiverKind) {
                    assertEquals(Admission.Accepted, send(RadioAction.ChangeSetting(SettingChange.Receiver(ReceiverId(id.value)))))
                    drainWorker(); idleMain()
                }
                send(RadioAction.EnterParking)
                select(kind)
                send(RadioAction.ExitParking)
                send(RadioAction.Start)
                drainWorker(); idleMain()
                assertTrue(input.opened.await(2, TimeUnit.SECONDS))
                input.refuseStop = true
                send(RadioAction.EnterParking)
                select(ReceiverKind.Module)
                assertEquals(kind, module.selectedReceiver)
                assertEquals(fm.heterodyne.app.module.ConnectionState.Observing, input.control.state)
                assertEquals(1L, input.closed.count)
                input.refuseStop = false
                select(ReceiverKind.Module)
                assertEquals(ReceiverKind.Module, module.selectedReceiver)
                assertEquals(0L, input.closed.count)
                assertEquals(fm.heterodyne.app.module.ConnectionState.Disconnected, input.control.state)
            } finally { input.refuseStop = false; close() }
        }
    }

    @Test fun savedR25TargetStartsIqOnlyAfterAudioFocusIsGranted() {
        val kind = ReceiverKind("rtl-fixture")
        val input = Input(FakeReceiver(kind))
        val profiles = ReceiverProfiles(listOf(ReceiverProfile(kind, "FM", 0, 0) { false }))
        with(AdapterFixture(profiles, otherDevice = DeviceProfile("synthetic-iq", kind), otherReceiver = input)) {
            try {
                connect()
                drainStorage()
                session.rememberStation(fm.heterodyne.app.module.Band.FM, 97700) {}
                session.setLastPlayed(true)
                drainStorage()
                module.openApplication()
                drainStorage()
                repeat(4) { drainWorker(); idleMain(); poll(); drainStorage() }
                val service = requireNotNull(shadowOf(context).nextStartedService)
                assertTrue(service.getBooleanExtra(fm.heterodyne.app.audio.PlaybackService.EXTRA_AUTOSTART, false))
                assertEquals(listOf(97700), input.control.selected.map { it.frequencyKhz })
                assertEquals(1L, input.opened.count)
                module.playAudio(autostart = true, stopped = {})
                drainWorker(); idleMain()
                assertTrue(input.opened.await(2, TimeUnit.SECONDS))
                module.userStop()
                drainWorker(); idleMain(); drainStorage()
                assertFalse(session.screen.state!!.lastPlayed)
                assertTrue(input.closed.await(2, TimeUnit.SECONDS))
            } finally { close() }
        }
    }

    @Test fun oneOrTwoReceiversRouteStartStopFocusAndSwitchThroughTheSelectedIqStream() {
        for (dual in listOf(false, true)) {
            val kind = ReceiverKind("rtl-fixture")
            val control = FakeReceiver(kind)
            val receiver = Input(control)
            val profile = ReceiverProfile(kind, "FM", 0, 0) { false }
            val profiles = if (dual) ReceiverProfiles.Module.withProfile(profile) else ReceiverProfiles(listOf(profile))
            with(AdapterFixture(profiles, otherDevice = DeviceProfile("synthetic-iq", kind), otherReceiver = receiver)) {
                try {
                    connect()
                    fun choose(id: ReceiverKind) {
                        send(RadioAction.EnterParking)
                        assertEquals(Admission.Accepted, send(RadioAction.ChangeSetting(SettingChange.Receiver(ReceiverId(id.value)))))
                        drainWorker(); idleMain()
                        send(RadioAction.ExitParking)
                    }
                    if (dual) choose(kind)
                    assertEquals(kind, module.selectedReceiver)
                    assertTrue(radio.state.value.receiver.features.isEmpty())
                    assertFalse(module.capabilities.stereo || module.capabilities.signalLevel || module.capabilities.rds)
                    val wheel = WheelController({ _, _ -> {} }, module::selectStation, module::seekStation)
                    wheel.update(module.activeEntries, module.currentStation, module.capabilities)
                    wheel.longPress(fm.heterodyne.app.module.Direction.Up)
                    wheel.keyUp()
                    assertTrue(control.selected.isEmpty())
                    wheel.next()
                    wheel.close()
                    drainWorker(); idleMain()
                    assertEquals(module.activeEntries.first().frequencyKhz, control.selected.single().frequencyKhz)
                    assertEquals(Admission.Accepted, send(RadioAction.Start))
                    drainWorker()
                    assertTrue("Selected IQ input must start", receiver.opened.await(2, TimeUnit.SECONDS))
                    idleMain()
                    val manager = shadowOf(context.getSystemService(AudioManager::class.java))
                    val request = requireNotNull(manager.lastAudioFocusRequest)
                    request.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
                    assertEquals(FocusEffect.Ducking, radio.state.value.playback.focus)
                    request.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
                    assertEquals(FocusEffect.Normal, radio.state.value.playback.focus)
                    if (dual) choose(ReceiverKind.Module) else send(RadioAction.Stop)
                    drainWorker(); idleMain(); drainStorage()
                    assertTrue("The previous IQ session must stop", receiver.closed.await(2, TimeUnit.SECONDS))
                    assertSame(request.audioFocusRequest, manager.lastAbandonedAudioFocusRequest)
                    if (!dual) assertFalse(session.screen.state!!.lastPlayed)
                } finally { close() }
            }
        }
    }
}
