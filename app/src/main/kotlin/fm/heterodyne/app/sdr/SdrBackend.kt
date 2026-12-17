package fm.heterodyne.app.sdr

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import fm.heterodyne.app.host.description
import fm.heterodyne.app.module.UsbEndpointDescription
import fm.heterodyne.app.module.UsbInterfaceDescription
import fm.heterodyne.app.receiver.ReceiverKind
import fm.heterodyne.app.receiver.ReceiverProfile
import java.util.concurrent.atomic.AtomicBoolean

private val interfaces = listOf(
    UsbInterfaceDescription(0, 0xff, 0, listOf(UsbEndpointDescription(0x81, 2, 512)), 0xff, 0xff),
    UsbInterfaceDescription(1, 0xff, 0, emptyList(), 0xff, 0xff),
)

// This generic Realtek map only identifies a candidate. The owner binds it for this attachment.
internal val SdrProfile = ReceiverProfile(ReceiverKind("rtl-sdr"), "SDR6 V4", 0x0bda, 0x2838) {
    it.interfaces == interfaces
}

internal fun UsbDevice.isSdrCandidate() =
    configurationCount == 1 && getConfiguration(0).id == 1 &&
        manufacturerName == "Realtek" && productName == "RTL2838UHIDIR" && SdrProfile.matches(description())

internal interface SdrBackend {
    fun current(deviceId: String): Boolean
    fun open(deviceId: String, frequencyKhz: Int, attached: AtomicBoolean): Boolean
    fun tune(frequencyKhz: Int): Boolean
    /** Zero-based sequence at the native boundary. Negative means a failed or incomplete transfer. */
    fun read(data: ByteArray): Long
    fun close(connected: Boolean): Boolean
}

internal object SdrNative {
    init { System.loadLibrary("sdr6") }
    // The JNI session is process-wide, even when an Android component is recreated.
    @Synchronized external fun open(fd: Int, khz: Int, attached: AtomicBoolean): Long
    @Synchronized external fun tune(handle: Long, khz: Int): Boolean
    @Synchronized external fun read(handle: Long, data: ByteArray): Int
    @Synchronized external fun close(handle: Long, connected: Boolean): Boolean
}

/** Android owns the descriptor. Native code borrows it until IF 0 has been released. */
internal class AndroidSdrBackend(private val manager: UsbManager) : SdrBackend {
    private var connection: UsbDeviceConnection? = null
    private var handle = 0L
    private var sequence = 0L

    private fun candidate(deviceId: String) = manager.deviceList.values.singleOrNull { it.isSdrCandidate() }
        ?.takeIf { it.deviceName == deviceId && manager.hasPermission(it) }

    override fun current(deviceId: String) = candidate(deviceId) != null

    override fun open(deviceId: String, frequencyKhz: Int, attached: AtomicBoolean): Boolean {
        check(connection == null)
        val device = candidate(deviceId) ?: return false
        if (!attached.get()) return false
        val opened = manager.openDevice(device) ?: return false
        try {
            val fd = opened.fileDescriptor
            if (fd < 0 || !current(deviceId) || !attached.get()) return false
            handle = SdrNative.open(fd, frequencyKhz, attached)
            if (handle == 0L) return false
            connection = opened
            sequence = 0
            return true
        } finally {
            if (connection == null) opened.close()
        }
    }

    override fun tune(frequencyKhz: Int) = SdrNative.tune(handle, frequencyKhz)

    override fun read(data: ByteArray) =
        if (SdrNative.read(handle, data) == data.size) sequence++ else -1L

    override fun close(connected: Boolean): Boolean {
        val opened = connection ?: return true
        connection = null
        try { return SdrNative.close(handle, connected) }
        finally { handle = 0; opened.close() }
    }
}
