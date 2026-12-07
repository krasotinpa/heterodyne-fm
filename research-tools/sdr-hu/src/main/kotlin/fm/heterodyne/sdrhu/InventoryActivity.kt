package fm.heterodyne.sdrhu

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class InventoryActivity : Activity() {
    // One writer per process, including when Android replaces the Activity.
    private companion object {
        val worker = Executors.newSingleThreadScheduledExecutor()
        const val SAVE_COPY = 1
    }
    private val journal by lazy { ProbeJournal(applicationContext) }
    private var polling: ScheduledFuture<*>? = null
    private var previous: Inventory? = null // worker thread only

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.inventory)
        findViewById<Button>(R.id.plugged).setOnClickListener {
            worker.execute { observe("OWNER_PLUGGED", R.string.plug_marked) }
        }
        findViewById<Button>(R.id.unplugged).setOnClickListener {
            polling?.cancel(false)
            worker.execute { observe("OWNER_UNPLUGGED", R.string.unplug_marked) }
        }
        findViewById<Button>(R.id.copy_log).setOnClickListener {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/plain"
                putExtra(Intent.EXTRA_TITLE, "SDR6-GU-copy.txt")
            }
            try {
                startActivityForResult(intent, SAVE_COPY)
            } catch (_: ActivityNotFoundException) {
                toast(getString(R.string.picker_missing))
            }
        }
    }

    override fun onStart() {
        super.onStart()
        worker.execute {
            val feature = packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
            val build = "version=${BuildConfig.VERSION_NAME} package=$packageName androidApi=${Build.VERSION.SDK_INT}" +
                " manufacturer=${Build.MANUFACTURER} model=${Build.MODEL} build=${Build.DISPLAY}" +
                " abis=${Build.SUPPORTED_ABIS.joinToString(",")} usbHostFeature=$feature"
            observe("START $build", R.string.started)
        }
        polling = worker.scheduleWithFixedDelay({ observe(null, R.string.changed) }, 1, 1, TimeUnit.SECONDS)
    }

    override fun onStop() {
        polling?.cancel(false)
        worker.execute {
            try {
                journal.append("OBSERVATION_PAUSED")
            } catch (e: Exception) {
                showFileStatus(getString(R.string.not_recorded, e.message))
            }
        }
        super.onStop()
    }

    private fun observe(mark: String?, label: Int) {
        val inventory = try {
            val usb = getSystemService(UsbManager::class.java) ?: error("UsbManager unavailable")
            describeDevices(usb.deviceList.values, usb::hasPermission)
        } catch (e: RuntimeException) {
            Inventory(null, "inventory_error=${e.javaClass.simpleName}: ${e.message}")
        }
        if (mark == null && inventory == previous) return
        val written = record("${mark ?: "USB_CHANGED"}\n${inventory.details}", final = mark == "OWNER_UNPLUGGED")
        if (written) previous = inventory
        val result = if (written) label else R.string.mark_failed
        val text = if (inventory.candidates == null) {
            getString(R.string.usb_error, inventory.details, getString(result))
        } else getString(R.string.status, inventory.candidates.toString(), getString(result))
        runOnUiThread { findViewById<TextView>(R.id.status).text = text }
    }

    private fun record(event: String, final: Boolean): Boolean {
        try {
            journal.append(event)
        } catch (e: Exception) {
            showFileStatus(getString(R.string.not_recorded, e.message))
            return false
        }
        val text = try {
            getString(R.string.saved, journal.publish(final))
        } catch (e: Exception) {
            getString(R.string.local_only, e.message)
        }
        showFileStatus(text)
        return true
    }

    private fun showFileStatus(text: String) {
        runOnUiThread { findViewById<TextView>(R.id.file_status).text = text }
    }

    @Deprecated("Uses the platform document picker on Android 11")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != SAVE_COPY || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        worker.execute {
            val message = try {
                val stream = contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Файл не открыт")
                stream.use(journal::copyTo)
                getString(R.string.copy_saved)
            } catch (e: Exception) {
                getString(R.string.copy_error, e.message)
            }
            runOnUiThread { toast(message) }
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}
