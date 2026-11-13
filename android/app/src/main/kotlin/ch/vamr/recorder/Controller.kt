package ch.vamr.recorder

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import ch.vamr.core.AppState
import ch.vamr.core.CameraAccess
import ch.vamr.core.Context as StateContext
import ch.vamr.core.Event
import ch.vamr.core.LocationAccess
import ch.vamr.core.Measurements
import ch.vamr.core.Permissions
import ch.vamr.core.Settings as AppSettings
import ch.vamr.core.Timing
import ch.vamr.core.forgotten
import ch.vamr.core.tokens.Tokens
import ch.vamr.core.update
import ch.vamr.dataset.RecentRate
import ch.vamr.dataset.RecordingInfo
import ch.vamr.dataset.SizeEstimate
import ch.vamr.recorder.capture.Camera
import ch.vamr.recorder.capture.CameraChoice
import ch.vamr.recorder.capture.CameraClock
import ch.vamr.recorder.capture.CapturedFrame
import ch.vamr.recorder.capture.Gps
import ch.vamr.recorder.capture.Imu
import ch.vamr.recorder.recording.Recorder
import ch.vamr.recorder.recording.Storage
import ch.vamr.recorder.ui.gl.GlassRenderer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Connects the design's state machine to the phone: the camera, the IMU and GPS, permissions,
 * storage and the recorder. Every change goes through [dispatch], which runs the pure [update]
 * and then carries out what the transition means (start or stop a recording, persist a setting).
 *
 * Lives on the main thread; capture and writing run on threads of their own.
 */
