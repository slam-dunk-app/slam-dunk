package io.github.slam_dunk_app.slamdunk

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
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import io.github.slam_dunk_app.calibration.SavedCalibration
import io.github.slam_dunk_app.core.LaptopCode
import io.github.slam_dunk_app.core.Access
import io.github.slam_dunk_app.core.Card
import io.github.slam_dunk_app.core.Laptop
import io.github.slam_dunk_app.core.Sending
import io.github.slam_dunk_app.slamdunk.transfer.CodeScanner
import io.github.slam_dunk_app.slamdunk.transfer.Pairings
import io.github.slam_dunk_app.slamdunk.transfer.Transfer
import io.github.slam_dunk_app.core.AppState
import io.github.slam_dunk_app.core.BOARD_SQUARE_MM
import io.github.slam_dunk_app.core.BoardSquareFrom
import io.github.slam_dunk_app.core.takesBoardSquare
import io.github.slam_dunk_app.core.Calibration
import io.github.slam_dunk_app.core.CalibrationResult
import io.github.slam_dunk_app.core.CalibrationValues
import io.github.slam_dunk_app.core.CameraAccess
import io.github.slam_dunk_app.core.ImuProblem
import io.github.slam_dunk_app.core.calibrationName
import io.github.slam_dunk_app.core.camera
import io.github.slam_dunk_app.core.ImuValues
import io.github.slam_dunk_app.core.Context as StateContext
import io.github.slam_dunk_app.core.Event
import io.github.slam_dunk_app.core.LocationAccess
import io.github.slam_dunk_app.core.Measurements
import io.github.slam_dunk_app.core.OwnValues
import io.github.slam_dunk_app.core.chosenCalibration
import io.github.slam_dunk_app.core.NetworkAccess
import io.github.slam_dunk_app.core.PageId
import io.github.slam_dunk_app.core.Permissions
import io.github.slam_dunk_app.core.Settings as AppSettings
import io.github.slam_dunk_app.core.Timing
import io.github.slam_dunk_app.core.GRIDS
import io.github.slam_dunk_app.core.GridSetting
import io.github.slam_dunk_app.core.exposureMs
import io.github.slam_dunk_app.core.formatMs
import io.github.slam_dunk_app.core.gridInUse
import io.github.slam_dunk_app.core.heldExposureMs
import io.github.slam_dunk_app.core.migrateFrameRate
import io.github.slam_dunk_app.core.ratesFitting
import io.github.slam_dunk_app.core.ExposureChoice
import io.github.slam_dunk_app.core.FrameRateSetting
import io.github.slam_dunk_app.core.choiceInUse
import io.github.slam_dunk_app.core.key
import io.github.slam_dunk_app.core.phoneExposes
import io.github.slam_dunk_app.core.CameraSetting
import io.github.slam_dunk_app.core.Facing
import io.github.slam_dunk_app.core.cameraInUse
import io.github.slam_dunk_app.core.canRecord
import io.github.slam_dunk_app.core.pageOpen
import io.github.slam_dunk_app.core.Text
import io.github.slam_dunk_app.core.usable
import io.github.slam_dunk_app.core.factoryId
import io.github.slam_dunk_app.core.cameraNames
import io.github.slam_dunk_app.core.forgotten
import io.github.slam_dunk_app.core.frameRate
import io.github.slam_dunk_app.core.countryMainsHz
import io.github.slam_dunk_app.core.GridGuess
import io.github.slam_dunk_app.core.guessGrid
import io.github.slam_dunk_app.core.rateInUse
import io.github.slam_dunk_app.core.tokens.Tokens
import io.github.slam_dunk_app.core.update
import io.github.slam_dunk_app.dataset.ImuHistory
import io.github.slam_dunk_app.dataset.RecentRate
import io.github.slam_dunk_app.dataset.RecordingInfo
import io.github.slam_dunk_app.dataset.SizeEstimate
import io.github.slam_dunk_app.slamdunk.calibration.CalibrationFiles
import io.github.slam_dunk_app.slamdunk.calibration.CalibrationSession
import io.github.slam_dunk_app.slamdunk.calibration.Coverage
import io.github.slam_dunk_app.slamdunk.capture.Camera
import io.github.slam_dunk_app.slamdunk.capture.CameraChoice
import io.github.slam_dunk_app.slamdunk.capture.CameraClock
import io.github.slam_dunk_app.slamdunk.capture.CapturedFrame
import io.github.slam_dunk_app.slamdunk.capture.Barometer
import io.github.slam_dunk_app.slamdunk.capture.Gps
import io.github.slam_dunk_app.slamdunk.capture.Magnetometer
import io.github.slam_dunk_app.slamdunk.capture.StreamingSensor
import io.github.slam_dunk_app.slamdunk.capture.Imu
import io.github.slam_dunk_app.slamdunk.recording.Recorder
import io.github.slam_dunk_app.slamdunk.recording.Storage
import io.github.slam_dunk_app.slamdunk.ui.gl.GlassRenderer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.acos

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
    /** Every camera the app can record with; which one does is the state's to say. */
    private val choices: List<CameraChoice> = runCatching { CameraChoice.choose(cameraManager) }
        .onFailure { Log.w(TAG, "can't list the cameras", it) }
        .getOrDefault(emptyList())
    private val deviceModel = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

    /**
     * What the phone itself reports about each camera's lens, by camera id. Android hides these
     * values from an app without the camera permission (CameraCharacteristics.getKeysNeedingPermission),
     * so they are read again once it is granted: after a fresh install the app starts without it.
     */
    @Volatile
    private var ownParameters = readDeviceParameters()

    /** As recordings carry them, and without what the app fills in, as the factory calibration. */
    private class OwnParameters(val device: RecordingInfo.CameraParameters, val factory: RecordingInfo.CameraParameters)

    private fun readDeviceParameters(): Map<String, OwnParameters> = choices.associate { c ->
        val now = runCatching { c.copy(characteristics = cameraManager.getCameraCharacteristics(c.physicalId ?: c.logicalId)) }.getOrDefault(c)
        c.id to OwnParameters(now.deviceParameters(), now.factoryParameters())
    }

    /** What the phone itself reports about the lens of [c], with a rotation to the IMU in any case. */
    private fun deviceParameters(c: CameraChoice?): RecordingInfo.CameraParameters? = c?.let { ownParameters[it.id]?.device }

    /** The factory calibration of [c], as the state knows it. */
    private fun factoryValues(c: CameraChoice?): OwnValues =
        c?.let { ownParameters[it.id]?.factory }?.let { OwnValues(it.intrinsics, it.distortion?.values, it.tImuCamera) } ?: OwnValues()

    /** How far the camera's images are turned from upright, in degrees clockwise. */
    val cameraRotation: Int
        get() = (calibrationChoice ?: choice)?.characteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0

    /** The camera open now; read on the camera thread, to drop frames of one being replaced. */
    @Volatile
    private var camera: Camera? = null

    /** The camera the recording in progress started with; set on the main thread. */
    @Volatile
    private var recordingChoice: CameraChoice? = null

    /** The recording fixes its exposure; frames taken before that are left out (camera thread reads it). */
    @Volatile private var fixedRecording = false
    private val skippedUnfixed = java.util.concurrent.atomic.AtomicInteger()

    /** When the fixed recording started, and whether a fixed frame has come since (camera thread). */
    @Volatile private var fixingSinceMs = 0L
    @Volatile private var fixedFrameSeen = false

    /** The recording stopped without a fixed frame: it has no images, so it's deleted. */
    private val discardRecording = java.util.concurrent.atomic.AtomicBoolean()

    /** A camera is being released before another opens (main thread). */
    private var cameraClosing = false

    /** The grid of the mobile network's country, looked up when the app becomes visible. */
    private var countryGrid: Int? = null

    /**
     * The grid whose flicker a camera reported; it stays until one reports the other (behaviour.md,
     * "Power grid"). Main thread; not changed during a recording.
     */
    private var cameraGrid: Int? = null

    /** The local power grid guessed from the two. */
    private val gridGuess: GridGuess
        get() = guessGrid(cameraGrid, countryGrid)

    /** The grid in Hz guessed. */
    private val mains: Int
        get() = gridGuess.mainsHz

    /**
     * Rates that failed their check, by camera id (fewer frames than asked), until the app is
     * updated (behaviour.md, "Frame rate").
     */
    private var failedRates: Map<String, Set<Int>> = choices.associate { c ->
        c.id to prefs.getString(failedRatesKey(c.id), null).orEmpty().split(',').mapNotNull { it.toIntOrNull() }.toSet()
    }
    private var cameraTexture: SurfaceTexture? = null
    @Volatile
    private var cameraClock = CameraClock.UNKNOWN

    // Declared before [state], whose first measure() reads them.
    /** The last readout time a frame reported: it stays while the camera restarts. */
    private var readoutMs: Double? = null

    /** The stabilisation the last results showed: it stays while the camera restarts. */
    private var stabilisationSeen = Measurements.Stabilisation.UNKNOWN

    /** The distortion correction the last results showed: it stays while the camera restarts. */
    private var distortionCorrectionSeen = Measurements.DistortionCorrection.UNKNOWN

    /** The edge enhancement the last results showed: it stays while the camera restarts. */
    private var edgeEnhancementSeen = Measurements.EdgeEnhancement.UNKNOWN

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
    private val magnetometer = Magnetometer(context.getSystemService(SensorManager::class.java)) { recorder?.sensor(it) }
    private val barometer = Barometer(context.getSystemService(SensorManager::class.java)) { recorder?.sensor(it) }

    @Volatile
    private var recorder: Recorder? = null

    private val calibrationFiles = CalibrationFiles(File(storage.root.parentFile, CalibrationFiles.FOLDER))

    /** The saved calibrations that fit one of the cameras, by id; main thread only. */
    private var calibrations = emptyMap<String, SavedCalibration>()

    /**
     * The run of a calibration, from Start until its result is saved or dropped; the camera's
     * frames go to it instead of a recorder.
     */
    @Volatile
    private var calibrationSession: CalibrationSession? = null

    /** The camera the calibration in progress started with, until its result is saved or dropped. */
    @Volatile
    private var calibrationChoice: CameraChoice? = null

    /**
     * The state's camera being calibrated, which stands in for the one the settings give. Kept
     * here too for [choiceFor], which the state's initial value already needs. Main thread only.
     */
    private var calibrationCamera: String? = null

    /** The camera that couldn't be opened or was lost, until one opens again. Main thread only. */
    private var lostCamera: String? = null

    /** A tap on the record button waits for the camera's clock; [clockWaited] while it is carried out. Main thread only. */
    private var shutterWaits = false
    private var clockWaited = false

    /** The saved calibrations have been read since the app started. Main thread only. */
    private var calibrationsListed = false

    /** The camera last opened, by id: what its results showed says nothing about another. Main thread only. */
    private var openedCamera: String? = null

    /** A calibration is being written to its file. Main thread only. */
    private var saving = false

    /** The calibration worked out last, until it is saved; main thread only. */
    private var computed: CalibrationSession.Computed? = null

    /** Where the board was seen while calibrating, for the screen to draw. */
    val coverage = mutableStateOf<Coverage?>(null)
    private val thumbnail = java.util.concurrent.atomic.AtomicReference<Bitmap?>(null)
    private val recordingFrames = AtomicInteger()

    private var started = false
    private var lastMeasure = 0L
    /**
     * Learned from earlier recordings, one for lossless images and one for JPEG; updated on the
     * storage thread when one finishes.
     */
    @Volatile
    private var losslessEstimate = SizeEstimate.parse(prefs.getString(KEY_SIZE_ESTIMATE, null), jpeg = false)

    @Volatile
    private var jpegEstimate = SizeEstimate.parse(prefs.getString(KEY_SIZE_ESTIMATE_JPEG, null), jpeg = true)

    /** Whether the recording in progress stores JPEG images; main thread only. */
    private var recordingJpeg = true

    /** The recording in progress's own rate; main thread only. */
    private var recentRate: RecentRate? = null

    // Sending to laptops (behaviour.md, "Laptops"): the server lives for the whole process.
    private val transfer = Transfer.also { it.init(context) }

    /** Pairing codes seen in the feed, by laptop id: Pair uses the one the card offers. */
    private val codes = HashMap<String, Pairings.Code>()

    /** The feed may be searched for pairing codes: the main screen, not recording. */
    @Volatile private var scanning = false
    private val scanner = CodeScanner { code ->
        main.post {
            codes[code.hub] = code
            dispatch(Event.CodeSeen(LaptopCode(code.hub, code.name)))
        }
    }

    /** A pairing link opened the app (the hub's code, scanned with the camera app): offer it. */
    fun opened(link: String) {
        val code = Pairings.parse(link) ?: return
        codes[code.hub] = code
        dispatch(Event.CodeOpened(LaptopCode(code.hub, code.name)))
    }

    /**
     * Whether the system may still show its local network dialog; set by the activity, which
     * knows. Asked only while the permission is missing.
     * Declared before [state], whose initial value already asks it.
     */
    var localNetworkAskable: () -> Boolean = { true }

    val state = run {
        val settings = AppSettings(
            imu = prefs.getBoolean(KEY_IMU, true),
            gps = prefs.getBoolean(KEY_GPS, true),
            magnetometer = prefs.getBoolean(KEY_MAGNETOMETER, true),
            barometer = prefs.getBoolean(KEY_BAROMETER, true),
            frameRate = loadFrameRate(),
            camera = loadCamera(),
            exposure = loadExposure(),
            grid = loadGrid(),
            losslessImages = prefs.getBoolean(KEY_LOSSLESS_IMAGES, false),
            calibrations = loadCalibrationChoices(),
            boardSquareMm = prefs.getString(KEY_BOARD_SQUARE, null)?.toDoubleOrNull() ?: BOARD_SQUARE_MM,
            calibrationWithImu = prefs.getBoolean(KEY_CALIBRATION_WITH_IMU, true),
            boardSquareFrom = loadBoardSquareFrom(),
        )
        mutableStateOf(
            AppState(
                permissions = Permissions(cameraAccess(), Access.GRANTED, locationAccess(), localNetworkAccess()),
                settings = settings,
                measurements = measure(settings),
                recordings = emptyList(),
                laptops = transfer.laptops(),
            ),
        )
    }

    /** Monotonic ms, the clock of the state's times (frames use the same: System.nanoTime). */
    fun now(): Double = System.nanoTime() / 1e6

    fun dispatch(e: Event) {
        if (e is Event.TapShutter && waitsForClock()) return
        // A recording keeps its grid: take the camera's latest report before one starts.
        if (e is Event.TapShutter && state.value.recording == null && followFlicker()) dispatch(Event.Measured(measure()))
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
        calibrationCamera = after.calibrationCamera
        scanning = after.recording == null && after.page == null
        effects(before, after)
        followCamera()
    }

    /**
     * Whether a tap that starts a recording waits for what goes into it from its start: the clock of
     * a camera that just opened, without which there would be no other sensors (startRecording),
     * and, as the app starts, the saved calibrations. It is carried out then, or after
     * [CLOCK_WAIT_MS] in any case. That a page was opened meanwhile, or something else started,
     * drops it.
     */
    private fun waitsForClock(): Boolean {
        val s = state.value
        if (readyToRecord() || clockWaited || s.recording != null || s.calibrating != null || !s.canRecord()) return false
        if (!shutterWaits) {
            shutterWaits = true
            main.postDelayed(endClockWait, CLOCK_WAIT_MS)
        }
        return true
    }

    private fun readyToRecord() = cameraClock != CameraClock.UNKNOWN && calibrationsListed

    private val endClockWait = Runnable { shutterAfterClock(inAnyCase = true) }

    /** Carries out the tap on the record button that waited, if one did and nothing is missing now. */
    private fun shutterAfterClock(inAnyCase: Boolean = false) {
        if (!shutterWaits || !(inAnyCase || readyToRecord())) return
        shutterWaits = false
        main.removeCallbacks(endClockWait)
        val s = state.value
        if (!started || s.pageOpen() || s.recording != null || s.calibrating != null) return
        clockWaited = true
        dispatch(Event.TapShutter)
        clockWaited = false
    }

    private fun effects(before: AppState, after: AppState) {
        // Nothing is sent while recording (behaviour.md, "Laptops").
        if ((before.recording == null) != (after.recording == null)) transfer.recording = after.recording != null
        // From the page that starts a calibration until it is saved or given up: laptops show the board.
        transfer.calibrating = after.page?.id == PageId.NEW_CALIBRATION || after.calibrating != null || after.calibrationResult != null
        if (!transfer.calibrating) hubBoard = null
        for (gone in before.laptops.map { it.id } - after.laptops.map { it.id }.toSet()) transfer.remove(gone)
        // The state started pairing (with network access): the key the user tapped on goes to the
        // transfer. Never one seen later: another code with the same id could have replaced it.
        val card = after.card
        // The request lapsed or went to another laptop: its code is never used later.
        if (before.pendingPair != null && after.pendingPair == null && card?.kind != Card.Kind.WAITING) chosen = null
        if (card?.kind == Card.Kind.WAITING && card.id != before.card?.id) {
            val code = chosen?.takeIf { it.hub == card.laptop?.id }
            chosen = null
            if (code != null) {
                transfer.pair(code)
                main.post { dispatch(Event.LaptopsChanged(transfer.laptops())) }
            }
        }
        val r = after.recording
        if (before.recording == null && r != null) startRecording(r.id, r.cameraId)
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
                putBoolean(KEY_IMU, after.settings.imu).putBoolean(KEY_GPS, after.settings.gps)
                putBoolean(KEY_MAGNETOMETER, after.settings.magnetometer).putBoolean(KEY_BAROMETER, after.settings.barometer)
                putString(KEY_FRAME_RATE, (after.settings.frameRate as? FrameRateSetting.Manual)?.fps?.toString() ?: "auto")
                when (val c = after.settings.camera) {
                    CameraSetting.Auto -> remove(KEY_CAMERA_ID).remove(KEY_CAMERA_NAME)
                    is CameraSetting.Chosen -> putString(KEY_CAMERA_ID, c.id).putString(KEY_CAMERA_NAME, c.name)
                }
                for (c in before.settings.calibrations.keys - after.settings.calibrations.keys) remove(KEY_CALIBRATION_OF + c)
                for ((c, id) in after.settings.calibrations) putString(KEY_CALIBRATION_OF + c, id)
                putBoolean(KEY_CALIBRATION_WITH_IMU, after.settings.calibrationWithImu)
                putString(KEY_BOARD_SQUARE, after.settings.boardSquareMm.toString())
                putString(KEY_BOARD_FROM, after.settings.boardSquareFrom.name)
                // The choice alone; the switch of earlier versions is folded into it (loadExposure).
                remove(KEY_EXPOSURE_AUTO).putString(KEY_EXPOSURE_CHOICE, after.settings.exposure.key)
                putString(KEY_GRID, (after.settings.grid as? GridSetting.Set)?.mainsHz?.toString() ?: "auto")
                putBoolean(KEY_LOSSLESS_IMAGES, after.settings.losslessImages)
            }
            applySensors()
        }
        val calibrating = after.calibrating
        if (before.calibrating == null && calibrating != null && calibrating.redoOf == null) startCalibrating()
        val moving = calibrating?.moving == true
        if (moving != (before.calibrating?.moving == true)) {
            if (moving) calibrationSession?.startMoving()
            // The board must stay sharp while the phone moves. Only where the app holds the exposure
            // time: the phone's own auto-exposure can't be told to.
            camera?.let { cam ->
                heldExposureNs(cam.choice, after.settings)?.let { held ->
                    cam.setExposureTime(if (moving) minOf(MOVING_EXPOSURE_NS, held) else held)
                }
            }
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
        transfer.listener = transferEvents
        countryGrid = countryMainsHz(networkCountry())
        val current = choices.map { failedRatesKey(it.id) }.toSet()
        prefs.all.keys.filter { it.startsWith("failedRates:") && it !in current }.forEach { key -> prefs.edit { remove(key) } }
        dispatch(Event.Measured(measure()))
        refreshPermissions()
        applySensors()
        openCamera()
        val undoable = state.value.deleted?.recording?.id
        io.execute {
            // First, because a recording carries the chosen one as soon as it starts.
            refreshCalibrations()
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
        if (state.value.recording != null || state.value.calibrating != null) dispatch(Event.AppClosed)
        camera?.close()
        camera = null
        stopImu()
        gps.stop()
        magnetometer.stop()
        barometer.stop()
        main.removeCallbacks(ticker)
        main.removeCallbacks(endClockWait)
        shutterWaits = false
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
            // Every tick, so a recording started right after the camera's report has its grid.
            if (followFlicker()) dispatch(Event.Measured(measure()))
            val t = android.os.SystemClock.elapsedRealtime()
            if (t - lastMeasure >= 1000) {
                lastMeasure = t
                refreshPermissions()
                recorder?.let { r -> recentRate?.add(t, r.bytesWritten) }
                checkFrameRate()
                dispatch(Event.Measured(measure()))
                watchStorage()
            }
            if (started) main.postDelayed(this, TICK_MS)
        }
    }

    // Camera

    /** The camera that records now, or would with [settings], or is being calibrated: the state's camera in use. */
    private fun choiceFor(settings: AppSettings): CameraChoice? {
        recordingChoice?.let { return it }
        val all = devices()
        val id = (all.firstOrNull { it.id == calibrationCamera && usable(it) } ?: cameraInUse(settings.camera, all))?.id ?: return null
        return choices.firstOrNull { it.id == id }
    }

    private val choice: CameraChoice?
        get() = choiceFor(state.value.settings)

    /** The cameras as the state knows them, with the rates each can do now. */
    private fun devices() = choices.map {
        it.device(availableRates(it), if (it.manualFrameDuration) availableAutoRates(it) else null).copy(own = factoryValues(it))
    }

    /** With [settings], the exposure time the app holds, in ms; null where the phone exposes. */
    private fun heldMs(c: CameraChoice, settings: AppSettings): Double? =
        heldExposureMs(settings.exposure, c.manualFrameDuration, gridInUse(settings.grid, mains))

    /** Likewise in ns, as Camera2 takes it. */
    private fun heldExposureNs(c: CameraChoice, settings: AppSettings): Long? =
        heldMs(c, settings)?.let { Math.round(it * 1_000_000) }

    private fun openCamera() {
        if (!started || camera != null || cameraClosing) return
        val texture = cameraTexture ?: return
        val c = choice ?: return
        if (cameraAccess() == CameraAccess.DENIED) return
        // Before Android 13, the system mirrors a front camera's preview; the renderer undoes it.
        renderer.setCameraSize(c.size.width, c.size.height, mirrored = c.facing == Facing.FRONT && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)
        // A camera that can do none of the rates still shows its feed; it just can't record.
        val fps = state.value.frameRate() ?: c.aeRates.lastOrNull() ?: 30
        // Callbacks from a camera that has since been replaced (main thread) are ignored.
        lateinit var cam: Camera
        cam = Camera(cameraManager, c, fps, heldExposureNs(c, state.value.settings), object : Camera.Listener {
            override fun onOpened() {
                main.post { if (camera === cam) dispatch(Event.PermissionsChanged(camera = CameraAccess.GRANTED)) }
            }

            override fun onFrame(frame: CapturedFrame) = onCameraFrame(cam, frame)

            override fun onClosed(inUse: Boolean, error: Boolean) {
                main.post {
                    if (camera !== cam) return@post
                    camera?.close()
                    camera = null
                    lostCamera = c.id
                    if (started) dispatch(Event.PermissionsChanged(camera = if (cameraAccess() == CameraAccess.DENIED) CameraAccess.DENIED else CameraAccess.BUSY))
                }
            }

            override fun onClock(clock: CameraClock) {
                main.post {
                    if (camera !== cam) return@post
                    cameraClock = clock
                    dispatch(Event.Measured(measure()))
                    shutterAfterClock()
                }
            }
        })
        if (openedCamera != c.id) {
            readoutMs = null
            stabilisationSeen = Measurements.Stabilisation.UNKNOWN
            distortionCorrectionSeen = Measurements.DistortionCorrection.UNKNOWN
            edgeEnhancementSeen = Measurements.EdgeEnhancement.UNKNOWN
        }
        openedCamera = c.id
        // Each one that opens tells its clock anew.
        cameraClock = CameraClock.UNKNOWN
        camera = cam
        lostCamera = null
        // A fixed recording that started while the camera restarted.
        if (state.value.recording != null && fixedRecording) cam.lockExposure(true)
        if (state.value.recording != null) cam.lockWhiteBalance(true)
        cam.open(texture)
    }

    /**
     * The camera in use runs at the rate in use: when either changes, it restarts with the new
     * ones. Not during a recording, which keeps its camera and rate; they follow when it stops.
     */
    private fun followCamera() {
        val cam = camera
        if (cam == null) {
            // One that couldn't be opened, or was lost, doesn't keep another from opening: as the one
            // in use again after one that was to be calibrated.
            if (lostCamera != null && choice?.id != lostCamera) openCamera()
            return
        }
        val s = state.value
        // Nor during a calibration, whose views are all of one camera.
        if (s.recording != null || s.calibrating != null) return
        val want = choice ?: return
        val sameCamera = cam.choice.id == want.id
        val held = heldExposureNs(want, s.settings)
        // Who exposes decides how the camera runs: switching restarts it, a new time doesn't.
        if (sameCamera && (s.frameRate() == null || cam.fps == s.frameRate()) && cam.phoneExposes == (held == null)) {
            held?.let(cam::setExposureTime)
            return
        }
        camera = null
        // The new one opens once the old one is released, or the phone may refuse it as in use.
        cameraClosing = true
        cam.close {
            main.post {
                cameraClosing = false
                openCamera()
                dispatch(Event.Measured(measure()))
            }
        }
    }

    /**
     * A rate the camera delivers clearly fewer frames at than asked (below 95 % over 3 s, on the
     * preview) counts as unavailable from then on; the next one in the fallback order takes over.
     */
    private fun checkFrameRate() {
        val cam = camera ?: return
        if (state.value.recording != null || state.value.calibrating != null) return
        val measured = cam.measuredFps() ?: return
        if (measured >= cam.fps * FRAME_RATE_SHORTFALL) return
        val id = cam.choice.id
        Log.w(TAG, "camera $id delivers %.1f of %d fps: rate unavailable".format(java.util.Locale.ROOT, measured, cam.fps))
        val failed = failedRates[id].orEmpty() + cam.fps
        failedRates = failedRates + (id to failed)
        prefs.edit { putString(failedRatesKey(id), failed.sorted().joinToString(",")) }
        dispatch(Event.Measured(measure()))
    }

    private fun failedRatesKey(id: String) = "failedRates:$id:${BuildConfig.VERSION_CODE}"

    /** The rates a camera can do: what it reports, less those that failed their check. */
    private fun availableRates(c: CameraChoice): List<Int> = c.frameRates.filter { it !in failedRates[c.id].orEmpty() }

    /** Likewise while the camera's own auto-exposure runs it. */
    private fun availableAutoRates(c: CameraChoice): List<Int> = c.autoRates.filter { it !in failedRates[c.id].orEmpty() }

    /** The rates a camera can do with [settings]' exposure. */
    private fun ratesFor(c: CameraChoice, settings: AppSettings): List<Int> =
        if (c.manualFrameDuration && phoneExposes(settings.exposure, true)) availableAutoRates(c) else availableRates(c)

    /** The rate the camera runs at, or would with [settings]. */
    private fun rateNow(settings: AppSettings): Int =
        camera?.fps ?: choiceFor(settings)?.let { rateInUse(settings.frameRate, ratesFitting(ratesFor(it, settings), heldMs(it, settings))) } ?: DEFAULT_FPS

    /**
     * The country of the mobile network the phone is on, for the power grid, as ISO 3166 alpha-2;
     * null without one (no SIM, airplane mode, no coverage).
     */
    private fun networkCountry(): String? {
        val phone = context.getSystemService(android.telephony.TelephonyManager::class.java)
        return runCatching { phone?.networkCountryIso }.getOrNull()?.takeIf { it.length == 2 }
    }

    /**
     * Takes the grid whose flicker the camera reported, if another, and says whether it did: the
     * exposure times follow once the state has it (followCamera). Not during a recording, which
     * keeps its grid.
     */
    private fun followFlicker(): Boolean {
        if (state.value.recording != null || recorder != null) return false
        val seen = camera?.flicker ?: return false
        if (seen == cameraGrid) return false
        cameraGrid = seen
        return true
    }

    /** A manual rate, also as stored by earlier versions (25 and 50 fps become 30 and 60). */
    private fun loadFrameRate(): FrameRateSetting =
        prefs.getString(KEY_FRAME_RATE, null)?.toIntOrNull()?.let(::migrateFrameRate)
            ?.let { FrameRateSetting.Manual(it) } ?: FrameRateSetting.Auto

    /**
     * The exposure, also as stored by earlier versions: with an Automatic exposure switch (on
     * becomes Adaptive), or in ms (5 and 10 ms become one period, 20 ms two).
     */
    private fun loadExposure(): ExposureChoice = ExposureChoice.load(
        prefs.getString(KEY_EXPOSURE_CHOICE, null),
        if (prefs.contains(KEY_EXPOSURE_AUTO)) prefs.getBoolean(KEY_EXPOSURE_AUTO, false) else null,
    )

    private fun loadGrid(): GridSetting =
        prefs.getString(KEY_GRID, null)?.toIntOrNull()?.takeIf { it in GRIDS }?.let { GridSetting.Set(it) } ?: GridSetting.Auto

    /**
     * As recording.yaml names it (behaviour.md, "Exposure"): automatic, at_start, or the time in
     * ms, to a tenth (10, 8.3).
     */
    private fun exposureName(e: ExposureChoice, manual: Boolean, fixed: Boolean, mainsHz: Int): Any = when {
        // Locked on a camera whose auto-exposure can't be locked adjusts throughout.
        e == ExposureChoice.Adaptive || !fixed -> "automatic"
        else -> when (val c = choiceInUse(e, manual)) {
            ExposureChoice.Adaptive -> "automatic"
            ExposureChoice.AtStart -> "at_start"
            is ExposureChoice.Periods -> formatMs(exposureMs(c, mainsHz)).let { it.toIntOrNull() ?: it.toDouble() }
        }
    }

    /** The calibration chosen for each camera, by the camera's id. */
    private fun loadCalibrationChoices(): Map<String, String> =
        prefs.all.entries.mapNotNull { (key, id) -> if (key.startsWith(KEY_CALIBRATION_OF) && id is String) key.removePrefix(KEY_CALIBRATION_OF) to id else null }.toMap()

    private fun loadCamera(): CameraSetting {
        val id = prefs.getString(KEY_CAMERA_ID, null) ?: return CameraSetting.Auto
        val name = prefs.getString(KEY_CAMERA_NAME, null) ?: return CameraSetting.Auto
        return CameraSetting.Chosen(id, name)
    }

    private fun onCameraFrame(from: Camera, frame: CapturedFrame) {
        calibrationSession?.let {
            // Only the open camera's frames: one being replaced may still deliver a few.
            return if (from === camera) it.frame(frame) else frame.release()
        }
        val r = recorder
        // Only the open camera's frames, and only of the camera the recording started with: one
        // being replaced may still deliver a few (behaviour.md, "Camera").
        if (r == null || from !== camera || from.choice.id != recordingChoice?.id) {
            // On the main screen, the feed is searched for a laptop's pairing code.
            if (r == null && scanning && from === camera) scanner.offer(frame.data, frame.width, frame.height)
            frame.release()
            return
        }
        // Frames still in flight from before the exposure was fixed aren't part of a fixed
        // recording, nor any other unfixed frame: should the fixing not show, it's asked again.
        if (fixedRecording && !frame.exposureFixed) {
            // None fixed in time: the recording stops, with nothing saved (behaviour.md, "Exposure").
            val waited = android.os.SystemClock.elapsedRealtime() - fixingSinceMs
            if (!fixedFrameSeen && waited > FIXING_TIMEOUT_MS && discardRecording.compareAndSet(false, true)) {
                Log.e(TAG, "exposure not fixed after $waited ms: recording stops")
                main.post { if (state.value.recording != null) dispatch(Event.ExposureNotFixed) }
            } else if (skippedUnfixed.incrementAndGet() % MAX_UNFIXED_FRAMES == 0) {
                Log.w(TAG, "exposure not fixed after ${skippedUnfixed.get()} frames: asking again")
                from.lockExposure(true, again = true)
            }
            frame.release()
            return
        }
        fixedFrameSeen = true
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
        val rotation = (recordingChoice ?: choice)?.characteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        return if (rotation == 0) bitmap else Bitmap.createBitmap(bitmap, 0, 0, n, n, Matrix().apply { postRotate(rotation.toFloat()) }, true)
    }

    // Recording

    private fun startRecording(id: String, cameraId: String?) {
        val c = choices.firstOrNull { it.id == cameraId } ?: return
        recordingChoice = c
        val s = state.value
        // Fixed from the first frame (behaviour.md, "Exposure"), unless Adaptive or it can't be.
        skippedUnfixed.set(0)
        fixedFrameSeen = false
        discardRecording.set(false)
        fixingSinceMs = android.os.SystemClock.elapsedRealtime()
        // From the setting and the camera recorded, not the camera open now: it may be restarting
        // (openCamera fixes the new one).
        val phone = phoneExposes(s.settings.exposure, c.manualFrameDuration)
        fixedRecording = s.settings.exposure != ExposureChoice.Adaptive && c.canFix(phone)
        if (fixedRecording) camera?.lockExposure(true)
        camera?.lockWhiteBalance(true)
        // The other sensors only on the camera's clock: known to be boot time, or converted to it.
        // While the camera's clock is still being determined (its first frames), the camera only.
        val oneClock = cameraClock == CameraClock.BOOT_TIME || cameraClock == CameraClock.CONVERTED
        val withImu = oneClock && s.settings.imu && imu.available
        val withGps = oneClock && s.settings.gps && locationAccess() == LocationAccess.GRANTED
        val withMagnetometer = oneClock && s.settings.magnetometer && magnetometer.available
        val withBarometer = oneClock && s.settings.barometer && barometer.available
        // Measured before the recording starts, so the header can be written (or sent) first.
        val measuredRate = measuredImuRateHz()
        val nominalRate = imu.nominalRateHz
        val calibration = s.chosenCalibration()?.let { calibrations[it.id] }
        val own = deviceParameters(c)
        // A phone that reports no intrinsics, and no calibration chosen: a rough estimate goes with
        // the recording, so that a backend has more to start from than the image's size.
        val estimate = if (own?.intrinsics == null && calibration == null) c.estimatedIntrinsics() else null
        // JPEG unless lossless is asked for (dataset-format.md, "Images").
        val jpegQuality = if (s.settings.losslessImages) null else JPEG_QUALITY
        recordingJpeg = jpegQuality != null
        val info = RecordingInfo(
            device = RecordingInfo.Device(
                model = deviceModel,
                platform = "android ${Build.VERSION.RELEASE}",
                recorder = "$RECORDER ${BuildConfig.VERSION_NAME}",
            ),
            camera = RecordingInfo.Camera(
                id = c.datasetId,
                facing = if (c.facing == Facing.FRONT) RecordingInfo.Facing.FRONT else RecordingInfo.Facing.BACK,
                // Documented for CaptureResult.SENSOR_TIMESTAMP.
                timestampRefersTo = RecordingInfo.TimestampRefersTo.START_OF_EXPOSURE,
                jpegQuality = jpegQuality,
                device = if (estimate != null) (own ?: RecordingInfo.CameraParameters()).copy(intrinsics = estimate) else own,
                calibration = calibration?.parameters,
            ),
            imu = if (withImu) RecordingInfo.Imu(rateHz = (measuredRate ?: nominalRate)?.let { Math.round(it * 10) / 10.0 }, biasCorrected = !imu.raw) else null,
            // Nominal rates for now; replaced by the rates delivered when the recording finishes.
            magnetometer = if (withMagnetometer) RecordingInfo.Magnetometer(rateHz = magnetometer.nominalRateHz?.let { Math.round(it * 10) / 10.0 }, biasCorrected = !magnetometer.raw) else null,
            barometer = if (withBarometer) RecordingInfo.Barometer(rateHz = barometer.nominalRateHz?.let { Math.round(it * 10) / 10.0 }) else null,
            extra = mapOf(
                "recorder" to mapOf(
                    "camera_size" to listOf(c.size.width, c.size.height),
                    "frame_rate_hz" to camera?.fps,
                    "frame_rate_measured_hz" to camera?.measuredFps()?.let { Math.round(it * 10) / 10.0 },
                    "camera_clock" to cameraClock.name.lowercase(),
                    "imu_sensor" to imu.description(),
                    "imu_nominal_rate_hz" to nominalRate?.let { Math.round(it * 10) / 10.0 },
                    "imu_rate" to if (measuredRate != null) "measured" else "nominal",
                    "magnetometer_sensor" to magnetometer.description(),
                    "barometer_sensor" to barometer.description(),
                    "exposure" to exposureName(s.settings.exposure, c.manualFrameDuration, fixedRecording, gridInUse(s.settings.grid, mains)),
                    "power_grid_hz" to gridInUse(s.settings.grid, mains),
                    "power_grid" to if (s.settings.grid == GridSetting.Auto) "automatic" else "set",
                    "power_grid_guess" to gridGuess.source.key,
                    "manual_exposure" to !phone,
                    "stabilisation" to stabilisation(c).name.lowercase(),
                    "distortion_correction" to distortionCorrection(c).name.lowercase(),
                    "edge_enhancement" to edgeEnhancement(c).name.lowercase(),
                    "white_balance" to whiteBalance(c).name.lowercase(),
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
                            "views" to it.views.takeIf { v -> v > 0 },
                            "test_error_px" to it.testErrorPx,
                            "imu_distance_measured" to it.imuDistanceMeasured,
                        ).filterValues { v -> v != null }
                    } ?: mapOf("source" to if (own?.intrinsics != null) "phone" else if (estimate != null) "estimate" else "none")
                    ),
            ),
        )
        recordingFrames.set(0)
        thumbnail.set(null)
        recentRate = RecentRate()
        try {
            // What the camera reported last, for the calibration's time offset until the frames tell (Recorder).
            val readoutS = (camera?.readoutMs ?: readoutMs)?.let { it / 1e3 }
            val r = Recorder(storage.dir(id), info, withImu, withGps, withMagnetometer, withBarometer, jpegQuality, RECORDER, camera?.exposureS, readoutS) { error ->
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
        fixedRecording = false
        camera?.lockExposure(false)
        camera?.lockWhiteBalance(false)
        val c = recordingChoice
        recordingChoice = null
        val r = recorder ?: return
        recorder = null
        recentRate = null
        val thumb = thumbnail.getAndSet(null)
        val discard = discardRecording.get()
        val jpeg = recordingJpeg
        io.execute {
            val result = runCatching { r.finish({ imu.lastSampleNs }, emptyMap()) }.getOrNull()
            if (discard) {
                storage.trash(id)
                storage.purge(id)
                refreshRecordings()
                return@execute
            }
            if (result == null) {
                // Writing failed: keep what reached the disk.
                storage.recoverUnfinished()
            } else {
                val size = c?.size
                if (size != null && jpeg) {
                    jpegEstimate = jpegEstimate.learn(result.summary, size.width, size.height)
                    prefs.edit { putString(KEY_SIZE_ESTIMATE_JPEG, jpegEstimate.serialize()).remove(KEY_DATA_RATE_OLD) }
                } else if (size != null) {
                    losslessEstimate = losslessEstimate.learn(result.summary, size.width, size.height)
                    prefs.edit { putString(KEY_SIZE_ESTIMATE, losslessEstimate.serialize()).remove(KEY_DATA_RATE_OLD) }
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
    private fun dataRate(settings: AppSettings = state.value.settings): Double {
        val c = choiceFor(settings) ?: return FALLBACK_DATA_RATE
        // While recording, as that recording stores its images; otherwise as the next one would.
        val jpeg = if (recorder != null) recordingJpeg else !settings.losslessImages
        val estimate = if (jpeg) jpegEstimate else losslessEstimate
        val planned = estimate.bytesPerSecond(c.size.width, c.size.height, rateNow(settings).toDouble())
        val recent = if (recorder != null) recentRate?.bytesPerSecond() else null
        return maxOf(planned, recent ?: 0.0)
    }

    private fun refreshRecordings() {
        val list = storage.list().map { it.copy(onLaptops = transfer.pairings.receivedBy(it.id)) }
        main.post { dispatch(Event.RecordingsChanged(list)) }
    }

    // Calibration

    private fun startCalibrating() {
        val c = choice ?: return
        calibrationChoice = c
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
        session.compute(deviceParameters(calibrationChoice), state.value.settings.boardSquareMm / 1000) { result ->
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
                                values(calibrationChoice, it.parameters, it.views, it.testViews, it.errorPx, it.distanceMeasured, it.squareM), it.moved,
                                it.imuProblem?.let { problem -> ImuProblem.valueOf(problem.name) },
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
        errorPx, testErrorPx, testViews, views, ownErrorPx, moved, null, other.squareM, other.spline, other.distanceMeasured,
    )

    private fun endCalibration() {
        calibrationSession?.close()
        calibrationSession = null
        calibrationChoice = null
        computed = null
        coverage.value = null
    }

    /** Saves the calibration that was just worked out under [name]. */
    fun saveCalibration(name: String) {
        val c = calibrationChoice ?: choice ?: return
        val shown = state.value.calibrationResult ?: return
        val result = computed ?: return
        // A second tap on Save, before the first has shown.
        if (saving) return
        saving = true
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
                gyroResidual = result.spline?.gyroRms?.let { Math.round(it * 1e4) / 1e4 },
                boardSquareM = result.squareM,
            ),
        )
    }

    /** Takes in the file at [uri], if it is a calibration of a camera of this phone. */
    fun importCalibration(uri: Uri) {
        // Not on the storage thread: a file in a cloud can take long, and a recording finishes there.
        thread(name = "import") {
            val calibration = runCatching {
                // The picker offers other files too, of any size, which a calibration never is.
                context.contentResolver.openInputStream(uri)?.use { it.readAtMost(MAX_CALIBRATION_BYTES) }
                    ?.decodeToString()?.let(SavedCalibration::parse)
            }.getOrNull()
            main.post {
                if (calibration != null && cameraOf(calibration) != null) {
                    store(calibration, imported = true)
                } else if (!calibrationUnderWay()) {
                    dispatch(Event.ImportFailed)
                }
            }
        }
    }

    /** A calibration is being made, or its result isn't saved yet. */
    private fun calibrationUnderWay() = state.value.let { it.calibrating != null || it.calibrationResult != null }

    /** Saves [calibration] in a file, unless one has it already (imported again), and lists and chooses it. */
    private fun store(calibration: SavedCalibration, imported: Boolean = false) {
        io.execute {
            val (id, saved) = runCatching {
                calibrationFiles.list().entries.firstOrNull { calibration.sameAs(it.value) }?.toPair()
                    ?: (calibrationFiles.save(calibration, System.currentTimeMillis()) to calibration)
            }
                .onFailure { Log.e(TAG, "can't save the calibration", it) }
                .getOrNull() ?: run {
                if (!imported) main.post { saving = false }
                return@execute
            }
            main.post {
                if (!imported) saving = false
                // A slow import doesn't push aside the calibration begun since: it is only listed.
                if (imported && calibrationUnderWay()) {
                    io.execute { refreshCalibrations() }
                    return@post
                }
                calibrations += id to saved
                listed(id, saved)?.let { dispatch(Event.CalibrationSaved(it)) }
            }
        }
    }

    /**
     * Hands a saved calibration's file to [launch] for the share sheet, or the factory calibration's
     * of the camera that [id] names ([factoryId]).
     */
    fun shareCalibration(id: String, launch: (android.content.Intent) -> Unit) {
        val calibration = calibrations[id] ?: choices.firstOrNull { factoryId(it.id) == id }?.let(::factoryCalibration) ?: return
        io.execute {
            val intent = runCatching { calibrationFiles.shareIntent(context, calibration) }
                .onFailure { Log.e(TAG, "can't share the calibration", it) }
                .getOrNull() ?: return@execute
            main.post { launch(intent) }
        }
    }

    /** The factory calibration of [c] as a calibration file holds it: only what the phone really reports. */
    private fun factoryCalibration(c: CameraChoice): SavedCalibration? {
        val p = ownParameters[c.id]?.factory?.takeIf { it.intrinsics != null && it.distortion != null } ?: return null
        val camera = cameraNames(state.value.measurements.cameras)[c.id] ?: c.datasetId
        return SavedCalibration(
            name = "${Text.FACTORY}, $deviceModel, $camera",
            createdAt = System.currentTimeMillis(),
            device = deviceModel,
            camera = c.datasetId,
            width = c.size.width,
            height = c.size.height,
            parameters = RecordingInfo.CameraParameters(p.intrinsics, p.distortion, p.tImuCamera),
            // Zero stands for not reported.
            imuDistanceMeasured = p.tImuCamera?.let { t -> (0 until 3).any { t[it][3] != 0.0 } },
        )
    }

    /** The camera of this phone that [c] was made with; null if there is none. */
    private fun cameraOf(c: SavedCalibration): CameraChoice? =
        choices.firstOrNull { c.fits(deviceModel, it.datasetId, it.size.width, it.size.height) }

    private fun listed(id: String, c: SavedCalibration): Calibration? = cameraOf(c)?.let { camera ->
        Calibration(
            id, camera.id, c.name, c.createdAt, c.testErrorPx ?: c.errorPx,
            values(camera, c.parameters, c.views, c.testViews, c.errorPx, c.imuDistanceMeasured, c.boardSquareM), c.deviceErrorPx,
        )
    }

    /** A calibration's values as the pages show them. */
    private fun values(camera: CameraChoice?, p: RecordingInfo.CameraParameters, views: Int, testViews: Int, fitErrorPx: Double?, distanceMeasured: Boolean?, squareM: Double?) = CalibrationValues(
        model = p.distortion!!.model.yaml,
        intrinsics = p.intrinsics!!,
        distortion = p.distortion!!.values,
        views = views,
        testViews = testViews,
        fitErrorPx = fitErrorPx,
        imu = p.tImuCamera?.let {
            ImuValues(
                it,
                p.timeOffsetS?.let { s -> s * 1000 },
                distanceMeasured == true,
                squareM,
                // Against what this phone reports: a calibration only fits phones of its model.
                factoryValues(camera).transform?.let { own -> degreesApart(it, own) },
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
        val fitting = calibrationFiles.list().filterValues { cameraOf(it) != null }
        main.post {
            calibrations = fitting
            dispatch(Event.CalibrationsChanged(fitting.mapNotNull { (id, c) -> listed(id, c) }.sortedByDescending { it.createdAt }))
            migrateCalibrationChoice()
            calibrationsListed = true
            shutterAfterClock()
        }
    }

    /**
     * Earlier versions kept one choice, whichever camera it was of: it becomes that camera's. Known
     * once the calibrations are listed.
     */
    private fun migrateCalibrationChoice() {
        val old = prefs.getString(KEY_CALIBRATION_OLD, null) ?: return
        val s = state.value
        // Not there now, as when its file couldn't be read: kept for the next time.
        val camera = s.calibrations.firstOrNull { it.id == old }?.camera ?: return
        if (camera !in s.settings.calibrations) dispatch(Event.ChooseCalibration(old))
        prefs.edit { remove(KEY_CALIBRATION_OLD) }
    }

    // Laptops

    private val transferEvents = object : Transfer.Listener {
        override fun onLaptops(laptops: List<Laptop>) {
            // Laptops that unpaired themselves on the hub are gone here too.
            for (l in state.value.laptops) if (laptops.none { it.id == l.id }) dispatch(Event.RemoveLaptop(l.id))
            dispatch(Event.LaptopsChanged(laptops))
        }

        override fun onSending(sending: Sending?) = dispatch(Event.SendingChanged(sending))

        override fun onReceived(laptop: String, recording: String) = dispatch(Event.RecordingFetched(recording, laptop))

        override fun onBoard(squareMm: Double, measured: Boolean) {
            // Once per size: the laptop repeats it, and what the user enters after stays.
            val board = squareMm to measured
            if (!transfer.calibrating || board == hubBoard) return
            // While the phone is moved and after, the size it was moved with counts.
            if (state.value.calibrating?.let { it.moving || it.computing } == true) return
            hubBoard = board
            val from = if (measured) BoardSquareFrom.SCREEN else BoardSquareFrom.GUESS
            if (takesBoardSquare(state.value.settings.boardSquareFrom, from)) dispatch(Event.SetBoardSquare(squareMm, from))
        }
    }

    /** Before the app kept where the square size comes from, only the user could change it. */
    private fun loadBoardSquareFrom(): BoardSquareFrom {
        val kept = prefs.getString(KEY_BOARD_FROM, null)
        val mm = prefs.getString(KEY_BOARD_SQUARE, null)?.toDoubleOrNull() ?: BOARD_SQUARE_MM
        return BoardSquareFrom.entries.find { it.name == kept }
            ?: if (mm == BOARD_SQUARE_MM) BoardSquareFrom.GUESS else BoardSquareFrom.USER
    }

    /** The board's square as a laptop last sent it during this calibration, and whether it was measured. */
    private var hubBoard: Pair<Double, Boolean>? = null

    /** The code the user tapped Pair, Allow or Open settings on; paired once the state says so. */
    private var chosen: Pairings.Code? = null

    /**
     * Pair on the pairing card. With network access, the state pairs at once. Without it, the
     * state keeps the request and the card asks for access, and where the system can still ask,
     * [ask] runs its dialog: allowing it pairs (see [effects]), however long the answer takes.
     */
    fun pair(ask: (then: () -> Unit) -> Unit) {
        val laptop = state.value.card?.takeIf { it.kind == Card.Kind.PAIR }?.laptop ?: return
        chosen = codes[laptop.id] ?: return
        refreshPermissions()
        dispatch(Event.Pair)
        if (state.value.card?.kind == Card.Kind.LOCAL_NETWORK && localNetworkAccess() == NetworkAccess.DENIED) {
            ask { refreshPermissions() }
        }
    }

    /**
     * Allow or Open settings on a network access card or the pinned card. [ask] runs the system's
     * dialog, or opens the app's settings when only they can allow it.
     */
    fun allowLocalNetwork(ask: (then: () -> Unit) -> Unit) {
        state.value.card?.takeIf { it.kind == Card.Kind.LOCAL_NETWORK }?.laptop?.let { laptop ->
            // Pressed on the card offering a code: that code, unless Pair chose one still waiting.
            if (chosen?.hub != laptop.id || state.value.pendingPair?.laptop?.id != laptop.id) chosen = codes[laptop.id]
        }
        dispatch(Event.AllowLocalNetwork)
        ask { refreshPermissions() }
    }

    /**
     * Whether laptops may reach the phone: the local network permission where Android has one,
     * and network access at all. Android 17 lets the user turn INTERNET off too, and then the
     * phone's server can't even open its socket. Only the app's settings turn that back on.
     */
    fun localNetworkAccess(): NetworkAccess = when {
        context.checkSelfPermission(android.Manifest.permission.INTERNET) != PackageManager.PERMISSION_GRANTED ||
            transfer.refused -> NetworkAccess.BLOCKED
        localNetworkPermitted() -> NetworkAccess.GRANTED
        localNetworkAskable() -> NetworkAccess.DENIED
        else -> NetworkAccess.BLOCKED
    }

    /** The local network permission alone: granted, or Android doesn't have it. */
    fun localNetworkPermitted(): Boolean =
        Build.VERSION.SDK_INT < LOCAL_NETWORK_SDK ||
            context.checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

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
        if (s.settings.magnetometer) magnetometer.start() else magnetometer.stop()
        if (s.settings.barometer) barometer.start() else barometer.stop()
    }

    /** Stops the IMU and forgets its samples: a recording mustn't start with old ones. */
    private fun stopImu() {
        imu.stop()
        synchronized(imuHistory) { imuHistory.clear() }
    }

    /** What the status page shows of a sensor: its rate, measured if it runs, else nominal. */
    private fun StreamingSensor.stream(): Measurements.Stream? =
        if (!available) null else Measurements.Stream((measuredRateHz() ?: nominalRateHz)?.let { Math.round(it).toInt() } ?: 0)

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
        val localNetwork = localNetworkAccess()
        if (localNetwork != current.localNetwork) dispatch(Event.PermissionsChanged(localNetwork = localNetwork))
        if (cameraNow != current.camera || location != current.location) {
            if (cameraNow == CameraAccess.GRANTED && current.camera == CameraAccess.DENIED) {
                ownParameters = readDeviceParameters()
                // Known before the camera counts as granted, or "Camera not calibrated" would
                // show for a moment on a phone that does report its values.
                dispatch(Event.Measured(measure()))
                // How far their rotations are from the factory's is known now too.
                io.execute { refreshCalibrations() }
            }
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

    /** Stabilisation as far as known: a lens that can't turn it off, else what the results show. */
    private fun stabilisation(c: CameraChoice?): Measurements.Stabilisation {
        if (c == null) return Measurements.Stabilisation.UNKNOWN
        if (c.hasOis && !c.canDisableOis) return Measurements.Stabilisation.ON
        camera?.stabilisation?.takeIf { it != Measurements.Stabilisation.UNKNOWN }?.let { stabilisationSeen = it }
        return stabilisationSeen
    }

    /**
     * Distortion correction as far as known: unknown for a camera that lists no modes (it may
     * still correct inside), on for one that can't turn it off, else what the results show.
     */
    private fun distortionCorrection(c: CameraChoice?): Measurements.DistortionCorrection {
        if (c == null || !c.controlsDistortionCorrection) return Measurements.DistortionCorrection.UNKNOWN
        if (!c.canDisableDistortionCorrection) return Measurements.DistortionCorrection.ON
        camera?.distortionCorrection?.takeIf { it != Measurements.DistortionCorrection.UNKNOWN }?.let { distortionCorrectionSeen = it }
        return distortionCorrectionSeen
    }

    /**
     * Edge enhancement as far as known: unknown for a camera that lists no modes (it may still
     * sharpen), on for one that can't turn it off, else what the results show.
     */
    private fun edgeEnhancement(c: CameraChoice?): Measurements.EdgeEnhancement {
        if (c == null || !c.controlsEdgeEnhancement) return Measurements.EdgeEnhancement.UNKNOWN
        if (!c.canDisableEdgeEnhancement) return Measurements.EdgeEnhancement.ON
        camera?.edgeEnhancement?.takeIf { it != Measurements.EdgeEnhancement.UNKNOWN }?.let { edgeEnhancementSeen = it }
        return edgeEnhancementSeen
    }

    /** White balance: locked when recording starts where the camera can lock it. */
    private fun whiteBalance(c: CameraChoice?): Measurements.WhiteBalance = when {
        c == null -> Measurements.WhiteBalance.UNKNOWN
        c.awbLockAvailable -> Measurements.WhiteBalance.LOCKED
        else -> Measurements.WhiteBalance.AUTOMATIC
    }

    private fun measure(settings: AppSettings = state.value.settings): Measurements {
        val c = choiceFor(settings)
        camera?.readoutMs?.let { readoutMs = it }
        val fix = gps.lastFix?.takeIf { (gps.lastFixAgeS() ?: 99.0) < 5 }
        return Measurements(
            cameras = devices(),
            camera = Measurements.Camera(
                height = c?.size?.height ?: 0,
                fps = camera?.measuredFps()?.let { Math.round(it).toInt() } ?: rateNow(settings),
                // The capability lines (behaviour.md, "Capabilities"): what the app could set.
                manualExposure = c?.manualFrameDuration ?: false,
                focus = when {
                    c == null -> Measurements.Focus.UNKNOWN
                    c.fixedFocus -> Measurements.Focus.FIXED
                    c.manualFocus -> Measurements.Focus.LOCKED
                    else -> Measurements.Focus.AUTOMATIC
                },
                focusM = c?.focusDiopters?.takeIf { it > 0f }?.let { 1.0 / it },
                stabilisation = stabilisation(c),
                distortionCorrection = distortionCorrection(c),
                edgeEnhancement = edgeEnhancement(c),
                whiteBalance = whiteBalance(c),
                // Android's frame timestamp is the start of exposure.
                frameTiming = Measurements.Timing.SAMPLE,
                readoutMs = readoutMs,
                own = factoryValues(c),
            ),
            imu = Measurements.Imu(
                available = imu.available,
                rateHz = (measuredImuRateHz() ?: imu.nominalRateHz)?.let { Math.round(it).toInt() } ?: 0,
                onCameraClock = cameraClock != CameraClock.NOT_COMPARABLE,
                raw = imu.allRaw,
                // Every sensor event carries its own timestamp.
                sampleTiming = Measurements.Timing.SAMPLE,
            ),
            gps = Measurements.Gps(fix?.takeIf { it.hasAccuracy() }?.accuracy?.toDouble(), 1),
            magnetometer = magnetometer.stream(),
            barometer = barometer.stream(),
            freeBytes = (storage.availableBytes() - RESERVE_BYTES).coerceAtLeast(0),
            dataRate = dataRate(settings),
            mainsHz = gridGuess.mainsHz,
        )
    }

    fun locationSettingsIntent() = android.content.Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)

    companion object {
        private const val TAG = "Controller"
        const val RECORDER = "slam-dunk"
        private const val KEY_IMU = "imu"

        /** Android 17 (API 37): apps need this to talk to the local network. */
        private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val LOCAL_NETWORK_SDK = 37
        private const val KEY_GPS = "gps"
        private const val KEY_MAGNETOMETER = "magnetometer"
        private const val KEY_BAROMETER = "barometer"
        /** "auto", or the manual rate. */
        private const val KEY_FRAME_RATE = "frameRate"
        /** A manual camera choice: its id and name; neither for automatic. */
        private const val KEY_CAMERA_ID = "cameraId"
        private const val KEY_CAMERA_NAME = "cameraName"
        /**
         * The Automatic exposure switch of earlier versions: read once to migrate (on becomes
         * Adaptive), then removed. The choice: "adaptive", "start" or the flicker periods.
         */
        private const val KEY_EXPOSURE_AUTO = "exposureAuto"

        /** How long a fixed recording waits for its first fixed frame before it stops. */
        private const val FIXING_TIMEOUT_MS = 3000L

        /** Unfixed frames in a fixed recording before the fixing is asked for again: about a second. */
        private const val MAX_UNFIXED_FRAMES = 30
        /** Its values were the time in ms before the power grid setting: migrated on loading. */
        private const val KEY_EXPOSURE_CHOICE = "exposureChoice"
        /** "auto", or the mains frequency set. */
        private const val KEY_GRID = "grid"
        private const val DEFAULT_FPS = 30

        /** Below this share of the rate asked for, a rate counts as unavailable. */
        private const val FRAME_RATE_SHORTFALL = 0.95

        /** The longest a tap on the record button waits for a camera that is opening: it takes well under a second. */
        private const val CLOCK_WAIT_MS = 2_000L

        /** Far more than a calibration file has. */
        private const val MAX_CALIBRATION_BYTES = 1 shl 20

        /** With a camera's id: the calibration chosen for it; none for the factory calibration. */
        private const val KEY_CALIBRATION_OF = "calibration:"

        /** The one choice of earlier versions: read once to migrate, then removed. */
        private const val KEY_CALIBRATION_OLD = "calibration"
        private const val KEY_CALIBRATION_WITH_IMU = "calibrationWithImu"
        private const val KEY_BOARD_SQUARE = "boardSquareMm"
        private const val KEY_BOARD_FROM = "boardSquareFrom"

        /** The longest exposure while the phone is moved about for a calibration: a third of the usual, for a third of the blur. */
        private const val MOVING_EXPOSURE_NS = 3_000_000L
        /** The size estimate of lossless recordings (all recordings were, before JPEG). */
        private const val KEY_SIZE_ESTIMATE = "sizeEstimate"
        private const val KEY_SIZE_ESTIMATE_JPEG = "sizeEstimateJpeg"
        private const val KEY_LOSSLESS_IMAGES = "losslessImages"

        /** At 90, JPEG moves tracked features by a few hundredths of a pixel (dataset-format.md). */
        const val JPEG_QUALITY = 90

        /** Bytes per second, as the app learned them before [SizeEstimate]; removed when seen. */
        private const val KEY_DATA_RATE_OLD = "dataRate"

        /** Without a camera there's nothing to record; any positive rate will do. */
        private const val FALLBACK_DATA_RATE = 15e6
        private const val TICK_MS = 100L
        private const val THUMBNAIL_PX = 192

        /** Space left for the system: a recording stops before the storage is completely full. */
        const val RESERVE_BYTES = 300_000_000L

        val TIMING = Timing(Tokens.motion.page.closeDuration, Tokens.motion.card.autoDismiss, Tokens.motion.recordings.undoWindow, Tokens.motion.pairing.reofferAfter, Tokens.motion.pairing.confirmWithin, Tokens.motion.pairing.allowWithin, Tokens.motion.pairing.openedOfferFor)
    }
}

/** All there is to read; null if that is more than [limit] bytes. */
private fun InputStream.readAtMost(limit: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) return out.toByteArray()
        out.write(buffer, 0, n)
        if (out.size() > limit) return null
    }
}
