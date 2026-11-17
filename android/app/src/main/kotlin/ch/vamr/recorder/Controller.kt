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
import ch.vamr.calibration.ImuAlignment
import ch.vamr.calibration.SavedCalibration
import ch.vamr.calibration.SplineCalibration
import ch.vamr.core.AppState
import ch.vamr.core.BOARD_SQUARE_MM
import ch.vamr.core.Calibration
import ch.vamr.core.CalibrationResult
import ch.vamr.core.CalibrationValues
import ch.vamr.core.CameraAccess
import ch.vamr.core.ImuProblem
import ch.vamr.core.calibrationName
import ch.vamr.core.ImuValues
import ch.vamr.core.Context as StateContext
import ch.vamr.core.Event
import ch.vamr.core.LocationAccess
import ch.vamr.core.Measurements
import ch.vamr.core.OwnValues
import ch.vamr.core.Permissions
import ch.vamr.core.Settings as AppSettings
import ch.vamr.core.Timing
import ch.vamr.core.chosenCalibration
import ch.vamr.core.forgotten
import ch.vamr.core.tokens.Tokens
import ch.vamr.core.update
import ch.vamr.dataset.ImuHistory
import ch.vamr.dataset.RecentRate
import ch.vamr.dataset.RecordingInfo
import ch.vamr.dataset.SizeEstimate
import ch.vamr.recorder.calibration.CalibrationFiles
import ch.vamr.recorder.calibration.CalibrationSession
import ch.vamr.recorder.calibration.Coverage
import ch.vamr.recorder.capture.Camera
import ch.vamr.recorder.capture.CameraChoice
import ch.vamr.recorder.capture.CameraClock
import ch.vamr.recorder.capture.CapturedFrame
import ch.vamr.recorder.capture.Exposure
import ch.vamr.recorder.capture.Gps
import ch.vamr.recorder.capture.Imu
import ch.vamr.recorder.recording.Recorder
import ch.vamr.recorder.recording.Storage
import ch.vamr.recorder.ui.gl.GlassRenderer
import java.io.File
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot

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
    private val deviceModel = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

    /**
     * What the phone itself reports about the camera's lens. Android hides these values from an
     * app without the camera permission (CameraCharacteristics.getKeysNeedingPermission), so
     * they are read again once it is granted: after a fresh install the app starts without it.
     */
    @Volatile
    private var deviceParameters = readDeviceParameters()

    private fun readDeviceParameters(): RecordingInfo.CameraParameters? = choice?.let { c ->
        runCatching { c.copy(characteristics = cameraManager.getCameraCharacteristics(c.physicalId ?: c.logicalId)).deviceParameters() }
            .getOrElse { c.deviceParameters() }
    }

    /** How far the camera's images are turned from upright, in degrees clockwise. */
    val cameraRotation: Int = choice?.characteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
    private var camera: Camera? = null
    private var cameraTexture: SurfaceTexture? = null
    @Volatile
    private var cameraClock = CameraClock.UNKNOWN

    /**
     * The IMU's recent samples, for the rate it delivers and for the start of a recording. Guarded
     * by itself: the IMU thread adds a sample and passes it to the recorder in one step, so a
     * recording that starts gets each sample once, from the history or live.
     */
    private val imuHistory = ImuHistory()
    /** When the last IMU sample arrived, [android.os.SystemClock.elapsedRealtime]; set with it. */
    @Volatile
    private var imuArrivedMs = 0L
    private val imu = Imu(context.getSystemService(SensorManager::class.java)) {
        synchronized(imuHistory) {
            imuHistory.add(it)
            imuArrivedMs = android.os.SystemClock.elapsedRealtime()
            recorder?.imu(it)
        }
        calibrationSession?.imu(it)
    }
    private val locationManager = context.getSystemService(LocationManager::class.java)
    private val gps = Gps(locationManager) { recorder?.gps(it) }

    @Volatile
    private var recorder: Recorder? = null

    private val calibrationFiles = CalibrationFiles(File(storage.root.parentFile, CalibrationFiles.FOLDER))

    /** The saved calibrations that fit the camera, by id; main thread only. */
    private var calibrations = emptyMap<String, SavedCalibration>()

    /**
     * The run of a calibration, from Start until its result is saved or dropped; the camera's
     * frames go to it instead of a recorder.
     */
    @Volatile
    private var calibrationSession: CalibrationSession? = null

    /** The calibration worked out last, until it is saved; main thread only. */
    private var computed: CalibrationSession.Computed? = null

    /** Where the board was seen while calibrating, for the screen to draw. */
    val coverage = mutableStateOf<Coverage?>(null)
    private val thumbnail = java.util.concurrent.atomic.AtomicReference<Bitmap?>(null)
    private val recordingFrames = AtomicInteger()

    private var started = false
    private var lastMeasure = 0L
    /** Learned from earlier recordings; updated on the storage thread when one finishes. */
    @Volatile
    private var sizeEstimate = SizeEstimate.parse(prefs.getString(KEY_SIZE_ESTIMATE, null))

    /** The recording in progress's own rate; main thread only. */
    private var recentRate: RecentRate? = null

    val state = mutableStateOf(
        AppState(
            permissions = Permissions(cameraAccess(), ch.vamr.core.Access.GRANTED, locationAccess()),
            settings = AppSettings(
                prefs.getBoolean(KEY_IMU, true),
                prefs.getBoolean(KEY_GPS, true),
                prefs.getString(KEY_CALIBRATION, null),
                prefs.getString(KEY_BOARD_SQUARE, null)?.toDoubleOrNull() ?: BOARD_SQUARE_MM,
            ),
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
            prefs.edit {
                putBoolean(KEY_IMU, after.settings.imu).putBoolean(KEY_GPS, after.settings.gps).putString(KEY_CALIBRATION, after.settings.calibration)
                    .putString(KEY_BOARD_SQUARE, after.settings.boardSquareMm.toString())
            }
            applySensors()
        }
        val calibrating = after.calibrating
        if (before.calibrating == null && calibrating != null && calibrating.redoOf == null) startCalibrating()
        val moving = calibrating?.moving == true
        if (moving != (before.calibrating?.moving == true)) {
            if (moving) calibrationSession?.startMoving()
            // The board must stay sharp while the phone moves.
            camera?.capExposure(if (moving) MOVING_EXPOSURE_NS else Exposure.MAX_EXPOSURE_NS)
        }
        if (calibrating?.computing == true && before.calibrating?.computing != true) computeCalibration()
        // Moving again was given up: the result so far is back, and no more frames are looked at.
        if (calibrating == null && before.calibrating != null) calibrationSession?.pause()
        // The calibration is over, saved or not: nothing of it is needed any more.
        if (calibrating == null && after.calibrationResult == null && (before.calibrating != null || before.calibrationResult != null)) endCalibration()
        // A calibration that left the list by a delete: its file goes. (One whose file was gone already left it too.)
        if (before.calibrations != after.calibrations) {
            for (gone in calibrations.keys - after.calibrations.map { it.id }.toSet()) {
                calibrations -= gone
                io.execute { calibrationFiles.delete(gone) }
            }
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
            refreshCalibrations()
        }
        main.post(ticker)
    }

    /** The app is hidden: a recording stops (behaviour.md), the camera and sensors are released. */
    fun stop() {
        started = false
        if (state.value.recording != null || state.value.calibrating != null) dispatch(Event.AppClosed)
        camera?.close()
        camera = null
        stopImu()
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
                lastMeasure = t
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
        calibrationSession?.let { return it.frame(frame) }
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
        return if (cameraRotation == 0) bitmap else Bitmap.createBitmap(bitmap, 0, 0, n, n, Matrix().apply { postRotate(cameraRotation.toFloat()) }, true)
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
        // Measured before the recording starts, so the header can be written (or sent) first.
        val measuredRate = measuredImuRateHz()
        val nominalRate = imu.nominalRateHz
        val calibration = s.chosenCalibration()?.let { calibrations[it.id] }
        val info = RecordingInfo(
            device = RecordingInfo.Device(
                model = deviceModel,
                platform = "android ${Build.VERSION.RELEASE}",
                recorder = "$RECORDER ${BuildConfig.VERSION_NAME}",
            ),
            camera = RecordingInfo.Camera(
                id = c.datasetId,
                facing = RecordingInfo.Facing.BACK,
                // Documented for CaptureResult.SENSOR_TIMESTAMP.
                timestampRefersTo = RecordingInfo.TimestampRefersTo.START_OF_EXPOSURE,
                device = deviceParameters,
                calibration = calibration?.parameters,
            ),
            imu = if (withImu) RecordingInfo.Imu(rateHz = (measuredRate ?: nominalRate)?.let { Math.round(it * 10) / 10.0 }, biasCorrected = !imu.raw) else null,
            extra = mapOf(
                "recorder" to mapOf(
                    "camera_size" to listOf(c.size.width, c.size.height),
                    "camera_clock" to cameraClock.name.lowercase(),
                    "imu_sensor" to imu.description(),
                    "imu_nominal_rate_hz" to nominalRate?.let { Math.round(it * 10) / 10.0 },
                    "imu_rate" to if (measuredRate != null) "measured" else "nominal",
                    "exposure_cap_s" to ch.vamr.recorder.capture.Exposure.MAX_EXPOSURE_NS / 1e9,
                    "manual_exposure" to (c.hasManualSensor && ch.vamr.recorder.capture.Overrides.manualExposure),
                    "stabilisation" to if (c.hasOis && !c.canDisableOis) "on" else "off",
                ),
                // Which calibration the recording carries, also when it is none of the saved ones.
                "calibration" to (
                    calibration?.let {
                        mapOf(
                            "source" to "calibration",
                            "name" to it.name,
                            "kind" to if (it.parameters.tImuCamera != null) "camera and imu" else "camera",
                            "created" to Instant.ofEpochMilli(it.createdAt).toString(),
                            "error_px" to it.errorPx,
                            "views" to it.views,
                            "test_error_px" to it.testErrorPx,
                            "imu_distance_measured" to it.imuDistanceMeasured,
                        ).filterValues { v -> v != null }
                    } ?: mapOf("source" to if (deviceParameters?.intrinsics != null) "phone" else "none")
                    ),
            ),
        )
        recordingFrames.set(0)
        thumbnail.set(null)
        recentRate = RecentRate()
        try {
            val r = Recorder(storage.dir(id), info, withImu, withGps, RECORDER) { error ->
                Log.e(TAG, "writing failed", error)
                main.post {
                    if (state.value.recording != null) {
                        dispatch(if (storage.availableBytes() < RESERVE_BYTES + 2 * dataRate()) Event.StorageFull else Event.WriteFailed)
                    }
                }
            }
            synchronized(imuHistory) {
                // The IMU from just before the start: frames arrive later than IMU samples taken at
                // the same time, so the first frames are older than the first live sample. Only if
                // the IMU is delivering now: after a stall, old samples would make the frames during
                // it look covered. Both when the newest sample arrived and its own timestamp (boot
                // time, as Android requires) must be recent.
                val delivering = android.os.SystemClock.elapsedRealtime() - imuArrivedMs <= ImuHistory.MAX_GAP_NS / 1_000_000
                val newest = imuHistory.newestNs
                val recent = newest != null && android.os.SystemClock.elapsedRealtimeNanos() - newest in 0..ImuHistory.MAX_GAP_NS
                if (delivering && recent) imuHistory.since(newest!! - ImuHistory.PREROLL_NS).forEach(r::imu)
                recorder = r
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

    // Calibration

    private fun startCalibrating() {
        val c = choice ?: return
        calibrationSession?.close()
        lateinit var session: CalibrationSession
        // Debug builds keep all that went into each calibration worked out, next to the calibrations.
        val log = File(storage.root.parentFile, "${CalibrationFiles.FOLDER}/runs").takeIf { BuildConfig.DEBUG }
        session = CalibrationSession(c.size.width, c.size.height, log) { views, sight, seen ->
            main.post {
                if (calibrationSession !== session) return@post
                coverage.value = seen
                dispatch(Event.CalibrationProgress(views, sight))
            }
        }
        calibrationSession = session
    }

    private fun computeCalibration() {
        val session = calibrationSession ?: return
        val before = computed.takeIf { state.value.calibrating?.redoOf != null }
        session.compute(deviceParameters, state.value.settings.boardSquareMm / 1000) { result ->
            main.post {
                if (calibrationSession !== session) return@post
                // Moving again must not lose what moving the first time found: the better of the two stays.
                val kept = if (result != null && before != null && before.saysMoreAboutTheImuThan(result)) result.with(before) else result
                computed = kept
                dispatch(
                    Event.CalibrationComputed(
                        kept?.let {
                            CalibrationResult(
                                it.testErrorPx ?: it.errorPx, it.ownErrorPx,
                                values(it.parameters, it.views, it.testViews, it.errorPx, it.distanceMeasured, it.squareM), it.moved,
                                it.imuProblem?.let { problem -> ImuProblem.valueOf(problem.name) },
                                comparison(it),
                            )
                        },
                    ),
                )
            }
        }
    }

    /** Whether this result says more of the IMU than [other]: it found how the camera sits to it at all, or the distance too. */
    private fun CalibrationSession.Computed.saysMoreAboutTheImuThan(other: CalibrationSession.Computed): Boolean =
        parameters.tImuCamera != null && (other.parameters.tImuCamera == null || (distanceMeasured && !other.distanceMeasured))

    /** This result with the IMU's part of [other]. */
    private fun CalibrationSession.Computed.with(other: CalibrationSession.Computed) = CalibrationSession.Computed(
        parameters.copy(tImuCamera = other.parameters.tImuCamera, timeOffsetS = other.parameters.timeOffsetS),
        errorPx, testErrorPx, testViews, views, ownErrorPx, other.imu, moved, null, other.squareM, other.spline, other.kalibr, other.distanceMeasured,
    )

    /**
     * While the camera–IMU methods are tried out: what each method found on the same run, against
     * the phone's own rotation where it reports one.
     */
    private fun comparison(c: CalibrationSession.Computed): List<String> {
        fun f(value: Double, decimals: Int) = "%.${decimals}f".format(java.util.Locale.ROOT, value)
        val lines = ArrayList<String>()
        if (!c.moved) return lines
        val own = deviceParameters
        val reference = own?.tImuCamera
        fun rotation(t: List<List<Double>>) =
            if (reference != null) "${f(degreesApart(t, reference), 1)}° from the phone's rotation" else "${f(degreesFromSquare(t), 1)}° from square"
        fun cm(t: List<List<Double>>) = (0 until 3).joinToString(", ") { f(t[it][3] * 100, 1) }
        lines += c.imu?.let {
            "Pose fit: ${rotation(it.tImuCamera)} · offset ${f(it.timeOffsetS * 1000, 1)} ms · " +
                if (it.distanceMeasured) "distance ${cm(it.tImuCamera)} cm" else "distance not found"
        } ?: "Pose fit: nothing found"
        fun spline(name: String, result: SplineCalibration.Result?) = result?.let {
            val std = it.translationStdM.maxOrNull() ?: 0.0
            "$name: ${rotation(it.tImuCamera)} (± ${f(it.rotationStdDeg.maxOrNull() ?: 0.0, 1)}°) · " +
                "offset ${f(it.timeOffsetS * 1000, 1)} ± ${f(it.timeOffsetStdS * 1000, 1)} ms · " +
                (if (it.translationObservable) "distance ${cm(it.tImuCamera)} cm ± ${f(std * 100, 1)}" else "distance not pinned down (± ${f(std * 100, 1)} cm)") +
                " · ${f(it.seconds, 0)} s"
        } ?: "$name: nothing found"
        lines += spline("Spline fit", c.spline)
        lines += spline("Kalibr-faithful fit", c.kalibr)
        return lines
    }

    /** How far T_imu_camera's rotation is from the nearest plain exchange of axes, in degrees. */
    private fun degreesFromSquare(t: List<List<Double>>): Double {
        val square = List(3) { r -> MutableList(4) { 0.0 } }
        for (c in 0 until 3) {
            val along = (0 until 3).maxBy { abs(t[it][c]) }
            square[along][c] = if (t[along][c] < 0) -1.0 else 1.0
        }
        return degreesApart(t, square)
    }

    private fun endCalibration() {
        calibrationSession?.close()
        calibrationSession = null
        computed = null
        coverage.value = null
    }

    /** Saves the calibration that was just worked out under [name]. */
    fun saveCalibration(name: String) {
        val c = choice ?: return
        val shown = state.value.calibrationResult ?: return
        val result = computed ?: return
        val now = System.currentTimeMillis()
        store(
            SavedCalibration(
                name = name.trim().ifEmpty { calibrationName(shown, now) },
                createdAt = now,
                device = deviceModel,
                camera = c.datasetId,
                width = c.size.width,
                height = c.size.height,
                parameters = result.parameters,
                errorPx = result.errorPx,
                views = result.views,
                testErrorPx = result.testErrorPx,
                testViews = result.testViews,
                deviceErrorPx = result.ownErrorPx,
                imuDistanceMeasured = result.distanceMeasured.takeIf { result.parameters.tImuCamera != null },
                gyroResidual = result.imu?.gyroResidual,
                boardSquareM = result.squareM,
            ),
        )
    }

    /** Takes in a calibration file's [text], if it is one of this camera. */
    fun importCalibration(text: String?) {
        val calibration = text?.let(SavedCalibration::parse)?.takeIf(::fitsCamera)
        if (calibration == null) dispatch(Event.ImportFailed) else store(calibration)
    }

    private fun store(calibration: SavedCalibration) {
        io.execute {
            val id = runCatching { calibrationFiles.save(calibration, System.currentTimeMillis()) }
                .onFailure { Log.e(TAG, "can't save the calibration", it) }
                .getOrNull() ?: return@execute
            main.post {
                calibrations += id to calibration
                dispatch(Event.CalibrationSaved(listed(id, calibration)))
            }
        }
    }

    private fun fitsCamera(c: SavedCalibration): Boolean =
        choice?.let { c.fits(deviceModel, it.datasetId, it.size.width, it.size.height) } == true

    private fun listed(id: String, c: SavedCalibration) =
        Calibration(id, c.name, c.createdAt, c.testErrorPx ?: c.errorPx, values(c.parameters, c.views, c.testViews, c.errorPx, c.imuDistanceMeasured, c.boardSquareM))

    /** A calibration's values as the pages show them. */
    private fun values(p: RecordingInfo.CameraParameters, views: Int, testViews: Int, fitErrorPx: Double, distanceMeasured: Boolean?, squareM: Double?) = CalibrationValues(
        model = p.distortion!!.model.yaml,
        intrinsics = p.intrinsics!!,
        distortion = p.distortion!!.values,
        views = views,
        testViews = testViews,
        fitErrorPx = fitErrorPx,
        imu = p.tImuCamera?.let {
            ImuValues(
                it,
                (p.timeOffsetS ?: 0.0) * 1000,
                distanceMeasured == true,
                squareM,
                // Against what this phone reports: a calibration only fits phones of its model.
                deviceParameters?.tImuCamera?.let { own -> degreesApart(it, own) },
            )
        },
    )

    /**
     * How far apart the rotations of two T_imu_camera are, in degrees: the angle of the one turned
     * back by the other, R_a · R_bᵀ, whose trace is the sum of the two rotations' products entry by entry.
     */
    private fun degreesApart(a: List<List<Double>>, b: List<List<Double>>): Double {
        val trace = (0 until 3).sumOf { r -> (0 until 3).sumOf { c -> a[r][c] * b[r][c] } }
        return Math.toDegrees(acos(((trace - 1) / 2).coerceIn(-1.0, 1.0)))
    }

    private fun refreshCalibrations() {
        val fitting = calibrationFiles.list().filterValues(::fitsCamera)
        main.post {
            calibrations = fitting
            dispatch(Event.CalibrationsChanged(fitting.map { (id, c) -> listed(id, c) }.sortedByDescending { it.createdAt }))
        }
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
        if (s.settings.imu) imu.start() else stopImu()
        if (s.settings.gps && locationAccess() == LocationAccess.GRANTED) gps.start() else gps.stop()
    }

    /** Stops the IMU and forgets its samples: a recording mustn't start with old ones. */
    private fun stopImu() {
        imu.stop()
        synchronized(imuHistory) { imuHistory.clear() }
    }

    /**
     * The rate the IMU delivers, measured over its recent samples; null while they're too few, or
     * if none arrived lately.
     */
    private fun measuredImuRateHz(): Double? {
        if (android.os.SystemClock.elapsedRealtime() - imuArrivedMs > 500) return null
        return synchronized(imuHistory) { imuHistory.rateHz() }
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
            if (cameraNow == CameraAccess.GRANTED && current.camera == CameraAccess.DENIED) deviceParameters = readDeviceParameters()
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
                own = deviceParameters?.let { OwnValues(it.intrinsics, it.distortion?.values, it.tImuCamera) } ?: OwnValues(),
            ),
            imu = Measurements.Imu(
                available = imu.available,
                rateHz = (measuredImuRateHz() ?: imu.nominalRateHz)?.let { Math.round(it).toInt() } ?: 0,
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
        private const val KEY_CALIBRATION = "calibration"
        private const val KEY_BOARD_SQUARE = "boardSquareMm"

        /** The longest exposure while the phone is moved about for a calibration: a third of the usual, for a third of the blur. */
        private const val MOVING_EXPOSURE_NS = 3_000_000L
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
