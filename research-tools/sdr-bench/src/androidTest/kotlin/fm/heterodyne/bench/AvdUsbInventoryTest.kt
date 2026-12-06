package fm.heterodyne.bench

import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** Reads the framework's list as the application UID on the software-only AVD. */
@RunWith(AndroidJUnit4::class)
class AvdUsbInventoryTest {
    @Test fun listUsbDevices() {
        assertTrue(isBenchEnvironment())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val ids = context.getSystemService(UsbManager::class.java).deviceList.values
            .map { "%04x:%04x".format(Locale.ROOT, it.vendorId, it.productId) }.sorted()
        val actual = ids.joinToString(",")
        instrumentation.sendStatus(0, Bundle().apply {
            putInt("appUid", Process.myUid())
            putBoolean("usbHostFeature", context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST))
            putInt("usbCount", ids.size)
            putString("usbIds", actual)
        })
        assertEquals(InstrumentationRegistry.getArguments().getString("expectedUsbIds", ""), actual)
    }
}