class Controller(private val context: Context, val renderer: GlassRenderer) {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "storage") }
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    val storage = Storage(context)

    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private val choice: CameraChoice? = runCatching {
        val all = CameraChoice.choose(cameraManager)
        if (ch.vamr.recorder.capture.Overrides.camera == "main") all.firstOrNull { it.lens == CameraChoice.Lens.MAIN } else all.firstOrNull()
    }.getOrNull()
    private var camera: Camera? = null
    private var cameraTexture: SurfaceTexture? = null
    @Volatile
    private var cameraClock = CameraClock.UNKNOWN

    private val imuSamples = AtomicLong()
    private val imu = Imu(context.getSystemService(SensorManager::class.java)) {
        imuSamples.incrementAndGet()
        recorder?.imu(it)
    }
    private val locationManager = context.getSystemService(LocationManager::class.java)
    private val gps = Gps(locationManager) { recorder?.gps(it) }

    @Volatile
    private var recorder: Recorder? = null
    private val thumbnail = java.util.concurrent.atomic.AtomicReference<Bitmap?>(null)
    private val recordingFrames = AtomicInteger()

    private var started = false
    private var imuRateHz = 0
    private var lastImuCount = 0L
    private var lastMeasure = 0L
    /** Learned from earlier recordings; updated on the storage thread when one finishes. */
    @Volatile
    private var sizeEstimate = SizeEstimate.parse(prefs.getString(KEY_SIZE_ESTIMATE, null))

    /** The recording in progress's own rate; main thread only. */
    private var recentRate: RecentRate? = null

    val state = mutableStateOf(
        AppState(
            permissions = Permissions(cameraAccess(), ch.vamr.core.Access.GRANTED, locationAccess()),
            settings = AppSettings(prefs.getBoolean(KEY_IMU, true), prefs.getBoolean(KEY_GPS, true)),
            measurements = measure(),
            recordings = emptyList(),
        ),
    )

    /** Monotonic ms, the clock of the state's times (frames use the same: System.nanoTime). */
    fun now(): Double = System.nanoTime() / 1e6

    fun dispatch(e: Event) {
        val before = state.value
        val nextId = if (e is Event.TapShutter && before.recording == null) storage.newRecordingId(System.currentTimeMillis()) else "r"
        val ctx = StateContext(
            now = now(),
            wall = System.currentTimeMillis(),
            thumbnail = null,
            timing = TIMING,
            newRecordingId = nextId,
        )
        val after = update(before, e, ctx)
        if (after === before) return
        state.value = after
        effects(before, after)
    }

    private fun effects(before: AppState, after: AppState) {
        val r = after.recording
        if (before.recording == null && r != null) startRecording(r.id)
        if (before.recording != null && r == null) stopRecording(before.recording!!.id)
        // Deleting moves the folder to the trash; undo moves it back; forgetting removes it.
        val was = before.deleted?.recording?.id
        val now = after.deleted?.recording?.id
        if (now != null && now != was) io.execute { if (!storage.trash(now)) Log.w(TAG, "couldn't move $now to the trash") }
        if (was != null && now != was && after.recordings.any { it.id == was }) {
            io.execute { if (!storage.restore(was)) Log.w(TAG, "couldn't bring $was back") }
        }
        forgotten(before, after)?.let { id ->
            io.execute {
                storage.purge(id)
                refreshRecordings()
            }
        }
        if (before.settings != after.settings) {
            prefs.edit { putBoolean(KEY_IMU, after.settings.imu).putBoolean(KEY_GPS, after.settings.gps) }
            applySensors()
        }
    }

    // Lifecycle

    /** The app is visible: open the camera, start the sensors, look at the storage. */
    fun start() {
        started = true
        refreshPermissions()
        applySensors()
        openCamera()
        val undoable = state.value.deleted?.recording?.id
        io.execute {
            storage.removeOldShareCopies()
            storage.emptyTrash(keep = undoable)
            val repaired = storage.recoverUnfinished(skip = recorder?.dir?.name)
            if (repaired.isNotEmpty()) Log.i(TAG, "repaired $repaired")
            refreshRecordings()
        }
        main.post(ticker)
    }

    /** The app is hidden: a recording stops (behaviour.md), the camera and sensors are released. */
    fun stop() {
        started = false
        if (state.value.recording != null) dispatch(Event.AppClosed)
        camera?.close()
        camera = null
        imu.stop()
        gps.stop()
        main.removeCallbacks(ticker)
    }

    /** The GL view's camera texture is ready (GL thread). */
    fun onCameraTexture(texture: SurfaceTexture) {
        main.post {
            cameraTexture = texture
            camera?.close()
            camera = null
            openCamera()
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            dispatch(Event.Tick)
            val t = android.os.SystemClock.elapsedRealtime()
            if (t - lastMeasure >= 1000) {
                val n = imuSamples.get()
                if (lastMeasure > 0) imuRateHz = ((n - lastImuCount) * 1000 / (t - lastMeasure)).toInt()
                lastMeasure = t
                lastImuCount = n
                refreshPermissions()
                recorder?.let { r -> recentRate?.add(t, r.bytesWritten) }
                dispatch(Event.Measured(measure()))
                watchStorage()
            }
            if (started) main.postDelayed(this, TICK_MS)
        }
    }

    // Camera

    private fun openCamera() {
        if (!started || camera != null) return
        val texture = cameraTexture ?: return
        val c = choice ?: return
        if (cameraAccess() == CameraAccess.DENIED) return
        renderer.setCameraSize(c.size.width, c.size.height)
        val cam = Camera(cameraManager, c, object : Camera.Listener {
            override fun onOpened() {
                main.post { dispatch(Event.PermissionsChanged(camera = CameraAccess.GRANTED)) }
            }

            override fun onFrame(frame: CapturedFrame) = onCameraFrame(frame)

            override fun onClosed(inUse: Boolean, error: Boolean) {
                main.post {
                    camera?.close()
                    camera = null
                    if (started) dispatch(Event.PermissionsChanged(camera = if (cameraAccess() == CameraAccess.DENIED) CameraAccess.DENIED else CameraAccess.BUSY))
                }
            }

            override fun onClock(clock: CameraClock) {
                cameraClock = clock
                main.post { dispatch(Event.Measured(measure())) }
            }
        })
        camera = cam
        cam.open(texture)
    }

    private fun onCameraFrame(frame: CapturedFrame) {
        val r = recorder
        if (r == null) {
            frame.release()
            return
        }
        // A thumbnail from about half a second in, once the exposure has settled.
        if (recordingFrames.incrementAndGet() == 15) thumbnail.set(makeThumbnail(frame))
        r.frame(frame)
    }

    /** A square grayscale thumbnail from the middle of the frame, turned upright. */
    private fun makeThumbnail(f: CapturedFrame): Bitmap {
        val side = minOf(f.width, f.height)
        val step = maxOf(1, side / THUMBNAIL_PX)
        val n = side / step
        val x0 = (f.width - side) / 2
        val y0 = (f.height - side) / 2
        val pixels = IntArray(n * n)
        for (y in 0 until n) for (x in 0 until n) {
            val v = f.data[(y0 + y * step) * f.width + x0 + x * step].toInt() and 0xff
            pixels[y * n + x] = (0xff shl 24) or (v shl 16) or (v shl 8) or v
        }
        val bitmap = Bitmap.createBitmap(pixels, n, n, Bitmap.Config.ARGB_8888)
        val rotation = choice?.characteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        return if (rotation == 0) bitmap else Bitmap.createBitmap(bitmap, 0, 0, n, n, Matrix().apply { postRotate(rotation.toFloat()) }, true)
    }

    // Recording

    private fun startRecording(id: String) {
        val c = choice ?: return
        val s = state.value
        // IMU and GPS only on the camera's clock: known to be boot time, or converted to it. While
        // the camera's clock is still being determined (its first frames), the camera only.
        val oneClock = cameraClock == CameraClock.BOOT_TIME || cameraClock == CameraClock.CONVERTED
        val withImu = oneClock && s.settings.imu && imu.available
        val withGps = oneClock && s.settings.gps && locationAccess() == LocationAccess.GRANTED
        val info = RecordingInfo(
            device = RecordingInfo.Device(
                model = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}",
                platform = "android ${Build.VERSION.RELEASE}",
                recorder = "$RECORDER ${BuildConfig.VERSION_NAME}",
            ),
            camera = RecordingInfo.Camera(
                id = c.datasetId,
                facing = RecordingInfo.Facing.BACK,
                // Documented for CaptureResult.SENSOR_TIMESTAMP.
                timestampRefersTo = RecordingInfo.TimestampRefersTo.START_OF_EXPOSURE,
                device = c.deviceParameters(),
            ),
            imu = if (withImu) RecordingInfo.Imu(rateHz = imu.nominalRateHz?.let { Math.round(it * 10) / 10.0 }, biasCorrected = !imu.raw) else null,
            extra = mapOf(
                "recorder" to mapOf(
                    "camera_size" to listOf(c.size.width, c.size.height),
                    "camera_clock" to cameraClock.name.lowercase(),
                    "imu_sensor" to imu.description(),
                    "exposure_cap_s" to ch.vamr.recorder.capture.Exposure.MAX_EXPOSURE_NS / 1e9,
                    "manual_exposure" to (c.hasManualSensor && ch.vamr.recorder.capture.Overrides.manualExposure),
                    "stabilisation" to if (c.hasOis && !c.canDisableOis) "on" else "off",
                ),
            ),
        )
        recordingFrames.set(0)
        thumbnail.set(null)
        recentRate = RecentRate()
        try {
            recorder = Recorder(storage.dir(id), info, withImu, withGps, RECORDER) { error ->
                Log.e(TAG, "writing failed", error)
                main.post {
                    if (state.value.recording != null) {
                        dispatch(if (storage.availableBytes() < RESERVE_BYTES + 2 * dataRate()) Event.StorageFull else Event.WriteFailed)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "can't start recording", e)
            main.post { dispatch(Event.WriteFailed) }
        }
    }

    private fun stopRecording(id: String) {
        val r = recorder ?: return
        recorder = null
        recentRate = null
        val thumb = thumbnail.getAndSet(null)
        io.execute {
            val result = runCatching { r.finish({ imu.lastSampleNs }, emptyMap()) }.getOrNull()
            if (result == null) {
                // Writing failed: keep what reached the disk.
                storage.recoverUnfinished()
            } else {
                val size = choice?.size
                if (size != null) {
                    sizeEstimate = sizeEstimate.learn(result.summary, size.width, size.height)
                    prefs.edit { putString(KEY_SIZE_ESTIMATE, sizeEstimate.serialize()).remove(KEY_DATA_RATE_OLD) }
                }
            }
            thumb?.let { storage.saveThumbnail(id, it) }
            refreshRecordings()
        }
    }

    /** While recording: stop before the storage is completely full. */
    private fun watchStorage() {
        if (state.value.recording == null) return
        if (storage.availableBytes() < RESERVE_BYTES + 2 * dataRate()) dispatch(Event.StorageFull)
    }

    /**
     * Bytes per second of recording: what the camera settings take, by what earlier recordings
     * took. While recording, this recording's rate over the last seconds if that is higher: a scene
     * that compresses worse than the earlier ones shows at once, one that compresses better doesn't
     * make the estimate optimistic.
     */
    private fun dataRate(): Double {
        val c = choice ?: return FALLBACK_DATA_RATE
        val planned = sizeEstimate.bytesPerSecond(c.size.width, c.size.height, CameraChoice.FPS.toDouble())
        val recent = if (recorder != null) recentRate?.bytesPerSecond() else null
        return maxOf(planned, recent ?: 0.0)
    }

    private fun refreshRecordings() {
        val list = storage.list()
        main.post { dispatch(Event.RecordingsChanged(list)) }
    }

    // Recordings page

    /** Moves the recording to the trash; its files go once it can't be undone (see [effects]). */
    fun delete(id: String) = dispatch(Event.DeleteRecording(id))

    fun undoDelete() = dispatch(Event.UndoDelete)

    fun share(id: String, launch: (android.content.Intent) -> Unit) = launch(storage.shareIntent(id))

    // Sensors and permissions

    private fun applySensors() {
        if (!started) return
        val s = state.value
        if (s.settings.imu) imu.start() else imu.stop()
        if (s.settings.gps && locationAccess() == LocationAccess.GRANTED) gps.start() else gps.stop()
    }

    fun refreshPermissions() {
        val camera = cameraAccess()
        val current = state.value.permissions
        val cameraNow = when {
            camera == CameraAccess.DENIED -> CameraAccess.DENIED
            current.camera == CameraAccess.BUSY -> CameraAccess.BUSY
            else -> CameraAccess.GRANTED
        }
        val location = locationAccess()
        if (cameraNow != current.camera || location != current.location) {
            dispatch(Event.PermissionsChanged(camera = cameraNow, location = location))
            applySensors()
            if (cameraNow == CameraAccess.GRANTED) openCamera()
        }
    }

    /** Retry after the camera was busy. */
    fun retryCamera() {
        camera?.close()
        camera = null
        dispatch(Event.PermissionsChanged(camera = cameraAccess()))
        openCamera()
    }

    private fun cameraAccess(): CameraAccess =
        if (granted(Manifest.permission.CAMERA)) CameraAccess.GRANTED else CameraAccess.DENIED

    private fun locationAccess(): LocationAccess = when {
        !granted(Manifest.permission.ACCESS_FINE_LOCATION) && !granted(Manifest.permission.ACCESS_COARSE_LOCATION) -> LocationAccess.DENIED
        !gps.enabled -> LocationAccess.OFF
        else -> LocationAccess.GRANTED
    }

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun measure(): Measurements {
        val c = choice
        val fix = gps.lastFix?.takeIf { (gps.lastFixAgeS() ?: 99.0) < 5 }
        return Measurements(
            camera = Measurements.Camera(
                lens = c?.lens?.label ?: "Main",
                height = c?.size?.height ?: 0,
                fps = CameraChoice.FPS,
                focusLocked = true,
                stabilisationOff = c == null || !c.hasOis || c.canDisableOis,
            ),
            imu = Measurements.Imu(
                available = imu.available,
                rateHz = if (imuRateHz > 0) imuRateHz else imu.nominalRateHz?.toInt() ?: 0,
                onCameraClock = cameraClock != CameraClock.NOT_COMPARABLE,
            ),
            gps = Measurements.Gps(fix?.takeIf { it.hasAccuracy() }?.accuracy?.toDouble(), 1),
            freeBytes = (storage.availableBytes() - RESERVE_BYTES).coerceAtLeast(0),
            dataRate = dataRate(),
        )
    }

    fun locationSettingsIntent() = android.content.Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)

    companion object {
        private const val TAG = "Controller"
        const val RECORDER = "vamr-recorder"
        private const val KEY_IMU = "imu"
        private const val KEY_GPS = "gps"
        private const val KEY_SIZE_ESTIMATE = "sizeEstimate"

        /** Bytes per second, as the app learned them before [SizeEstimate]; removed when seen. */
        private const val KEY_DATA_RATE_OLD = "dataRate"

        /** Without a camera there's nothing to record; any positive rate will do. */
        private const val FALLBACK_DATA_RATE = 15e6
        private const val TICK_MS = 100L
        private const val THUMBNAIL_PX = 192

        /** Space left for the system: a recording stops before the storage is completely full. */
        const val RESERVE_BYTES = 300_000_000L

        val TIMING = Timing(Tokens.motion.page.closeDuration, Tokens.motion.card.autoDismiss, Tokens.motion.recordings.undoWindow)
    }
}
