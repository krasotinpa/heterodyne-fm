package fm.heterodyne.app.host

import android.hardware.usb.UsbDevice
import fm.heterodyne.app.module.UsbDescription
import fm.heterodyne.app.module.UsbEndpointDescription
import fm.heterodyne.app.module.UsbInterfaceDescription

internal fun UsbDevice.description() = UsbDescription(deviceName, vendorId, productId,
    (0 until interfaceCount).map { index ->
        val item = getInterface(index)
        UsbInterfaceDescription(
            number = item.id,
            deviceClass = item.interfaceClass,
            alternate = item.alternateSetting,
            subclass = item.interfaceSubclass,
            protocol = item.interfaceProtocol,
            endpoints = (0 until item.endpointCount).map {
                val ep = item.getEndpoint(it)
                UsbEndpointDescription(ep.address, ep.type, ep.maxPacketSize)
            },
        )
    })
