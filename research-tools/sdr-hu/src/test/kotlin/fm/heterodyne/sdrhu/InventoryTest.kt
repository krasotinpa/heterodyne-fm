package fm.heterodyne.sdrhu

import android.hardware.usb.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers.setField
import org.junit.Assert.*
import org.junit.Test

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class InventoryTest {
    @Test fun emptyUsbListIsAnObservation() {
        val observation = describeDevices(emptyList()) { false }
        assertEquals(0, observation.candidates)
        assertTrue(observation.details.contains("devices=0 candidates=0"))
    }

    @Test fun matchingDevicesKeepTheirSeparateConfigurationsInterfacesAndEndpoints() {
        val ep = Shadow.newInstanceOf(UsbEndpoint::class.java).apply {
            setField(this, "mAddress", 0x81)
            setField(this, "mAttributes", 2)
            setField(this, "mMaxPacketSize", 512)
        }
        fun intf(id: Int, vararg endpoints: UsbEndpoint) = Shadow.newInstanceOf(UsbInterface::class.java).apply {
            setField(this, "mId", id)
            setField(this, "mClass", 255)
            setField(this, "mSubclass", 255)
            setField(this, "mProtocol", 255)
            setField(this, "mEndpoints", endpoints)
        }
        val config = Shadow.newInstanceOf(UsbConfiguration::class.java).apply {
            setField(this, "mId", 1)
            setField(this, "mInterfaces", arrayOf(intf(0, ep), intf(1)))
        }
        fun candidate(path: String) = Shadow.newInstanceOf(UsbDevice::class.java).apply {
            setField(this, "mVendorId", 0x0bda)
            setField(this, "mProductId", 0x2838)
            setField(this, "mName", path)
            setField(this, "mConfigurations", arrayOf(config))
        }
        val a = candidate("/dev/bus/usb/001/001")
        val b = candidate("/dev/bus/usb/001/002")
        val inventory = describeDevices(listOf(b, a)) { it == a }
        assertEquals(2, inventory.candidates)
        for (line in listOf("devices=2 candidates=2", "vid:pid=0bda:2838", "permission=true", "permission=false",
            "configuration=1", "interface=0 alt=0 class=ff/ff/ff endpoints=1",
            "endpoint=81 direction=IN type=2 maxPacket=512", "interface=1 alt=0 class=ff/ff/ff endpoints=0")) {
            assertTrue(line, inventory.details.contains(line))
        }
        assertEquals(inventory, describeDevices(listOf(a, b)) { it == a })
        val restricted = describeDevices(listOf(a)) { throw SecurityException() }
        assertEquals(1, restricted.candidates)
        assertTrue(restricted.details.contains("permission=unknown(SecurityException)"))
        assertTrue(restricted.details.contains("endpoint=81"))
    }
}
