package fm.heterodyne.app.usb

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.hardware.usb.UsbConfiguration
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Looper
import fm.heterodyne.app.module.ConnectionState
import fm.heterodyne.app.receiver.ReceiverProfiles
import fm.heterodyne.app.sdr.SdrProfile
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowUsbManager
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [SdrUsbPermissionTest.Usb::class])
class SdrUsbPermissionTest {
    @Implements(UsbManager::class)
    class Usb : ShadowUsbManager() {
        val requests = mutableListOf<Pair<UsbDevice, PendingIntent>>()
        var beforeListRead: (() -> Unit)? = null
        @Implementation override fun getDeviceList(): HashMap<String, UsbDevice> {
            beforeListRead?.invoke()
            return super.getDeviceList()
        }
        @Implementation fun requestPermission(device: UsbDevice, reply: PendingIntent) { requests += device to reply }
        @Implementation override fun openDevice(device: UsbDevice): UsbDeviceConnection = throw AssertionError("Discovery opened USB")
    }

    @Test fun onlyAUniqueFullMatchCanRequestPermissionAndNoDeviceIsOpened() = withUsb {
        val partial = device("partial", packetSize = 64)
        val matching = device("first")
        val second = device("second")
        usb.addOrUpdateUsbDevice(partial, false)
        scan()
        assertTrue(usb.requests.isEmpty())
        usb.addOrUpdateUsbDevice(matching, false)
        usb.addOrUpdateUsbDevice(second, false)
        scan()
        assertTrue(usb.requests.isEmpty())
        detach(second)
        assertEquals(matching, usb.requests.single().first)
        reply(granted = true)
        assertEquals(ConnectionState.Observing, observed)
    }

    @Test fun denialWaitsForExplicitRetryAndOldReplyCannotGrantANewSession() = withUsb {
        val matching = device("same-address")
        usb.addOrUpdateUsbDevice(matching, false)
        scan()
        val denied = usb.requests.single().second
        reply(granted = false)
        assertEquals(ConnectionState.Disconnected, observed)
        repeat(3) { scan() }
        assertEquals(1, usb.requests.size)
        adapter.retry()
        settle()
        assertEquals(2, usb.requests.size)
        val beforeReconnect = usb.requests.last().second
        detach(matching)
        usb.addOrUpdateUsbDevice(matching, false)
        scan()
        assertEquals(3, usb.requests.size)
        usb.addOrUpdateUsbDevice(matching, true)
        denied.send(); beforeReconnect.send(); settle()
        assertEquals(ConnectionState.PermissionPending, observed)
        reply(granted = true)
        assertEquals(ConnectionState.Observing, observed)
    }

    @Test fun aSecondMatchInvalidatesPendingPermissionAndAnExistingConnection() = withUsb {
        val first = device("first")
        val second = device("second")
        usb.addOrUpdateUsbDevice(first, false)
        scan()
        usb.addOrUpdateUsbDevice(second, false)
        reply(granted = true)
        assertEquals(ConnectionState.Disconnected, observed)
        assertEquals(1, usb.requests.size)
        detach(second)
        assertEquals(ConnectionState.Observing, observed)
        usb.addOrUpdateUsbDevice(second, true)
        scan()
        assertEquals(ConnectionState.Disconnected, observed)
        assertEquals(1, usb.requests.size)
    }

    @Test fun aDeniedRequestIsNotRepeatedAfterAnAmbiguousInventoryBecomesUnique() = withUsb {
        val first = device("first")
        val second = device("second")
        usb.addOrUpdateUsbDevice(first, false)
        scan()
        usb.addOrUpdateUsbDevice(second, false)
        reply(granted = false)
        assertEquals(ConnectionState.Disconnected, observed)
        detach(second)
        assertEquals(1, usb.requests.size)
        adapter.retry()
        settle()
        assertEquals(2, usb.requests.size)
    }

    @Test fun retryingModuleDoesNotRetryForTheSameDeniedSdr() = withUsb(includeModule = true) {
        val first = device("first")
        usb.addOrUpdateUsbDevice(first, false)
        scan()
        reply(granted = false)
        adapter.selectReceiver(fm.heterodyne.app.receiver.ReceiverKind.Module, { true }) { true }
        settle()
        adapter.retry()
        settle()
        adapter.selectReceiver(SdrProfile.kind, { true }) { true }
        settle()
        assertEquals(1, usb.requests.size)
        adapter.retry()
        settle()
        assertEquals(2, usb.requests.size)
    }

    @Test fun retryWhileAmbiguousDoesNotAllowANewRequestAfterItBecomesUnique() = withUsb {
        val first = device("first")
        val second = device("second")
        usb.addOrUpdateUsbDevice(first, false)
        scan()
        reply(granted = false)
        usb.addOrUpdateUsbDevice(second, false)
        scan()
        adapter.retry()
        settle()
        assertEquals(1, usb.requests.size)
        detach(second)
        assertEquals(1, usb.requests.size)
        adapter.retry()
        settle()
        assertEquals(2, usb.requests.size)
    }

