package fm.heterodyne.app.qualitywizard

import android.os.SystemClock
import fm.heterodyne.app.audio.AudioSource
import fm.heterodyne.app.audio.UsbAudioPort
import fm.heterodyne.app.host.ReceiverPreferences
import fm.heterodyne.app.module.DeviceProfile
import fm.heterodyne.app.module.FakeTransport
import fm.heterodyne.app.receiver.Receiver
import fm.heterodyne.app.receiver.ReceiverFixture
import fm.heterodyne.app.sdr.SdrBackend
import fm.heterodyne.app.sdr.SdrProfile
import fm.heterodyne.app.sdr.SdrReceiver
import fm.heterodyne.app.test.EmulatorOnlyRunner
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class WizardEmulatorRunner : EmulatorOnlyRunner() {
    override fun applicationClass(className: String) = WizardEmulatorApplication::class.java.name
}

class WizardEmulatorApplication : FmQualityApplication() {
    internal val transitions = AtomicInteger()
    private val moduleAudio = object : AudioSource, UsbAudioPort {
        override fun open() = Unit
        override fun read(out: ByteArray) = 0
        override fun badPackets() = 0L
        override fun close() = Unit
        override fun claim() = Unit
        override fun alt1() = Unit
        override fun alt0() = Unit
        override fun release() = Unit
    }
    private val simulatedSdr = DeviceProfile("emulator-rtl", SdrProfile.kind)
    private val backend = object : SdrBackend {
        private var sequence = 0L
        override fun current(deviceId: String) = deviceId == simulatedSdr.deviceId
        override fun open(deviceId: String, frequencyKhz: Int, attached: AtomicBoolean): Boolean {
            sequence = 0
            return current(deviceId) && attached.get()
        }
        override fun tune(frequencyKhz: Int): Boolean {
            transitions.incrementAndGet()
            return true
        }
        override fun read(data: ByteArray): Long {
            SystemClock.sleep(34)
            data.fill(126)
            data[0] = 0
            data[1] = -1
            return sequence++
        }
        override fun close(connected: Boolean) = connected
    }

    override fun onCreate() {
        ReceiverPreferences(getSharedPreferences("receiver", MODE_PRIVATE)).selectKind(SdrProfile.kind)
        super.onCreate()
    }

    override fun receiverFixture() = ReceiverFixture(DeviceProfile("emulator-module"), FakeTransport(), moduleAudio,
        moduleAudio, listOf(simulatedSdr))

    override fun receiverFixtures(): List<Receiver> = listOf(SdrReceiver(backend, {}, SystemClock::elapsedRealtime))
}
