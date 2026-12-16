package fm.heterodyne.motion

import android.car.Car
import android.car.VehiclePropertyIds
import android.car.drivingstate.CarUxRestrictionsManager
import android.car.hardware.CarPropertyValue
import android.car.hardware.property.CarPropertyManager
import android.content.Context
import android.os.SystemClock

/** Loaded only if the optional android.car library exists. No cached property values. */
internal class Vehicle(context: Context, onState: (String) -> Unit) {
    @Volatile private var state = "connecting"
    private val car = Car.createCar(context, null, Car.CAR_WAIT_TIMEOUT_DO_NOT_WAIT) { _, ready ->
        state = if (ready) "connected" else "disconnected"
        onState("CAR_SERVICE state=$state receivedNs=${SystemClock.elapsedRealtimeNanos()}")
    }

    fun connection() = if (state == "connected" && !car.isConnected) "disconnected" else state
    fun close() = car.disconnect()

    fun speed() = property<Float>(VehiclePropertyIds.PERF_VEHICLE_SPEED)
    fun gear() = property<Int>(VehiclePropertyIds.GEAR_SELECTION)
    fun brake() = property<Boolean>(VehiclePropertyIds.PARKING_BRAKE_ON)

    @Suppress("DEPRECATION") // getStatus is the public API on Android 11.
    private inline fun <reified T : Any> property(id: Int): Sample {
        val link = connection()
        if (link != "connected") return Sample(link)
        val manager = car.getCarManager(Car.PROPERTY_SERVICE) as? CarPropertyManager
            ?: return Sample("no_property_service")
        val item = manager.getProperty<Any>(id, 0) ?: return Sample("no_data")
        val received = SystemClock.elapsedRealtimeNanos()
        val value = when (item.status) {
            CarPropertyValue.STATUS_AVAILABLE -> when (val raw = item.value) {
                is T -> raw
                else -> "invalid_value"
            }
            CarPropertyValue.STATUS_UNAVAILABLE -> "unavailable"
            CarPropertyValue.STATUS_ERROR -> "status_error"
            else -> "unknown_status"
        }
        return Sample(value, item.timestamp, receivedNs = received)
    }

    fun restrictions(): Sample {
        val link = connection()
        if (link != "connected") return Sample(link)
        val ux = car.getCarManager(Car.CAR_UX_RESTRICTION_SERVICE) as? CarUxRestrictionsManager
            ?: return Sample("no_ux_service")
        val value = ux.currentCarUxRestrictions ?: return Sample("no_data")
        return Sample(value.isRequiresDistractionOptimization, receivedNs = SystemClock.elapsedRealtimeNanos(),
            restrictions = value.activeRestrictions)
    }
}
