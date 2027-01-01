package fm.heterodyne.app

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import java.time.Duration
import kotlin.time.TestTimeSource
import kotlin.time.Duration.Companion.milliseconds
import org.robolectric.shadows.ShadowSystemClock
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import org.robolectric.Shadows.shadowOf
import fm.heterodyne.app.module.ConnectionState
import fm.heterodyne.app.module.TransitionSnapshot
import fm.heterodyne.app.module.TransitionState
import fm.heterodyne.app.module.DeviceProfile
import fm.heterodyne.app.module.signalFrame
import fm.heterodyne.app.receiver.FakeReceiver
import fm.heterodyne.app.receiver.Receiver
import fm.heterodyne.app.receiver.ReceiverCapabilities
import fm.heterodyne.app.receiver.ReceiverKind
import fm.heterodyne.app.receiver.ReceiverReception
import fm.heterodyne.app.receiver.ReceiverProfiles
import fm.heterodyne.app.sdr.SdrProfile
import fm.heterodyne.ui.compose.RadioContent
import fm.heterodyne.ui.contract.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SdrConnectionTest {
    private val id = ReceiverId(SdrProfile.kind.value)
    // A real SDR has no confirmed station until its first successful tune.
    private fun uninitializedReceiver() = FakeReceiver(SdrProfile.kind).apply {
        snapshot = TransitionSnapshot(TransitionState.Idle, null, null)
    }

    private fun choose() = RadioAction.ChangeSetting(SettingChange.Receiver(id))

    @Config(qualifiers = "w1280dp-h720dp-land")
    @OptIn(ExperimentalTestApi::class)
    @Test fun efirShowsReadinessAfterSdrPermissionBeforeTheFirstTune() {
        val receiver = uninitializedReceiver()
        with(AdapterFixture(ReceiverProfiles(listOf(SdrProfile)), otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = receiver)) {
            try {
                connect()
                session.rememberStation(fm.heterodyne.app.module.Band.FM, 90300) {}
                drainStorage()
                runAndroidComposeUiTest<ComponentActivity> {
                    setContent { RadioContent(radio) }
                    val status = onNodeWithTag("efir-status")
                    for ((connection, text) in listOf(
                        ConnectionState.DeviceFound to "Подключение идёт",
                        ConnectionState.PermissionPending to "Нужно разрешение USB",
                        ConnectionState.Observing to "Москва",
                    )) {
                        runOnUiThread {
                            receiver.state = connection
                            poll()
                            idleMain()
                        }
                        status.assertTextEquals(text)
                        runOnIdle {
                            val state = radio.state.value
                            assertEquals(connection == ConnectionState.Observing, Control.Start in state.enabled)
                            assertEquals(PlaybackStatus.Stopped, state.playback.status)
                            assertNull(state.tuning.confirmed)
                            assertEquals(90300, state.tuning.saved?.frequencyKhz)
                            assertTrue(receiver.selected.isEmpty())
                            assertEquals(0, starts)
                        }
                    }
                    runOnUiThread {
                        assertEquals(Admission.Accepted, send(RadioAction.TuneFrequency(90300)))
                        drainWorker(); idleMain(); drainWorker(); poll(); idleMain()
                        assertEquals(90300, radio.state.value.tuning.confirmed?.frequencyKhz)
                        assertEquals(1, starts)
                        assertEquals(Admission.Accepted, send(RadioAction.Stop))
                        drainWorker(); poll(); idleMain()
                    }
                    status.assertTextEquals("Москва")
                    assertEquals(PlaybackStatus.Stopped, radio.state.value.playback.status)
                }
            } finally { close() }
        }
    }

    @Test fun receptionExpiresWhileWaitingForMainAndWithoutPolling() {
        val clock = TestTimeSource()
        val fake = FakeReceiver(SdrProfile.kind)
        val monitored = object : Receiver by fake {
            override val capabilities = ReceiverCapabilities(false, false, false, false, false, fmQuality = true)
            override var reception: ReceiverReception? = null
        }
        with(AdapterFixture(ReceiverProfiles(listOf(SdrProfile)), timeSource = clock,
            otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = monitored)) {
            try {
                connect()
                fun advance(ms: Long) {
                    clock += ms.milliseconds
                    ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
                    idleMain()
                }
                fun report(level: Int) {
                    val now = SystemClock.elapsedRealtime()
                    monitored.reception = ReceiverReception(level, null, now, now + 1_500)
                    poll()
                }
                fun assertEight(age: Int, remaining: Long) {
                    val sample = requireNotNull(radio.state.value.tuning.reception)
                    assertEquals(8, sample.level)
                    assertNull(sample.snrDb)
                    assertEquals(age, sample.ageSeconds)
                    assertEquals(remaining, (-sample.deadline.elapsedNow()).inWholeMilliseconds)
                }
                report(7)
                advance(1_500)
                assertNull("an expired message reached main", radio.state.value.tuning.reception)
                report(8)
                advance(900)
                assertEight(0, 600)
                advance(100)
                assertEight(1, 500)
                advance(500)
                assertNull("no further receiver poll", radio.state.value.tuning.reception)
                report(8)
                idleMain()
                assertEight(0, 1_500)
                val before = radio.state.value
                advance(500)
                report(8)
                idleMain()
                assertEight(0, 1_500)
                val renewed = radio.state.value
                assertEquals(before.copy(tuning = before.tuning.copy(reception = renewed.tuning.reception)), renewed)
                assertTrue(fake.selected.isEmpty())
                assertEquals(0, starts)
                advance(750)
                fake.snapshot = fake.snapshot.copy(confirmed = fake.snapshot.confirmed!!.copy(frequencyKhz = 108000))
                report(9)
                idleMain()
                advance(750)
                assertEquals(108000, radio.state.value.tuning.confirmed?.frequencyKhz)
                assertEquals(9, radio.state.value.tuning.reception?.level)
                advance(750)
                assertNull(radio.state.value.tuning.reception)
                assertEquals(0, starts)
            } finally { close() }
        }
    }

    @Test fun receptionBelongsToOneReceiverButThePersistedSwitchIsShared() {
        val fake = FakeReceiver(SdrProfile.kind)
        val monitored = object : Receiver by fake {
            override val capabilities = ReceiverCapabilities(false, false, false, false, false, fmQuality = true)
            override val reception = SystemClock.elapsedRealtime().let { now ->
                ReceiverReception(6, null, now - 1_000, now + 500)
            }
        }
        with(AdapterFixture(ReceiverProfiles.Module.withProfile(SdrProfile),
            otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = monitored)) {
            try {
                connect()
                receive(28)
                transport.enqueueReceived(signalFrame(6) + signalFrame(6))
                poll(); idleMain()
                assertEquals(8, radio.state.value.tuning.reception?.level)
                send(RadioAction.EnterParking)
                assertEquals(Admission.Accepted, send(choose()))
                drainWorker(); idleMain()
                assertTrue(Feature.FmQuality in radio.state.value.receiver.features)
                val reading = requireNotNull(radio.state.value.tuning.reception)
                assertEquals(6, reading.level)
                assertNull(reading.snrDb)
                assertEquals(1, reading.ageSeconds)
                val unchanged = radio.state.value
                adapter.publish()
                assertSame("republishing the same measurement must not change its deadline", unchanged, radio.state.value)
                assertEquals(Admission.Accepted, send(RadioAction.ChangeSetting(SettingChange.ShowReception(false))))
                assertFalse(RadioSettings(context).snapshot(module = false).showReception)
                assertEquals(6, radio.state.value.tuning.reception?.level)
                fake.snapshot = fake.snapshot.copy(state = TransitionState.Seeking)
                poll(); idleMain()
                assertNull(radio.state.value.tuning.reception)
                fake.snapshot = fake.snapshot.copy(state = TransitionState.Idle)
                poll(); idleMain()
                assertEquals(6, radio.state.value.tuning.reception?.level)
                send(RadioAction.ChangeSetting(SettingChange.Receiver(ReceiverId(ReceiverKind.Module.value))))
                drainWorker(); idleMain()
                assertNull(radio.state.value.tuning.reception)
                assertFalse(Feature.FmQuality in radio.state.value.receiver.features)
                assertFalse(radio.state.value.settings.showReception)
                receive(28)
                transport.enqueueReceived(signalFrame(0))
                poll(); idleMain()
                assertEquals(0, radio.state.value.tuning.reception?.level)
                assertEquals(0, transport.sendCount)
                assertEquals(0, starts)
                assertTrue(fake.selected.isEmpty())
            } finally { close() }
        }
    }

    @Test fun selectedSdrConnectsAndReconnectsWithoutStartingRadio() {
        val fake = uninitializedReceiver()
        with(AdapterFixture(ReceiverProfiles(listOf(SdrProfile)), otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = fake)) {
            try {
                connect()
                assertEquals(ConnectionState.Observing, fake.state)
                module.usb.setFixtureConnected(false)
                drainWorker(); idleMain()
                assertEquals(ConnectionState.Disconnected, fake.state)
                module.usb.setFixtureConnected(true)
                drainWorker(); idleMain()
                assertEquals(ConnectionState.Observing, fake.state)
                assertTrue(fake.selected.isEmpty())
                assertEquals(0, starts)
            } finally { close() }
        }
    }

    @Test fun connectedReceiverMayAutostartOnlyWithFocusOnceAndOnlyWhileAttached() {
        for (focus in listOf(false, true)) {
            val fake = uninitializedReceiver()
            with(AdapterFixture(ReceiverProfiles(listOf(SdrProfile)), otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = fake)) {
                try {
                    connect()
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
                    assertEquals(ConnectionState.Observing, fake.state)
                    assertEquals(expected, fake.selected.map { it.frequencyKhz })
                } finally { close() }
            }
        }
    }

    @Test fun queuedSdrChoiceExpiresWhenParkingCloses() {
        val fake = uninitializedReceiver()
        with(AdapterFixture(ReceiverProfiles.Module.withProfile(SdrProfile), otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = fake)) {
            try {
                connect()
                assertTrue(send(choose()) is Admission.Rejected)
                send(RadioAction.EnterParking)
                assertNull(radio.state.value.receiver.availableProfiles.single { it.id == id }.binding)
                assertEquals(Admission.Rejected(RejectReason.StaleContext),
                    send(RadioAction.ChangeSetting(SettingChange.Receiver(id, bindingToken = 17))))
                assertEquals(Admission.Accepted, send(choose()))
                send(RadioAction.ExitParking)
                drainWorker(); idleMain()
                assertEquals(ConnectionState.Disconnected, fake.state)
                send(RadioAction.EnterParking)
                assertEquals(Admission.Accepted, send(choose()))
                drainWorker(); idleMain()
                assertEquals(ConnectionState.Observing, fake.state)
                assertTrue(fake.selected.isEmpty())
            } finally { close() }
        }
    }

    @Test fun launcherReentryStartsConnectedReceiverButReconnectDoesNotResetLimit() {
        val fake = uninitializedReceiver()
        with(AdapterFixture(ReceiverProfiles(listOf(SdrProfile)), otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = fake)) {
            fun settle() { repeat(6) { drainStorage(); drainWorker(); idleMain(); poll() } }
            try {
                connect()
                session.rememberStation(fm.heterodyne.app.module.Band.FM, 90300) {}
                session.setLastPlayed(true)
                drainStorage()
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

    @Test fun pendingOpeningCannotCrossAnSdrReconnect() {
        val fake = uninitializedReceiver()
        with(AdapterFixture(ReceiverProfiles(listOf(SdrProfile)), otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = fake)) {
            try {
                connect()
                session.rememberStation(fm.heterodyne.app.module.Band.FM, 90300) {}
                session.setLastPlayed(true)
                drainStorage()
                module.openApplication()
                module.usb.setFixtureConnected(false)
                drainWorker(); idleMain()
                module.usb.setFixtureConnected(true)
                drainWorker(); idleMain()
                repeat(5) { drainStorage(); drainWorker(); idleMain(); poll() }
                assertEquals(ConnectionState.Observing, fake.state)
                assertTrue(fake.selected.isEmpty())
                assertEquals(0, starts)
            } finally { close() }
        }
    }

    @Test fun oldObservationCannotStartTheNewSdrSession() {
        val fake = uninitializedReceiver()
        with(AdapterFixture(ReceiverProfiles(listOf(SdrProfile)), otherDevice = DeviceProfile("sdr", SdrProfile.kind), otherReceiver = fake)) {
            try {
                connect()
                session.rememberStation(fm.heterodyne.app.module.Band.FM, 90300) {}
                session.setLastPlayed(true)
                drainStorage()
                module.usb.setFixtureConnected(false)
                drainWorker()
                module.usb.setFixtureConnected(true)
                drainWorker()
                // The worker has reconnected, but the Activity has not yet received that observation.
                assertEquals(ConnectionState.Observing, module.moduleState)
                assertNotEquals(module.generation, module.usb.connectionGeneration)
                module.openApplication()
                repeat(5) { drainStorage(); drainWorker(); idleMain(); poll() }
                assertEquals(ConnectionState.Observing, fake.state)
                assertTrue(fake.selected.isEmpty())
            } finally { close() }
        }
    }

}