    @Test fun permissionAdmissionRechecksInventoryAfterDiscovery() = withUsb {
        val matching = device("first")
        val second = device("second")
        usb.addOrUpdateUsbDevice(matching, false)
        var reads = 0
        usb.beforeListRead = {
            if (++reads == 2) usb.addOrUpdateUsbDevice(second, false)
        }
        scan()
        assertTrue(usb.requests.isEmpty())
        assertEquals(ConnectionState.Disconnected, observed)
        detach(second)
        assertEquals(matching, usb.requests.single().first)
    }

    @Test fun existingPermissionAllowsColdDiscoveryWithoutRequestOrAutostart() =
        withUsb(initiallyPermitted = device("first")) {
            assertEquals(ConnectionState.Observing, observed)
            assertTrue(usb.requests.isEmpty())
        }

    private fun withUsb(initiallyPermitted: UsbDevice? = null, includeModule: Boolean = false, run: Harness.() -> Unit) =
        Harness(initiallyPermitted, includeModule).run {
            try { run() } finally { adapter.close(); settle() }
        }

    private class Harness(initiallyPermitted: UsbDevice?, includeModule: Boolean) {
        val context = RuntimeEnvironment.getApplication()
        val usb: Usb = Shadow.extract(context.getSystemService(UsbManager::class.java))
        var observed: ConnectionState? = null
        private val worker = object : ScheduledThreadPoolExecutor(1) {
            val tasks = ArrayDeque<Runnable>()
            lateinit var tick: Runnable
            override fun execute(command: Runnable) { tasks.add(command) }
            override fun scheduleWithFixedDelay(task: Runnable, initial: Long, delay: Long, unit: TimeUnit) =
                super.scheduleWithFixedDelay(task, 1, 1, TimeUnit.DAYS).also { tick = task }
        }
        val adapter = AndroidUsbAdapter(context, stationChanged = { _, _, _ -> error("Discovery tuned the radio") },
            observed = { observed = it.connection }, audioChanged = {}, focusChanged = {},
            autostartPlayback = { error("Discovery started playback") },
            profiles = if (includeModule) ReceiverProfiles.Module.withProfile(SdrProfile) else ReceiverProfiles(listOf(SdrProfile)),
            worker = worker)
        init {
            if (initiallyPermitted != null) usb.addOrUpdateUsbDevice(initiallyPermitted, true)
            adapter.start()
            settle()
        }

        fun settle() {
            repeat(2) {
                shadowOf(Looper.getMainLooper()).idle()
                while (worker.tasks.isNotEmpty()) worker.tasks.removeFirst().run()
            }
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun scan() {
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
            worker.tick.run()
            settle()
        }

        fun detach(device: UsbDevice) {
            usb.removeUsbDevice(device)
            context.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
            settle()
        }

        fun reply(granted: Boolean) {
            val (device, reply) = usb.requests.last()
            usb.addOrUpdateUsbDevice(device, granted)
            reply.send()
            settle()
        }
    }

    private fun device(name: String, packetSize: Int = 512): UsbDevice {
        val data = ReflectionHelpers.newInstance(UsbInterface::class.java).apply {
            ReflectionHelpers.setField(this, "mClass", 255)
            ReflectionHelpers.setField(this, "mSubclass", 255)
            ReflectionHelpers.setField(this, "mProtocol", 255)
            val endpoint = ReflectionHelpers.newInstance(UsbEndpoint::class.java).apply {
                ReflectionHelpers.setField(this, "mAddress", 0x81)
                ReflectionHelpers.setField(this, "mAttributes", 2)
                ReflectionHelpers.setField(this, "mMaxPacketSize", packetSize)
            }
            ReflectionHelpers.setField(this, "mEndpoints", arrayOf(endpoint))
        }
        val control = ReflectionHelpers.newInstance(UsbInterface::class.java).apply {
            ReflectionHelpers.setField(this, "mId", 1)
            ReflectionHelpers.setField(this, "mClass", 255)
            ReflectionHelpers.setField(this, "mSubclass", 255)
            ReflectionHelpers.setField(this, "mProtocol", 255)
            ReflectionHelpers.setField(this, "mEndpoints", emptyArray<UsbEndpoint>())
        }
        val config = ReflectionHelpers.newInstance(UsbConfiguration::class.java).apply {
            ReflectionHelpers.setField(this, "mId", 1)
            ReflectionHelpers.setField(this, "mInterfaces", arrayOf(data, control))
        }
        return ReflectionHelpers.newInstance(UsbDevice::class.java).apply {
            ReflectionHelpers.setField(this, "mName", name)
            ReflectionHelpers.setField(this, "mVendorId", 0x0bda)
            ReflectionHelpers.setField(this, "mProductId", 0x2838)
            ReflectionHelpers.setField(this, "mManufacturerName", "Realtek")
            ReflectionHelpers.setField(this, "mProductName", "RTL2838UHIDIR")
            ReflectionHelpers.setField(this, "mConfigurations", arrayOf(config))
        }
    }
}
