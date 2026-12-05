package com.safestitch.navigator

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect

fun Context.permitted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
fun Context.canLocate() = permitted(Manifest.permission.ACCESS_FINE_LOCATION) || permitted(Manifest.permission.ACCESS_COARSE_LOCATION)
fun Context.canCountSteps() = Build.VERSION.SDK_INT < 29 || permitted(Manifest.permission.ACTIVITY_RECOGNITION)

data class PhoneFix(val coordinates: Coordinates, val accuracy: Float, val elapsedMillis: Long) {
    fun fresh(now: Long) = now - elapsedMillis in 0L..30000L
}

@SuppressLint("MissingPermission")
@Composable
fun DeviceLocation(active: Boolean, onFix: (PhoneFix?) -> Unit, onStatus: (String) -> Unit) {
    val context = LocalContext.current
    val fixChanged = rememberUpdatedState(onFix)
    val statusChanged = rememberUpdatedState(onStatus)
    LifecycleResumeEffect(active) {
        val manager = context.getSystemService(LocationManager::class.java)
        val requested = mutableListOf<String>()
        var latest: PhoneFix? = null
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!location.hasAccuracy() || !location.accuracy.isFinite() || location.accuracy < 0) return
                val candidate = PhoneFix(Coordinates(location.latitude, location.longitude), location.accuracy, location.elapsedRealtimeNanos / 1000000)
                val old = latest
                if (!candidate.fresh(SystemClock.elapsedRealtime()) || (old != null && candidate.elapsedMillis < old.elapsedMillis)) return
                if (old != null && candidate.elapsedMillis - old.elapsedMillis < 8000 && candidate.accuracy > old.accuracy * 2) return
                latest = candidate
                fixChanged.value(candidate)
                statusChanged.value("Receiving phone location")
            }
            override fun onProviderEnabled(provider: String) { statusChanged.value("Waiting for a fresh location") }
            override fun onProviderDisabled(provider: String) {
                if (requested.none { manager.isProviderEnabled(it) }) {
                    latest = null
                    fixChanged.value(null)
                    statusChanged.value("Turn on device Location to receive updates")
                }
            }
            @Deprecated("Unused on current Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        if (active && context.canLocate()) {
            val available = manager.allProviders
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            for (p in providers) {
                if (p !in available || (p == LocationManager.GPS_PROVIDER && !context.permitted(Manifest.permission.ACCESS_FINE_LOCATION))) continue
                try {
                    manager.requestLocationUpdates(p, 1500L, 0f, listener, Looper.getMainLooper())
                    requested.add(p)
                } catch (_: SecurityException) { /* Permission can change while resuming. */ }
                catch (_: IllegalArgumentException) { /* Provider removed between discovery and registration. */ }
            }
            val status = when {
                requested.isEmpty() -> "No available provider for this location permission"
                requested.none { manager.isProviderEnabled(it) } -> "Turn on device Location to receive updates"
                else -> "Waiting for a fresh location"
            }
            statusChanged.value(status)
        } else if (active) statusChanged.value("Allow location while using the app")
        onPauseOrDispose {
            if (requested.isNotEmpty()) manager.removeUpdates(listener)
            fixChanged.value(null)
        }
    }
}

/**
 * Counts steps from the accelerometer on phones that have no hardware step sensor (common on low-cost
 * phones). A step is a rise of the smoothed acceleration above [rise] m/s² that falls back below [fall],
 * at most one every [minIntervalNanos]. Needs no permission.
 */
class AccelerometerStepDetector(
    private val rise: Double = 10.8,
    private val fall: Double = 9.6,
    private val minIntervalNanos: Long = 280_000_000L,
) {
    private var smoothed = 9.81
    private var above = false
    private var lastStep: Long? = null

    fun onSample(timestampNanos: Long, x: Float, y: Float, z: Float): Boolean {
        val magnitude = kotlin.math.sqrt((x * x + y * y + z * z).toDouble())
        smoothed = 0.6 * smoothed + 0.4 * magnitude
        if (above) {
            if (smoothed < fall) above = false
            return false
        }
        val previous = lastStep
        if (smoothed > rise && (previous == null || timestampNanos - previous >= minIntervalNanos)) {
            above = true
            lastStep = timestampNanos
            return true
        }
        return false
    }
}

