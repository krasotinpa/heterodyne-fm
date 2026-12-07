package fm.heterodyne.sdrhu

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice

internal data class Inventory(val candidates: Int?, val details: String)

private fun Int.hex(width: Int) = toString(16).padStart(width, '0')
private fun UsbDevice.isCandidate() = vendorId == 0x0bda && productId == 0x2838

internal fun describeDevices(devices: Collection<UsbDevice>, hasPermission: (UsbDevice) -> Boolean): Inventory {
    val candidates = devices.count { it.isCandidate() }
    val details = buildString {
        append("devices=${devices.size} candidates=$candidates")
        for (device in devices.sortedBy { it.deviceName }) {
            append("\n  path=${device.deviceName} vid:pid=${device.vendorId.hex(4)}:${device.productId.hex(4)}")
            if (!device.isCandidate()) continue
            val permission = try {
                hasPermission(device).toString()
            } catch (e: SecurityException) {
                "unknown(${e.javaClass.simpleName})"
            }
            append(" permission=$permission configurations=${device.configurationCount}")
            append(" deviceClass=${device.deviceClass.hex(2)}/${device.deviceSubclass.hex(2)}/${device.deviceProtocol.hex(2)}")
            for (c in 0 until device.configurationCount) {
                val config = device.getConfiguration(c)
                append("\n    configuration=${config.id} interfaces=${config.interfaceCount}")
                for (i in 0 until config.interfaceCount) {
                    val intf = config.getInterface(i)
                    val classes = listOf(intf.interfaceClass, intf.interfaceSubclass, intf.interfaceProtocol)
                    append("\n      interface=${intf.id} alt=${intf.alternateSetting} class=")
                    append(classes.joinToString("/") { it.hex(2) })
                    append(" endpoints=${intf.endpointCount}")
                    for (e in 0 until intf.endpointCount) {
                        val ep = intf.getEndpoint(e)
                        val direction = if (ep.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT"
                        append("\n        endpoint=${ep.address.hex(2)} direction=$direction type=${ep.type}")
                        append(" maxPacket=${ep.maxPacketSize} interval=${ep.interval}")
                    }
                }
            }
        }
    }
    return Inventory(candidates, details)
}
