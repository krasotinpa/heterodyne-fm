package fm.heterodyne.app.qualitywizard

import android.os.SystemClock
import fm.heterodyne.app.audio.AudioSource
import fm.heterodyne.app.audio.UsbAudioPort
import fm.heterodyne.app.host.ReceiverPreferences
import fm.heterodyne.app.module.DeviceProfile
import fm.heterodyne.app.module.UsbTransport
import fm.heterodyne.app.receiver.Receiver
import fm.heterodyne.app.receiver.ReceiverFixture
import fm.heterodyne.app.sdr.SdrBackend
import fm.heterodyne.app.sdr.SdrProfile
import fm.heterodyne.app.sdr.SdrReceiver
import fm.heterodyne.app.test.EmulatorOnlyRunner
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class WizardEmulatorRunner : EmulatorOnlyRunner() {
    override fun applicationClass(className: String) = WizardEmulatorApplication::class.java.name
}

class WizardEmulatorApplication : FmQualityApplication() {
    internal val transitions = AtomicInteger()
    @Volatile internal var playReferenceTone = false
    private val referenceTone: ByteArray by lazy {
        // 1 kHz FM modulation, 30 kHz peak deviation at 240 ksample/s. One full modulation period.
        val samples = 240
        var phase = 0.0
        ByteArray(samples * 2).also { period ->
            for (sample in 0 until samples) {
                phase += 2 * PI * 30_000 / 240_000 * sin(2 * PI * sample / samples)
                period[2 * sample] = (127.5 + 110 * cos(phase)).roundToInt().toByte()
                period[2 * sample + 1] = (127.5 + 110 * sin(phase)).roundToInt().toByte()
            }
        }
    }
    private val moduleTransport = object : UsbTransport {
        private var cid = 27
        private var initial = true
        private var sequence = 0
        override fun open(profile: DeviceProfile) { cid = 27; initial = true; sequence = 0 }
        override fun close() = Unit
        override fun send(bytes: ByteArray) {
            if (bytes[6].toInt() and 255 == 0x82) cid = bytes[8].toInt() and 255
        }
        override fun receive(): ByteArray {
            val status = frame(byteArrayOf(0x24, 0, 40))
            val station = ByteArray(65).also {
                it[0] = 0x22
                it[1] = 0x20
                it[2] = cid.toByte()
                "FIXTURE STATION ".toByteArray().copyInto(it, 9)
            }
            val text = ByteArray(66) { 0x20 }.also {
                it[0] = 0x23
                it[1] = 0
                "FIXTURE MESSAGE\r".toByteArray().copyInto(it, 2)
            }
            val stationFrame = frame(station)
            if (initial) {
                initial = false
                return stationFrame
            }
            return status + stationFrame + frame(text)
        }
        private fun frame(body: ByteArray): ByteArray =
            byteArrayOf(-6, 85, (sequence++).toByte(), 0, (body.size + 1).toByte()) +
                body + (-body.sumOf { it.toInt() and 255 }).toByte()
    }
    private val moduleAudio = object : AudioSource, UsbAudioPort {
        override fun open() = Unit
        override fun read(out: ByteArray): Int {
            SystemClock.sleep(10)
            val size = minOf(out.size, 1920)
            out.fill(0, 0, size)
            return size
        }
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
            if (playReferenceTone) {
                val period = referenceTone
                val offset = ((sequence % period.size) * (data.size % period.size) % period.size).toInt()
                for (index in data.indices) data[index] = period[(offset + index) % period.size]
            } else {
                data.fill(126)
                data[0] = 0
                data[1] = -1
            }
            return sequence++
        }
        override fun close(connected: Boolean) = connected
    }

    override fun onCreate() {
        ReceiverPreferences(getSharedPreferences("receiver", MODE_PRIVATE)).selectKind(SdrProfile.kind)
        super.onCreate()
    }

    override fun receiverFixture() = ReceiverFixture(DeviceProfile("emulator-module"), moduleTransport, moduleAudio,
        moduleAudio, listOf(simulatedSdr))

    override fun receiverFixtures(): List<Receiver> = listOf(SdrReceiver(backend, {}, SystemClock::elapsedRealtime))
}
