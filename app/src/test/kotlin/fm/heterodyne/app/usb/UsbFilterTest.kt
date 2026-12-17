package fm.heterodyne.app.usb

import android.app.Application
import android.content.Intent
import android.hardware.usb.UsbManager
import android.net.Uri
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 35], application = Application::class)
class UsbFilterTest {
    @Test fun permissionWithDataAndUsbBroadcastsWithoutDataReachTheSameReceiver() {
        val app = RuntimeEnvironment.getApplication()
        val worker = moduleWorker()
        val adapter = AndroidUsbAdapter(app, { _, _, _ -> }, {}, {}, {}, worker = worker)
        val permission = Intent("${app.packageName}.USB_PERMISSION").setPackage(app.packageName)
            .setData(Uri.parse("heterodyne-usb://session/0/1"))
        fun matching(intent: Intent) = shadowOf(app).registeredReceivers.filter {
            it.intentFilter.match(app.contentResolver, intent, false, "test") >= 0
        }.map { it.broadcastReceiver }
        adapter.start()
        try {
            val callback = matching(permission)
            assertEquals(1, callback.size)
            assertEquals(callback, matching(Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED)))
            assertEquals(callback, matching(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED)))
            assertTrue(matching(Intent(permission.action)).isEmpty())
        } finally {
            adapter.close()
            assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS))
        }
        assertTrue(matching(permission).isEmpty())
    }
}
