package fm.heterodyne.motion

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView

class MotionActivity : Activity() {
    private companion object {
        const val ACCESS = 1
        const val COPY = 2
        val worker = Handler(HandlerThread("motion-journal").apply { start() }.looper)
    }

    private val status by lazy { findViewById<TextView>(R.id.status) }
    private val copy by lazy { findViewById<Button>(R.id.copy) }

    // Only the worker accesses the recording and sources.
    private val log by lazy { SessionLog(filesDir) }
    private val observation by lazy { Observation(log.recovered) }
    private var sources: Sources? = null
    private var ended = false
    private var failed = false
    private val tick = object : Runnable {
        override fun run() {
            if (sources == null) return
            observe("SAMPLE")
            worker.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.motion)
        findViewById<TextView>(R.id.title).text = getString(R.string.heading, BuildConfig.VERSION_NAME)
        findViewById<Button>(R.id.access).setOnClickListener {
            val permissions = mutableListOf<String>()
            if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                permissions += Manifest.permission.ACCESS_COARSE_LOCATION
                permissions += Manifest.permission.ACCESS_FINE_LOCATION
            }
            if (!granted(SPEED) && packageManager.hasSystemFeature("android.hardware.type.automotive"))
                permissions += SPEED
            if (permissions.isEmpty()) status.setText(R.string.permissions)
            else requestPermissions(permissions.toTypedArray(), ACCESS)
        }
        findViewById<Button>(R.id.park).setOnClickListener {
            worker.post {
                if (observe("OWNER_P")) runOnUiThread { status.setText(R.string.marked) }
            }
        }
        findViewById<Button>(R.id.done).setOnClickListener {
            showSaving()
            worker.post {
                stop()
                ended = true
                record("END")
                export(null)
            }
        }
        copy.setOnClickListener {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/plain"
                putExtra(Intent.EXTRA_TITLE, "Motion-copy.txt")
            }
            try { startActivityForResult(intent, COPY) }
            catch (_: RuntimeException) { status.setText(R.string.no_picker) }
        }
        worker.post {
            if (log.finished) {
                ended = true
                runOnUiThread { showSaving() }
                export(null)
                return@post
            }
            val event = if (log.recovered) "RECOVER" else "START"
            record("$event package=$packageName version=${BuildConfig.VERSION_NAME} api=${android.os.Build.VERSION.SDK_INT}")
        }
    }

    override fun onResume() {
        super.onResume()
        worker.post {
            if (!ended && sources == null) {
                sources = Sources(this, observation,
                    gpsChanged = { if (sources === it) observe("GPS_CHANGED") },
                    carChanged = { owner, event -> worker.post { if (sources === owner) record(event) } })
                val message = if (log.recovered) R.string.resumed else R.string.recording
                if (record("RESUME")) runOnUiThread { status.setText(message) }
                tick.run()
            }
        }
    }

    override fun onPause() {
        worker.post {
            if (!ended) {
                stop()
                record("PAUSE")
            }
        }
        super.onPause()
    }

    private fun stop() {
        worker.removeCallbacks(tick)
        val current = sources
        sources = null
        current?.close()
    }

    private fun record(event: String): Boolean = try {
        log.append(SystemClock.elapsedRealtimeNanos(), event)
        !failed
    } catch (_: Exception) {
        failed = true
        runOnUiThread { status.setText(R.string.write_failed) }
        false
    }

    private fun observe(event: String): Boolean {
        val current = sources ?: return false
        val snapshot = current.read()
        val display = current.display
        runOnUiThread { findViewById<TextView>(R.id.values).text = display }
        return record("$event ${snapshot.replace('\n', ' ')}")
    }

    private fun showSaving() {
        for (id in listOf(R.id.access, R.id.park, R.id.done)) findViewById<Button>(id).isEnabled = false
        status.setText(R.string.saving)
    }

    private fun export(target: Uri?) {
        try {
            var path = getString(R.string.selected)
            val bytes = log.export { file ->
                if (target == null) path = contentResolver.publish(file, log.name)
                else contentResolver.writeCopy(file, target)
            }
            val result = getString(R.string.saved, bytes, path)
            runOnUiThread {
                status.text = if (failed) getString(R.string.write_failed) + "\n" + result else result
                copy.visibility = View.GONE
            }
        } catch (_: Exception) {
            runOnUiThread {
                status.setText(R.string.export_failed)
                copy.visibility = View.VISIBLE
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == COPY && resultCode == RESULT_OK) data?.data?.let { worker.post { export(it) } }
    }
}
