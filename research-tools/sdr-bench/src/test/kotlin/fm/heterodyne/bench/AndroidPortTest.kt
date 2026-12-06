package fm.heterodyne.bench

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbConfiguration
import org.robolectric.util.ReflectionHelpers
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], shadows = [AndroidPortTest.Manager::class, AndroidPortTest.Connection::class])
class AndroidPortTest {
    @Implements(UsbManager::class)
    class Manager {
        lateinit var device: UsbDevice
        lateinit var link: UsbDeviceConnection
        var opened = 0
        companion object {
            val visible = HashMap<String, UsbDevice>()
            var permissionRequests = 0
            var openRequests = 0
        }

        @Implementation fun getDeviceList() = HashMap(visible)
        @Implementation fun hasPermission(device: UsbDevice) = false
        @Implementation fun requestPermission(device: UsbDevice, result: android.app.PendingIntent) {
            permissionRequests++
            throw SecurityException("synthetic denial")
        }
        @Implementation fun openDevice(target: UsbDevice): UsbDeviceConnection {
            openRequests++
            assertSame(device, target)
            opened++
            return link
        }
    }

    @Implements(UsbDeviceConnection::class)
    class Connection {
        var fd = 143
        var closed = 0
        var failAt = 0
        var shortReply = false
        val packets = mutableListOf<String>()
        @Implementation fun getFileDescriptor() = fd
        @Implementation fun close() { closed++ }
        @Implementation fun controlTransfer(type: Int, request: Int, value: Int, index: Int,
                                           bytes: ByteArray, length: Int, timeout: Int): Int {
            assertEquals(length, bytes.size)
            packets += "%02x %02x %04x %04x %s %d".format(type, request, value, index,
                bytes.joinToString("") { "%02x".format(it) }, timeout)
            if (type == 0x80) bytes[0] = 1
            if (packets.size == failAt) return if (shortReply) length - 1 else -1
            return length
        }
    }

    private fun candidate(): UsbDevice {
        val ep = Shadow.newInstanceOf(UsbEndpoint::class.java).apply {
            ReflectionHelpers.setField(this, "mAddress", 0x81)
            ReflectionHelpers.setField(this, "mAttributes", 2)
            ReflectionHelpers.setField(this, "mMaxPacketSize", 512)
        }
        fun intf(number: Int, vararg endpoints: UsbEndpoint) = Shadow.newInstanceOf(UsbInterface::class.java).apply {
            ReflectionHelpers.setField(this, "mId", number)
            ReflectionHelpers.setField(this, "mClass", 255)
            ReflectionHelpers.setField(this, "mSubclass", 255)
            ReflectionHelpers.setField(this, "mProtocol", 255)
            ReflectionHelpers.setField(this, "mEndpoints", endpoints)
        }
        val unused = intf(1)
        val cfg = Shadow.newInstanceOf(UsbConfiguration::class.java).apply {
            ReflectionHelpers.setField(this, "mId", 1)
            ReflectionHelpers.setField(this, "mInterfaces", arrayOf(unused, intf(0, ep)))
        }
        return Shadow.newInstanceOf(UsbDevice::class.java).apply {
            ReflectionHelpers.setField(this, "mName", "bench-device")
            ReflectionHelpers.setField(this, "mVendorId", 0x0bda)
            ReflectionHelpers.setField(this, "mProductId", 0x2838)
            ReflectionHelpers.setField(this, "mConfigurations", arrayOf(cfg))
        }
    }

    @Test fun permissionExceptionPersistsTheReasonBeforeAnyOpen() {
        org.robolectric.shadows.ShadowBuild.setHardware("ranchu")
        org.robolectric.shadows.ShadowBuild.setSupportedAbis(arrayOf("x86_64"))
        Manager.visible.clear()
        Manager.openRequests = 0
        Manager.permissionRequests = 0
        val controller = org.robolectric.Robolectric.buildActivity(BenchActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.findViewById<android.widget.Button>(R.id.arm).performClick()
            Manager.visible["bench-device"] = candidate()
            activity.findViewById<android.widget.Button>(R.id.select).performClick()
            assertEquals(1, Manager.permissionRequests)
            assertEquals(0, Manager.openRequests)
            val text = checkNotNull(BenchJournal.latest(activity.filesDir)).readText()
            assertTrue(text, text.contains("BLOCKED") && text.contains("SecurityException"))
            assertFalse(activity.findViewById<android.widget.Button>(R.id.run).isEnabled)
        } finally {
            Manager.visible.clear()
            controller.pause().stop().destroy()
        }
    }

    @Test fun checksBothInterfacesAndExactBulkInputBeforeSelection() {
        val target = candidate()
        val cfg = target.getConfiguration(0)
        val unused = cfg.getInterface(0)
        val ep = cfg.getInterface(1).getEndpoint(0)
        assertTrue(target.matchesMap())
        ReflectionHelpers.setField(ep, "mMaxPacketSize", 64)
        assertFalse(target.matchesMap())
        ReflectionHelpers.setField(ep, "mMaxPacketSize", 512)
        ReflectionHelpers.setField(unused, "mEndpoints", arrayOf(ep))
        assertFalse(target.matchesMap())
    }

    @Test fun androidDescriptorPathPassesOnlyTheApprovedPrefixAndAlwaysCloses() {
        val expected = listOf("80 08 0000 0000 00 1000", "40 00 2000 0110 09 300",
            "40 00 2158 0110 0002 300", "40 00 2148 0110 1002 300", "40 00 300b 0210 22 300",
            "40 00 3000 0210 e8 300", "40 00 3000 0210 20 300")
        val device = Shadow.newInstanceOf(UsbDevice::class.java)
        for (failAt in 0..7) for (short in listOf(false, true)) {
            val manager = Shadow.newInstanceOf(UsbManager::class.java)
            val conn = Shadow.newInstanceOf(UsbDeviceConnection::class.java)
            val appManager = Shadow.extract<Manager>(manager).apply { this.device = device; link = conn }
            val driver = Shadow.extract<Connection>(conn).apply { this.failAt = failAt; shortReply = short }
            val hostCalls = mutableListOf<String>()
            val host = object : InterfaceAccess {
                override fun claim(fd: Int): Int { hostCalls += "claim $fd"; return 0 }
                override fun release(fd: Int): Int { hostCalls += "release $fd"; return 0 }
            }
            assertEquals(failAt == 0, runBench(BenchTicket("test"), { manager.openBench(device, host) }, { true }, {}))
            assertEquals(if (failAt == 0) expected else expected.take(failAt), driver.packets)
            assertEquals(if (failAt == 1) emptyList() else listOf("claim 143", "release 143"), hostCalls)
            assertEquals(1, appManager.opened)
            assertEquals(1, driver.closed)
        }
    }
}
