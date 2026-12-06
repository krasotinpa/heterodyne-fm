package fm.heterodyne.bench

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build

internal fun isBenchEnvironment() = Build.VERSION.SDK_INT == 30 &&
    Build.SUPPORTED_ABIS.firstOrNull() == "x86_64" && Build.HARDWARE in setOf("ranchu", "goldfish")

internal fun UsbManager.family() = deviceList.values.filter { it.vendorId == 0x0bda && it.productId == 0x2838 }

internal fun UsbDevice.matchesMap(): Boolean {
    if (configurationCount != 1) return false
    val config = getConfiguration(0)
    if (config.id != 1 || config.interfaceCount != 2) return false
    val interfaces = (0 until config.interfaceCount).map(config::getInterface)
    if (interfaces.any {
            it.alternateSetting != 0 || it.interfaceClass != 0xff ||
                it.interfaceSubclass != 0xff || it.interfaceProtocol != 0xff
        }) return false
    val input = interfaces.singleOrNull { it.id == 0 } ?: return false
    val unused = interfaces.singleOrNull { it.id == 1 } ?: return false
    if (input.endpointCount != 1 || unused.endpointCount != 0) return false
    val endpoint = input.getEndpoint(0)
    return endpoint.address == 0x81 && endpoint.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
        endpoint.maxPacketSize == 512
}

internal interface InterfaceAccess {
    fun claim(fd: Int): Int
    fun release(fd: Int): Int
}

internal object InterfaceZero : InterfaceAccess {
    init { System.loadLibrary("sdrbench") }
    external override fun claim(fd: Int): Int
    external override fun release(fd: Int): Int
}

// Production binds these calls to one UsbDeviceConnection. The on-device
// experiment substitutes only the system calls and supplies an Android pipe fd.
internal class AndroidPort(
    private val fd: Int,
    private val transfer: (Int, Int, Int, Int, ByteArray, Int, Int) -> Int,
    private val interfaces: InterfaceAccess,
    private val closeConnection: () -> Unit,
) : BenchPort {
    constructor(connection: UsbDeviceConnection, interfaces: InterfaceAccess) :
        this(connection.fileDescriptor, connection::controlTransfer, interfaces, connection::close)

    init { require(fd >= 0) }

    override fun control(type: Int, request: Int, value: Int, index: Int, data: ByteArray, timeoutMs: Int) =
        transfer(type, request, value, index, data, data.size, timeoutMs)

    override fun claimZero() = interfaces.claim(fd)
    override fun releaseZero() = interfaces.release(fd)
    override fun close() = closeConnection()
}

internal fun UsbManager.openBench(device: UsbDevice, interfaces: InterfaceAccess = InterfaceZero): BenchPort? {
    val link = openDevice(device) ?: return null
    return try {
        AndroidPort(link, interfaces)
    } catch (e: Exception) {
        link.close()
        throw e
    }
}
