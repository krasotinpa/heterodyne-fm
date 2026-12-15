package fm.heterodyne.motion

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock

internal const val SPEED = "android.car.permission.CAR_SPEED"
internal const val POWERTRAIN = "android.car.permission.CAR_POWERTRAIN"

internal fun Context.granted(name: String) = checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED

/** One instance per foreground interval. All GPS callbacks run on the recording thread. */
internal class Sources(
    private val context: Activity,
    private val observation: Observation,
    private val gpsChanged: (Sources) -> Unit,
    private val carChanged: (Sources, String) -> Unit,
) : LocationListener {
    private val gps = context.getSystemService(LocationManager::class.java)
    private var fix: Sample? = null
    private var listening = false
    private var car: Vehicle? = null
    val display get() = observation.display
    private val library = try {
        android.car.Car::class.java.name.isNotEmpty()
    } catch (_: LinkageError) {
        false
    }
    private val automotive = context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)

    override fun onLocationChanged(location: Location) {
        val speed = if (location.hasSpeed()) location.speed else null
        fix = Sample(speed?.takeIf { it.isFinite() && it >= 0 } ?: "no_speed",
            location.elapsedRealtimeNanos,
            if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond else null,
            SystemClock.elapsedRealtimeNanos())
        gpsChanged(this)
    }

    override fun onProviderDisabled(provider: String) {
        fix = null
        gpsChanged(this)
    }

    @android.annotation.SuppressLint("MissingPermission") // Check each read. A concurrent revocation is logged by safely().
    private fun satellite(): Sample {
        if (!context.granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            stopGps()
            return Sample("permission_denied")
        }
        if (gps == null) return Sample("no_service")
        if (LocationManager.GPS_PROVIDER !in gps.allProviders) return Sample("no_provider")
        if (!gps.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            fix = null
            return Sample("provider_disabled")
        }
        if (!listening) {
            gps.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, checkNotNull(Looper.myLooper()))
            listening = true
        }
        return fix ?: Sample("waiting")
    }

    fun read(): String {
        val link = safely {
            when {
                !library -> Sample("no_library")
                !automotive -> Sample("no_automotive_feature")
                else -> {
                    val current = car ?: Vehicle(context) { carChanged(this, it) }.also { car = it }
                    Sample(current.connection())
                }
            }
        }
        val vehicle = car
        val status = "displayId=${context.display?.displayId} automotive=$automotive library=$library service=${link.value}" +
            " CAR_SPEED=${context.granted(SPEED)} CAR_POWERTRAIN=${context.granted(POWERTRAIN)}" +
            " FINE=${context.granted(Manifest.permission.ACCESS_FINE_LOCATION)}" +
            " COARSE=${context.granted(Manifest.permission.ACCESS_COARSE_LOCATION)}"
        return status + "\n" + observation.read(SystemClock.elapsedRealtimeNanos(), ::satellite,
            { vehicle?.speed() ?: link }, { vehicle?.gear() ?: link },
            { vehicle?.brake() ?: link }, { vehicle?.restrictions() ?: link })
    }

    private fun stopGps() {
        fix = null
        if (listening) gps?.removeUpdates(this)
        listening = false
    }

    fun close() {
        observation.pause()
        safely { stopGps(); Sample("stopped") }
        safely { car?.close(); Sample("stopped") }
    }
}
