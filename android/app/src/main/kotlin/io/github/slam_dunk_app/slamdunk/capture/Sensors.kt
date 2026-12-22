package io.github.slam_dunk_app.slamdunk.capture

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
import io.github.slam_dunk_app.dataset.GpsSample
import io.github.slam_dunk_app.dataset.ImuInterpolator
import io.github.slam_dunk_app.dataset.ImuSample
import io.github.slam_dunk_app.dataset.MagSample
import io.github.slam_dunk_app.dataset.PressureSample
import io.github.slam_dunk_app.dataset.Sample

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
 * One sensor at its fastest rate, without batching, on a thread of its own. Timestamps are boot
 * time, the camera's clock, as for the IMU.
 */
abstract class StreamingSensor(
    private val manager: SensorManager,
    protected val sensor: Sensor?,
    private val threadName: String,
    private val onSample: (Sample) -> Unit,
) {
    private var thread: HandlerThread? = null
    /** The current start's listener; null while stopped. Callbacks of a stopped one are ignored. */
    @Volatile
    private var listener: SensorEventListener? = null

    val available: Boolean
        get() = sensor != null

    /** The rate the sensor says it can deliver at most, in Hz; null if it doesn't say. */
    val nominalRateHz: Double?
        get() = sensor?.minDelay?.takeIf { it > 0 }?.let { 1e6 / it }

    /** The last [RECENT] timestamps, a ring, for [measuredRateHz]; guarded by itself. */
    private val recent = LongArray(RECENT)
    /** Where the next one goes, and how many there are. */
    private var recentNext = 0
    private var recentCount = 0

    /**
     * The rate the sensor delivers, over its recent samples; null while they're too few, or if
     * none arrived in the last second (stopped, or a sensor that reports only on change).
     */
    fun measuredRateHz(): Double? = synchronized(recent) {
        if (recentCount < MIN_RECENT) return null
        val last = recent[(recentNext + RECENT - 1) % RECENT]
        val first = recent[(recentNext + RECENT - recentCount) % RECENT]
        if (SystemClock.elapsedRealtimeNanos() - last > 1_000_000_000L || last <= first) return null
        (recentCount - 1) * 1e9 / (last - first)
    }

    protected abstract fun sample(e: SensorEvent): Sample

    fun start() {
        if (sensor == null || thread != null) return
        val t = HandlerThread(threadName).apply { start() }
        thread = t
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                if (listener !== this) return
                synchronized(recent) {
                    recent[recentNext] = e.timestamp
                    recentNext = (recentNext + 1) % RECENT
                    recentCount = minOf(recentCount + 1, RECENT)
                }
                onSample(sample(e))
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
        }
        listener = l
        manager.registerListener(l, sensor, SensorManager.SENSOR_DELAY_FASTEST, 0, Handler(t.looper))
    }

    fun stop() {
        listener?.let { manager.unregisterListener(it) }
        listener = null
        synchronized(recent) { recentCount = 0 }
        thread?.quitSafely()
        thread = null
    }

    fun description(): String? = sensor?.let { "${it.vendor} ${it.name}" }

    private companion object {
        const val RECENT = 64
        const val MIN_RECENT = 8
    }
}

/**
 * The magnetometer, in tesla (Android reports µT). Prefers the uncalibrated sensor: raw values,
 * with the platform's hard-iron estimate alongside, since that estimate can jump (see the dataset
 * format, magnetometer.bias_corrected).
 */
class Magnetometer(manager: SensorManager, onSample: (Sample) -> Unit) : StreamingSensor(
    manager,
    manager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED) ?: manager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD),
    "magnetometer",
    onSample,
) {
    /** True if values come without the platform's bias correction. */
    val raw: Boolean
        get() = sensor?.type == Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED

    override fun sample(e: SensorEvent): Sample {
        val v = e.values
        // Uncalibrated: x, y, z, then the bias estimate for each.
        val bias = if (raw && v.size >= 6) doubleArrayOf(v[3] * UT, v[4] * UT, v[5] * UT) else null
        return MagSample(e.timestamp, v[0] * UT, v[1] * UT, v[2] * UT, bias)
    }

    private companion object {
        const val UT = 1e-6
    }
}

/** The barometer, in pascal (Android reports hPa). */
class Barometer(manager: SensorManager, onSample: (Sample) -> Unit) : StreamingSensor(
    manager,
    manager.getDefaultSensor(Sensor.TYPE_PRESSURE),
    "barometer",
    onSample,
) {
    override fun sample(e: SensorEvent): Sample = PressureSample(e.timestamp, e.values[0] * 100.0)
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
