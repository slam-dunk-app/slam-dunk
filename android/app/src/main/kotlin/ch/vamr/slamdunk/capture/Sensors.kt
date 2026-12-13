package ch.vamr.slamdunk.capture

import android.annotation.SuppressLint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import ch.vamr.dataset.GpsSample
import ch.vamr.dataset.ImuInterpolator
import ch.vamr.dataset.ImuSample

/**
 * Gyroscope and accelerometer at their fastest rate, paired into IMU samples. Prefers the
 * uncalibrated sensors: raw values without the platform's bias estimate, which can jump (see the
 * dataset format, imu.bias_corrected). Timestamps are boot time, the camera's clock.
 */
class Imu(private val manager: SensorManager, private val onSample: (ImuSample) -> Unit) {
    private val gyro = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE_UNCALIBRATED)
        ?: manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accel = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER_UNCALIBRATED)
        ?: manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var thread: HandlerThread? = null
    /** The current start's listener; null while stopped. */
    @Volatile
    private var listener: Listener? = null

    /** Both sensors exist. */
    val available: Boolean
        get() = gyro != null && accel != null

    /** True if values come without the platform's bias correction. */
    val raw: Boolean
        get() = gyro?.type == Sensor.TYPE_GYROSCOPE_UNCALIBRATED

    /** True if both the gyroscope and the accelerometer come without bias correction. */
    val allRaw: Boolean
        get() = raw && accel?.type == Sensor.TYPE_ACCELEROMETER_UNCALIBRATED

    /** Nominal rate of the paired samples (the gyroscope's), in Hz. */
    val nominalRateHz: Double?
        get() = gyro?.minDelay?.takeIf { it > 0 }?.let { 1e6 / it }

    @Volatile
    var lastSampleNs = Long.MIN_VALUE
        private set

    /**
     * One per start, with its own pairing: a sample held back before a stop never comes out
     * after it, and a callback still running from before a stop can't touch the next start's
     * state (the interpolator isn't thread-safe). Callbacks of a stopped listener are ignored.
     */
    private inner class Listener : SensorEventListener {
        private val interpolator = ImuInterpolator { onSample(it) }

        override fun onSensorChanged(e: SensorEvent) {
            if (listener !== this) return
            val v = e.values
            when (e.sensor) {
                gyro -> interpolator.gyro(e.timestamp, v[0].toDouble(), v[1].toDouble(), v[2].toDouble())
                accel -> interpolator.accel(e.timestamp, v[0].toDouble(), v[1].toDouble(), v[2].toDouble())
            }
            lastSampleNs = maxOf(lastSampleNs, e.timestamp)
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
    }

    fun start() {
        if (!available || thread != null) return
        val t = HandlerThread("imu", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
        thread = t
        val handler = Handler(t.looper)
        val l = Listener()
        listener = l
        // Fastest rate, no batching: samples should arrive right away.
        manager.registerListener(l, gyro, SensorManager.SENSOR_DELAY_FASTEST, 0, handler)
        manager.registerListener(l, accel, SensorManager.SENSOR_DELAY_FASTEST, 0, handler)
    }

    fun stop() {
        listener?.let { manager.unregisterListener(it) }
        listener = null
        thread?.quitSafely()
        thread = null
    }

    fun description(): String? = gyro?.let { "${it.vendor} ${it.name}" }
}

/**
 * GPS fixes, about once a second, from the GPS provider (not the fused one: that needs Google
 * Play services, and mixes in network positions). Each fix is stamped with its own time on the
 * boot clock.
 */
class Gps(private val manager: LocationManager, private val onSample: (GpsSample) -> Unit) {
    private var thread: HandlerThread? = null

    /** Location services are on (the system-wide switch). */
    val enabled: Boolean
        get() = runCatching { manager.isLocationEnabled }.getOrDefault(false)

    val available: Boolean
        get() = manager.allProviders.contains(LocationManager.GPS_PROVIDER)

    @Volatile
    var lastFix: Location? = null
        private set

    private val listener = LocationListener { location ->
        lastFix = location
        onSample(location.toSample())
    }

    @SuppressLint("MissingPermission") // the caller checks the location permission
    fun start() {
        if (thread != null || !available) return
        val t = HandlerThread("gps").apply { start() }
        thread = t
        runCatching {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, t.looper)
        }
    }

    fun stop() {
        runCatching { manager.removeUpdates(listener) }
        thread?.quitSafely()
        thread = null
    }

    private fun Location.toSample(): GpsSample {
        // Covariance from the reported accuracies (68 % radius): approximated, east-north-up.
        val h = if (hasAccuracy()) accuracy.toDouble() else Double.NaN
        val v = if (hasVerticalAccuracy()) verticalAccuracyMeters.toDouble() else Double.NaN
        val covariance = if (h.isFinite()) {
            val up = if (v.isFinite()) v * v else h * h * 4
            doubleArrayOf(h * h, 0.0, 0.0, 0.0, h * h, 0.0, 0.0, 0.0, up)
        } else {
            null
        }
        return GpsSample(
            timeNs = elapsedRealtimeNanos,
            latitude = latitude,
            longitude = longitude,
            altitude = if (hasAltitude()) altitude else Double.NaN,
            status = 0, // fix
            service = 1, // GPS provider; the constellations aren't reported here
            covariance = covariance,
            covarianceType = 1, // approximated
        )
    }

    /** Age of the last fix in seconds, or null if there is none. */
    fun lastFixAgeS(): Double? = lastFix?.let { (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) / 1e9 }
}
