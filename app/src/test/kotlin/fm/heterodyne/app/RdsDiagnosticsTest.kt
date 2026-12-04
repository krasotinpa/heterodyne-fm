package fm.heterodyne.app

import android.app.Application
import fm.heterodyne.app.audio.TunedFmIqInput
import fm.heterodyne.app.module.DeviceProfile
import fm.heterodyne.app.rds.recordedYksiIq
import fm.heterodyne.app.receiver.*
import fm.heterodyne.ui.contract.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RdsDiagnosticsTest {
    @Test fun acceptedTestReceiverPublishesFreshFieldsAndParkingSavesThePsPreference() {
        val kind = ReceiverKind("rds-stand")
        val backend = FakeReceiver(kind)
        val testReceiver = object : Receiver by backend {
            override val capabilities = ReceiverCapabilities(false, false, true, false, false)
            override var rds: ReceiverRds? = null
        }
        val profiles = ReceiverProfiles.Module.withProfile(ReceiverProfile(kind, "Тест RDS", 0, 0) { false })
        with(AdapterFixture(profiles, otherDevice = DeviceProfile("synthetic-rds", kind), otherReceiver = testReceiver)) {
            try {
                connect()
                send(RadioAction.EnterParking)
                val show = RadioAction.ChangeSetting(SettingChange.Ps(PsDisplay.Always))
                assertEquals(Admission.Rejected(RejectReason.Unsupported), send(show))
                send(RadioAction.ChangeSetting(SettingChange.Receiver(ReceiverId(kind.value))))
                drainWorker(); idleMain()
                assertEquals(PsDisplay.Hidden, radio.state.value.settings.psDisplay)
                assertEquals(Admission.Accepted, send(show))
                assertEquals(PsDisplay.Always, RadioSettings(context).snapshot(false).psDisplay)
                send(RadioAction.ExitParking)
                val now = android.os.SystemClock.elapsedRealtime()
                testReceiver.rds = ReceiverRds(90000, "MAYAK FM", "В эфире", now)
                poll(); idleMain()
                assertEquals(RdsTextView("MAYAK FM", "В эфире"), radio.state.value.tuning.rds)
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(29_999))
                poll(); idleMain()
                assertNotNull(radio.state.value.tuning.rds)
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(1))
                poll(); idleMain()
                assertNull(radio.state.value.tuning.rds)
                testReceiver.rds = ReceiverRds(90100, "Старое", null, android.os.SystemClock.elapsedRealtime())
                poll(); idleMain()
                assertNull(radio.state.value.tuning.rds)
                send(RadioAction.EnterParking)
                send(RadioAction.ChangeSetting(SettingChange.Receiver(ReceiverId(ReceiverKind.Module.value))))
                drainWorker(); idleMain()
                assertFalse(Feature.Rds in radio.state.value.receiver.features)
                assertNull(radio.state.value.tuning.rds)
            } finally { close() }
        }
    }

    @Test fun onlyTheSelectedTaggedStreamPublishesCountsInParking() {
        val kind = ReceiverKind("rtl-fixture")
        val control = FakeReceiver(kind)
        val ready = CountDownLatch(1)
        val input = object : Receiver by control, TunedFmIqInput {
            override var tuningEpoch = 1L
            lateinit var deliver: (Long, ByteArray, Int) -> Unit
            override fun startTunedIq(sampleRate: Int, samples: (Long, ByteArray, Int) -> Unit, failed: () -> Unit) {
                deliver = samples
                ready.countDown()
            }
            override fun stopIq() {}
        }
        val profiles = ReceiverProfiles.Module.withProfile(ReceiverProfile(kind, "FM", 0, 0) { false })
        with(AdapterFixture(profiles, otherDevice = DeviceProfile("synthetic-iq", kind), otherReceiver = input)) {
            try {
                connect()
                send(RadioAction.EnterParking)
                assertNull(radio.state.value.diagnostics.rdsGroups)
                send(RadioAction.ChangeSetting(SettingChange.Receiver(ReceiverId(kind.value))))
                drainWorker(); idleMain()
                send(RadioAction.ExitParking)
                send(RadioAction.Start)
                drainWorker(); idleMain()
                assertTrue(ready.await(2, TimeUnit.SECONDS))
                val iq = recordedYksiIq()
                input.deliver(1, iq, iq.size)
                poll(); idleMain()
                assertNull(radio.state.value.diagnostics.rdsGroups)
                send(RadioAction.EnterParking)
                assertEquals(RdsGroupRate(7, 8), radio.state.value.diagnostics.rdsGroups)
                assertFalse(module.capabilities.rds)
                input.tuningEpoch++
                poll(); idleMain()
                assertNull(radio.state.value.diagnostics.rdsGroups)
                send(RadioAction.ChangeSetting(SettingChange.Receiver(ReceiverId(ReceiverKind.Module.value))))
                drainWorker(); idleMain()
                input.deliver(1, iq, iq.size)
                poll(); idleMain()
                assertNull(radio.state.value.diagnostics.rdsGroups)
            } finally { close() }
        }
    }
}
