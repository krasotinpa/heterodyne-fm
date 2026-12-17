package fm.heterodyne.app

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import org.robolectric.Shadows.shadowOf
import fm.heterodyne.app.module.ConnectionState
import fm.heterodyne.app.module.TransitionSnapshot
import fm.heterodyne.app.module.TransitionState
import fm.heterodyne.app.module.DeviceProfile
import fm.heterodyne.app.receiver.FakeReceiver
import fm.heterodyne.app.receiver.ReceiverProfiles
import fm.heterodyne.app.sdr.SdrProfile
import fm.heterodyne.ui.contract.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SdrBindingTest {
    private val id = ReceiverId(SdrProfile.kind.value)
    // A real SDR has no confirmed station until its first successful tune.
    private fun uninitializedReceiver() = FakeReceiver(SdrProfile.kind).apply {
        snapshot = TransitionSnapshot(TransitionState.Idle, null, null)
    }

    private fun choose(token: Long?) = RadioAction.ChangeSetting(SettingChange.Receiver(id, token))

    @Test fun noConsentOnDiscoveryOrRetryAndAnOfferCannotSurviveReplug() {
        val fake = uninitializedReceiver()
        val profile = DeviceProfile("synthetic-sdr", SdrProfile.kind)
        with(AdapterFixture(ReceiverProfiles.Module.withProfile(SdrProfile), otherDevice = profile, otherReceiver = fake)) {
            fun binding() = radio.state.value.receiver.availableProfiles.single { it.id == id }.binding
            fun sync() { drainWorker(); idleMain() }
            try {
                connect()
                val token = (binding() as ManualBinding.Candidate).token
                assertTrue(send(choose(token)) is Admission.Rejected)
                send(RadioAction.EnterParking)
                assertTrue(send(choose(null)) is Admission.Rejected)
                assertTrue(send(choose(token+1)) is Admission.Rejected)
                sync()
                assertEquals(ConnectionState.Disconnected, fake.state)
                assertEquals(Admission.Accepted, send(choose(token)))
                sync()
                assertEquals(ManualBinding.Bound, binding())
                assertEquals(ConnectionState.Observing, fake.state)
                module.usb.setFixtureConnected(false)
                sync()
                assertEquals(ConnectionState.Disconnected, fake.state)
                module.usb.setFixtureConnected(true)
                sync()
                module.usb.retry()
                sync()
                val next = (binding() as ManualBinding.Candidate).token
                assertNotEquals(token, next)
                assertTrue(send(choose(token)) is Admission.Rejected)
                assertEquals(ConnectionState.Disconnected, fake.state)
                assertEquals(Admission.Accepted, send(choose(next)))
                sync()
                assertEquals(ConnectionState.Observing, fake.state)
                assertTrue(fake.selected.isEmpty())
            } finally { close() }
        }
    }

    @Test fun alreadyBoundReceiverMayAutostartOnlyWithFocusOnceAndOnlyWhileAttached() {
        for (focus in listOf(false, true)) {
            val fake = uninitializedReceiver()
            with(AdapterFixture(ReceiverProfiles(listOf(SdrProfile)), otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = fake)) {
                try {
                    connect()
                    val token = (radio.state.value.receiver.availableProfiles.single().binding as ManualBinding.Candidate).token
                    send(RadioAction.EnterParking)
                    assertEquals(Admission.Accepted, send(choose(token)))
                    drainWorker(); idleMain()
                    send(RadioAction.ExitParking)
                    assertTrue(fake.selected.isEmpty())
                    session.rememberStation(fm.heterodyne.app.module.Band.FM, 90300) {}
                    session.setLastPlayed(true)
                    drainStorage()
                    val manager = shadowOf(context.getSystemService(AudioManager::class.java))
                    manager.setNextFocusRequestResponse(if (focus) AudioManager.AUDIOFOCUS_REQUEST_GRANTED else AudioManager.AUDIOFOCUS_REQUEST_FAILED)
                    fun settle() { repeat(6) { drainStorage(); drainWorker(); idleMain(); poll() } }
                    module.openApplication()
                    settle()
                    val expected = if (focus) listOf(90300) else emptyList()
                    assertEquals(expected, fake.selected.map { it.frequencyKhz })
                    assertNotNull(manager.lastAudioFocusRequest)
                    if (!focus) assertEquals(FocusEffect.AutostartDenied, radio.state.value.playback.focus)
                    module.openApplication()
                    settle()
                    assertEquals(expected, fake.selected.map { it.frequencyKhz })
                    module.usb.setFixtureConnected(false)
                    settle()
                    module.usb.setFixtureConnected(true)
                    settle()
                    assertEquals(ConnectionState.Disconnected, fake.state)
                    assertEquals(expected, fake.selected.map { it.frequencyKhz })
                } finally { close() }
            }
        }
    }

    @Test fun queuedConfirmationExpiresWhenParkingCloses() {
        val fake = uninitializedReceiver()
        with(AdapterFixture(ReceiverProfiles(listOf(SdrProfile)), otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = fake)) {
            try {
                connect()
                val token = (radio.state.value.receiver.availableProfiles.single().binding as ManualBinding.Candidate).token
                send(RadioAction.EnterParking)
                assertEquals(Admission.Accepted, send(choose(token)))
                send(RadioAction.ExitParking)
                drainWorker(); idleMain()
                assertEquals(ConnectionState.Disconnected, fake.state)
                assertTrue(fake.selected.isEmpty())
            } finally { close() }
        }
    }

    @Test fun launcherReentryRestartsBoundReceiverButRebindingDoesNotResetLimit() {
        val fake = uninitializedReceiver()
        with(AdapterFixture(ReceiverProfiles(listOf(SdrProfile)), otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = fake)) {
            fun settle() { repeat(6) { drainStorage(); drainWorker(); idleMain(); poll() } }
            fun bind() {
                val token = (radio.state.value.receiver.availableProfiles.single().binding as ManualBinding.Candidate).token
                send(RadioAction.EnterParking)
                assertEquals(Admission.Accepted, send(choose(token)))
                settle()
                send(RadioAction.ExitParking)
            }
            try {
                connect()
                session.rememberStation(fm.heterodyne.app.module.Band.FM, 90300) {}
                session.setLastPlayed(true)
                drainStorage()
                module.openApplication()
                settle()
                bind()
                assertTrue(fake.selected.isEmpty())
                for (intent in listOf(Intent(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED),
                    Intent(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))) {
                    intent.receiveLaunch(false) { module.openApplication(it, intent.isManualMain()) }
                    settle()
                    assertTrue(fake.selected.isEmpty())
                }
                val intent = Intent(Intent.ACTION_MAIN)
                intent.receiveLaunch(true) { module.openApplication(it, intent.isManualMain()) }
                settle()
                assertEquals(1, fake.selected.size)
                module.usb.setFixtureConnected(false)
                settle()
                module.usb.setFixtureConnected(true)
                settle()
                bind()
                module.openApplication()
                settle()
                assertEquals(1, fake.selected.size)
            } finally { close() }
        }
    }

    @Test fun permissionMustExistAtOpeningBeforeTheStorageCallback() {
        val fake = uninitializedReceiver()
        with(AdapterFixture(ReceiverProfiles(listOf(SdrProfile)), otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = fake)) {
            fun settle() { repeat(6) { drainStorage(); drainWorker(); idleMain(); poll() } }
            try {
                connect()
                val token = (radio.state.value.receiver.availableProfiles.single().binding as ManualBinding.Candidate).token
                send(RadioAction.EnterParking)
                send(choose(token))
                settle()
                send(RadioAction.ExitParking)
                session.rememberStation(fm.heterodyne.app.module.Band.FM, 90300) {}
                session.setLastPlayed(true)
                drainStorage()
                fake.state = ConnectionState.PermissionPending
                poll(); idleMain()
                module.openApplication()
                fake.state = ConnectionState.Observing
                settle()
                assertTrue(fake.selected.isEmpty())
            } finally { close() }
        }
    }

    @Test fun savedKindCannotAutostartOnUnconfirmedAttachment() {
        val fake = uninitializedReceiver()
        with(AdapterFixture(ReceiverProfiles(listOf(SdrProfile)), otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = fake)) {
            try {
                connect()
                session.rememberStation(fm.heterodyne.app.module.Band.FM, 90300) {}
                session.setLastPlayed(true)
                drainStorage()
                module.openApplication()
                repeat(5) { drainStorage(); drainWorker(); idleMain(); poll() }
                assertEquals(ConnectionState.Disconnected, fake.state)
                assertTrue(fake.selected.isEmpty())
                assertEquals(0, starts)
            } finally { close() }
        }
    }
}