@Composable
fun WalkingSensors(
    active: Boolean,
    alignment: Alignment?,
    onStep: (bearing: Double) -> Unit,
    onStop: (String) -> Unit,
) {
    val context = LocalContext.current
    val step = rememberUpdatedState(onStep)
    val stop = rememberUpdatedState(onStop)
    LifecycleResumeEffect(active, alignment) {
        val manager = context.getSystemService(SensorManager::class.java)
        // Phones without a gyroscope often lack the rotation vector but still have the geomagnetic one.
        val rotation = manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: manager.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
        // Hardware step sensors need the physical activity permission; without one (or without the
        // permission) steps are counted from the accelerometer instead.
        val hardwareSteps = if (context.canCountSteps()) {
            manager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) ?: manager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        } else null
        val stepSensor = hardwareSteps ?: manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val accelerometerSteps = AccelerometerStepDetector()
        val magneticCorrection = alignment?.gpsOrigin?.let {
            GeomagneticField(it.latitude.toFloat(), it.longitude.toFloat(), 0f, System.currentTimeMillis()).declination
        } ?: 0f
        val matrix = FloatArray(9)
        val rotated = FloatArray(9)
        val angles = FloatArray(3)
        var bearing = 0.0
        var lastHeading = 0L
        var lastCount: Float? = null
        val listener = object : SensorEventListener {
            @Suppress("DEPRECATION")
            override fun onSensorChanged(event: SensorEvent) {
                val count = when (event.sensor.type) {
                    Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR -> {
                        SensorManager.getRotationMatrixFromVector(matrix, event.values)
                        val axes = when (context.getSystemService(WindowManager::class.java).defaultDisplay.rotation) {
                            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
                        }
                        SensorManager.remapCoordinateSystem(matrix, axes.first, axes.second, rotated)
                        SensorManager.getOrientation(rotated, angles)
                        bearing = Math.toDegrees(angles[0].toDouble()) + magneticCorrection
                        lastHeading = event.timestamp
                        return
                    }
                    Sensor.TYPE_ACCELEROMETER ->
                        if (accelerometerSteps.onSample(event.timestamp, event.values[0], event.values[1], event.values[2])) 1 else 0
                    Sensor.TYPE_STEP_COUNTER -> {
                        val previous = lastCount
                        lastCount = event.values[0]
                        if (previous == null) 0 else (event.values[0] - previous).toInt().coerceAtLeast(0)
                    }
                    else -> 1
                }
                if (count == 0) return
                if (lastHeading == 0L || kotlin.math.abs(event.timestamp - lastHeading) > 3000000000L || count > 4) {
                    stop.value("Heading unavailable for those steps. Confirm a landmark to resume.")
                    return
                }
                repeat(count) { step.value(bearing) }
            }
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        var registered = false
        if (active && alignment != null) {
            if (rotation == null || stepSensor == null) {
                stop.value("This device lacks a compass or motion sensor. You can still confirm a landmark on the map.")
            } else {
                try {
                    registered = manager.registerListener(listener, rotation, SensorManager.SENSOR_DELAY_GAME) &&
                        manager.registerListener(listener, stepSensor,
                            if (stepSensor.type == Sensor.TYPE_ACCELEROMETER) SensorManager.SENSOR_DELAY_GAME else SensorManager.SENSOR_DELAY_NORMAL)
                } catch (_: SecurityException) { /* Registration can race with permission revocation. */ }
                if (!registered) {
                    manager.unregisterListener(listener)
                    stop.value("Walking sensors are unavailable. Confirm a landmark to place your dot.")
                }
            }
        }
        onPauseOrDispose {
            manager.unregisterListener(listener)
            // Keep a paused walk from silently spanning steps missed in the background.
            if (registered) stop.value("Walking paused. Confirm your landmark before starting again.")
        }
    }
}

/**
 * Compass heading in degrees clockwise from north (true north when the floor has geographic coordinates),
 * used for the direction arrow and the beam on the position dot. Reports null when no compass is available.
 */
@Composable
fun DeviceHeading(active: Boolean, alignment: Alignment?, onHeading: (Double?) -> Unit) {
    val context = LocalContext.current
    val update = rememberUpdatedState(onHeading)
    LifecycleResumeEffect(active, alignment) {
        val manager = context.getSystemService(SensorManager::class.java)
        val sensor = manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: manager.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
        val correction = alignment?.gpsOrigin?.let {
            GeomagneticField(it.latitude.toFloat(), it.longitude.toFloat(), 0f, System.currentTimeMillis()).declination
        } ?: 0f
        val matrix = FloatArray(9)
        val rotated = FloatArray(9)
        val angles = FloatArray(3)
        var last = Double.NaN
        var lastTime = 0L
        val listener = object : SensorEventListener {
            @Suppress("DEPRECATION")
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
                val axes = when (context.getSystemService(WindowManager::class.java).defaultDisplay.rotation) {
                    Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                    Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                    Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                    else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
                }
                SensorManager.remapCoordinateSystem(matrix, axes.first, axes.second, rotated)
                SensorManager.getOrientation(rotated, angles)
                val bearing = (Math.toDegrees(angles[0].toDouble()) + correction + 360) % 360
                // Redraw a few times a second at most, and only for a visible change.
                if (!last.isNaN() && (event.timestamp - lastTime < 150_000_000L || kotlin.math.abs(turnAngle(last, bearing)) < 2)) return
                last = bearing
                lastTime = event.timestamp
                update.value(bearing)
            }
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        val registered = active && sensor != null && manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        if (!registered) update.value(null)
        onPauseOrDispose {
            manager.unregisterListener(listener)
            update.value(null)
        }
    }
}
