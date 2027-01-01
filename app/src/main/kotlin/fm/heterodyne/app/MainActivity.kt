package fm.heterodyne.app

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.core.content.IntentCompat
import fm.heterodyne.app.stations.CatalogSizeExceeded
import fm.heterodyne.app.stations.ZIP_LIMIT
import fm.heterodyne.app.stations.boundedBytes
import fm.heterodyne.ui.contract.RadioUi
import java.io.FileNotFoundException

open class MainActivity : ComponentActivity() {
    private val stations get() = application as StationsApplication
    private val drivingHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val drivingMonitor get() = stations.drivingMonitor
    private val drivingTick = object : Runnable {
        override fun run() {
            drivingMonitor.poll()
            drivingHandler.postDelayed(this, 1000)
        }
    }

    private var sharedZip: Intent? = null

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        sharedZip = intent.receiveLaunch(true) { reused ->
            stations.beforeRadioOpen(reused)
            stations.module.openApplication(reused, intent.isManualMain())
        }
    }

    override fun onResume() {
        super.onResume()
        val share = sharedZip ?: return
        sharedZip = null
        val resolver = contentResolver
        val diagnostics = stations.diagnostics
        if (!stations.radio.importCatalog { share.readSharedCatalog(resolver, it, diagnostics::catalogShareEvent) }) {
            diagnostics.catalogShareEvent("not-admitted")
            Toast.makeText(this, "Импорт ZIP сейчас недоступен. Повторите передачу позже на Стоянке.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onStart() {
        super.onStart()
        stations.radioScreenStarted()
        stations.radio.foreground(true)
        drivingMonitor.start()
        drivingHandler.post(drivingTick)
    }

    override fun onStop() {
        drivingHandler.removeCallbacks(drivingTick)
        stations.radioScreenStopped()
        if (!isChangingConfigurations) {
            stations.radio.foreground(false)
            drivingMonitor.stop()
        }
        super.onStop()
    }

    protected open val requestLocation = true

    private val locationPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ -> drivingMonitor.poll() }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        stations.diagnostics.updateProbeUiMode(newConfig.uiMode)
        stations.radio.publish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val stations = application as StationsApplication
        sharedZip = intent.receiveLaunch(savedInstanceState != null) { reused ->
            stations.beforeRadioOpen(reused)
            stations.module.openApplication(reused, savedInstanceState == null && intent.isManualMain())
        }
            ?.takeIf { savedInstanceState == null }
        stations.diagnostics.updateProbeUiMode(resources.configuration.uiMode)
        val permissionPreferences = getSharedPreferences("diagnostics", MODE_PRIVATE)
        val probePermission = fm.heterodyne.app.host.ProbePermission(
            permissionPreferences.getBoolean("probe-location-requested", false),
            { permissionPreferences.edit().putBoolean("probe-location-requested", true).apply() },
            {
                // Android 12 can ignore a FINE-only request. GPS still requires FINE if only COARSE is granted.
                locationPermission.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION))
            },
        )
        probePermission.update(requestLocation,
            checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED)
        setContent { RenderRadio(stations.radio, onToolsClosed = stations.radio::closeTools) }
    }

    @Composable
    protected open fun RenderRadio(radio: RadioUi, onToolsClosed: () -> Unit) {
        stations.RenderRadio(radio, onToolsClosed)
    }
}

internal fun Intent.isManualMain() =
    action == Intent.ACTION_MAIN && flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

// The receiver chooses whether a reused Activity is eligible for R25.
internal fun Intent.receiveLaunch(reused: Boolean, openApplication: (Boolean) -> Unit): Intent? {
    if (action == Intent.ACTION_SEND) return takeIf { flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 }
    if (action == Intent.ACTION_MAIN || !reused) openApplication(reused)
    return null
}

internal fun Intent.readSharedCatalog(
    resolver: ContentResolver,
    signal: CancellationSignal,
    report: (String) -> Unit = {},
): ByteArray {
    var failureStage = "source-rejected"
    val bytes = try {
        require(action == Intent.ACTION_SEND)
        failureStage = "read-flag-missing"
        require(flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        failureStage = "mime-rejected"
        require(type in setOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        failureStage = "source-rejected"
        val stream = IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java)
        val clip = clipData?.let {
            require(it.itemCount == 1)
            requireNotNull(it.getItemAt(0).uri)
        }
        val uri = requireNotNull(stream ?: clip)
        require(uri.scheme == ContentResolver.SCHEME_CONTENT && (clip == null || clip == uri))

        failureStage = "open-error"
        val opened = resolver.openAssetFileDescriptor(uri, "r", signal)
        failureStage = "descriptor-missing"
        val descriptor = requireNotNull(opened)
        failureStage = "stream-error"
        descriptor.use {
            it.createInputStream().use { input ->
                signal.setOnCancelListener { runCatching { input.close() } }
                try {
                    signal.throwIfCanceled()
                    input.boundedBytes(ZIP_LIMIT)
                } finally { signal.setOnCancelListener(null) }
            }
        }
    } catch (failure: Exception) {
        // Never journal the intent, URI, MIME value, exception message or archive bytes.
        report(when {
            signal.isCanceled || failure is OperationCanceledException -> "cancelled"
            failure is CatalogSizeExceeded -> "too-large"
            failure is SecurityException -> "access-denied"
            failureStage == "open-error" && failure is FileNotFoundException -> "open-unavailable"
            else -> failureStage
        })
        throw failure
    }
    report("read-ok")
    return bytes
}
