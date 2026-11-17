package ch.vamr.core

/**
 * The app's state and everything that changes it: the Kotlin port of design/src/core/state.ts.
 *
 * [update] is a pure function from (state, event, context) to the next state. It holds every
 * rule of design/behaviour.md that isn't about looks. The scenario tests are ported from the
 * design's state.test.ts.
 *
 * Differences from the mock, which simulates the platform:
 * - Measurements (free storage, IMU rate, GPS accuracy, ...) come from the platform as
 *   [Event.Measured]; recordings on disk as [Event.RecordingsChanged].
 * - The mock's storage simulation while recording runs only when [Context.simulateStorage] is set
 *   (the design's tests); the app measures instead and reports [Event.StorageFull].
 * - The saved calibrations are files, which the app reads and reports as
 *   [Event.CalibrationsChanged]. The views and the result of a calibration, which the mock makes
 *   up, come from the camera.
 */
/** [CALIBRATION] opens from the settings page, not from a drop of its own. */
enum class PageId { STATUS, RECORDINGS, SETTINGS, CALIBRATION }

enum class DropId { STATUS, RECORDINGS, SHUTTER, SETTINGS }

enum class CameraAccess { GRANTED, DENIED, BUSY }

enum class Access { GRANTED, DENIED }

/** Location also has a system-wide switch, separate from the app's permission. */
enum class LocationAccess { GRANTED, DENIED, OFF }

enum class Sensor { CAMERA, IMU, GPS }

enum class Level { WARNING, ERROR }

enum class Setting { IMU, GPS }

data class Permissions(
    val camera: CameraAccess = CameraAccess.GRANTED,
    /** Motion sensors (IMU). Android has no permission for them; kept for the design's sake. */
    val motion: Access = Access.GRANTED,
    val location: LocationAccess = LocationAccess.GRANTED,
)

/**
 * What the user turned on. The camera is always recorded. [calibration] is the saved calibration
 * recordings carry, or null for the phone's own values. [boardSquareMm] is the board's square as
 * measured on the print, for calibrating the camera and the IMU.
 */
data class Settings(
    val imu: Boolean = true,
    val gps: Boolean = true,
    val calibration: String? = null,
    val boardSquareMm: Double = BOARD_SQUARE_MM,
) {
    operator fun get(s: Setting) = when (s) {
        Setting.IMU -> imu
        Setting.GPS -> gps
    }

    fun toggle(s: Setting) = when (s) {
        Setting.IMU -> copy(imu = !imu)
        Setting.GPS -> copy(gps = !gps)
    }
}

data class Recording(
    /** The dataset's folder name. */
    val id: String,
    /** Wall-clock start, ms since the epoch. */
    val startedAt: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    /** Where the thumbnail comes from (a file, or a scene crop in scenario mode). */
    val thumbnail: String?,
)

/** What the sensors deliver, as measured. The status page shows these. */
data class Measurements(
    val camera: Camera = Camera(),
    val imu: Imu = Imu(),
    val gps: Gps = Gps(),
    val freeBytes: Long = 0,
    /** Bytes written per second of recording. */
    val dataRate: Double = 1.0,
) {
    data class Camera(
        /** "Ultra-wide" or "Main". */
        val lens: String = "Main",
        val height: Int = 720,
        val fps: Int = 30,
        val focusLocked: Boolean = true,
        /** False if the phone can't turn the lens's optical stabilisation off. */
        val stabilisationOff: Boolean = true,
        /** What the phone itself reports about this lens. */
        val own: OwnValues = OwnValues(),
    ) {
        /** The phone reports intrinsics of its own for this lens: without them a recording needs a calibration. */
        val ownCalibration: Boolean
            get() = own.intrinsics != null
    }

    data class Imu(
        val available: Boolean = true,
        val rateHz: Int = 200,
        /** The IMU's timestamps are on the camera's clock, or can be converted onto it. */
        val onCameraClock: Boolean = true,
    )

    /** [accuracyM] is null until the first fix. */
    data class Gps(val accuracyM: Double? = null, val intervalS: Int = 1)
}

/** What the phone itself reports about the lens that records; each part null if it reports none. */
data class OwnValues(
    /** fx, fy, cx, cy, in pixels. */
    val intrinsics: List<Double>? = null,
    /** In the radtan model. */
    val distortion: List<Double>? = null,
    /** T_imu_camera, 4 × 4 by rows. */
    val transform: List<List<Double>>? = null,
)

/** How the camera sits to the IMU, as a calibration found it. */
data class ImuValues(
    /** T_imu_camera, 4 × 4 by rows: p_imu = T · p_camera. Its translation is zero unless [distanceMeasured]. */
    val transform: List<List<Double>>,
    /** The offset between the camera's clock and the IMU's, in ms. */
    val timeOffsetMs: Double,
    /** False if the motion told the rotation but not the distance. */
    val distanceMeasured: Boolean,
    /** The size of the board's squares as measured on the print, in metres. */
    val squareM: Double? = null,
    /**
     * How far the rotation is from the one the phone itself reports, in degrees; null if it reports
     * none. Both are of the same phone, so more than a degree or two means one of them is wrong.
     */
    val phoneDiffDeg: Double? = null,
)

/** What a calibration found, to show. */
data class CalibrationValues(
    /** The lens model: "radtan" or "equidistant". */
    val model: String,
    /** fx, fy, cx, cy, in pixels. */
    val intrinsics: List<Double>,
    val distortion: List<Double>,
    /** The number of views taken for it. */
    val views: Int,
    /** Of those, the views kept out of the fit, on which its error is measured; 0 if none were. */
    val testViews: Int = 0,
    /** Its reprojection error on the views it was fitted to, in pixels. */
    val fitErrorPx: Double? = null,
    /** Null if it wasn't looked for (no usable IMU), or wasn't found. */
    val imu: ImuValues? = null,
)

/** A saved calibration of the camera that records. */
data class Calibration(
    /** Its file's name. */
    val id: String,
    val name: String,
    /** Wall-clock time it was made, ms since the epoch. */
    val createdAt: Long,
    /** Its reprojection error, in pixels: on the views kept out of the fit, if any were. */
    val errorPx: Double,
    val values: CalibrationValues,
)

/** What the camera sees of the calibration board. */
enum class BoardSight { NONE, MOVING, SEEN }

/**
 * A calibration in progress, in three stages: still views of the board are collected; then, if
 * it is [withImu] and the IMU can be used, the phone is moved about for a while, from
 * [movingSince], held [still] at first; then, once [computing], the values are worked out.
 */
data class Calibrating(
    val startedAt: Double,
    /** Chosen at Start: the camera and the IMU, not the camera alone. */
    val withImu: Boolean = false,
    val views: Int = 0,
    val sight: BoardSight = BoardSight.NONE,
    val movingSince: Double? = null,
    /** The first [CALIBRATION_STILL_MS] of moving about: the phone is held still, for the IMU's bias and gravity. */
    val still: Boolean = false,
    val computing: Boolean = false,
    /** Only the moving about is done again: this is the result so far, which comes back if it is given up. */
    val redoOf: CalibrationResult? = null,
) {
    /** The phone is being moved about: the second stage. */
    val moving: Boolean
        get() = movingSince != null && !computing
}

/** Why moving the phone about didn't tell how the camera sits to the IMU. */
enum class ImuProblem { FEW_FRAMES, LITTLE_TURNING, NO_MATCH }

/** A calibration worked out and waiting to be named and saved. */
data class CalibrationResult(
    /** Its reprojection error, in pixels: on the views kept out of the fit, if any were. */
    val errorPx: Double,
    /** The error of the phone's own values on the same views, if it reports any. */
    val ownErrorPx: Double?,
    val values: CalibrationValues,
    /** The phone was moved about to find how the camera sits to the IMU. */
    val moved: Boolean = false,
    /** If that told nothing of the IMU, why. */
    val imuProblem: ImuProblem? = null,
    /**
     * While camera–IMU methods are tried out: lines setting what was found against the phone's own
     * values and against the other methods, shown after the rest.
     */
    val comparison: List<String> = emptyList(),
)

data class Card(
    val id: Int,
    val level: Level,
    val text: String,
    val shownAt: Double,
    /** Errors stay until dismissed; warnings go after a while. */
    val sticky: Boolean,
)

data class Page(
    val id: PageId,
    /** "closing" lasts motion.page.closeDuration; the drops already fly back meanwhile. */
    val phase: Phase,
    val since: Double,
    /**
     * On the recordings page, the recording whose actions are shown; on the settings page, the
     * calibration whose deletion is asked about.
     */
    val selected: String?,
) {
    enum class Phase { OPEN, CLOSING }
}

data class ActiveRecording(
    /** The dataset's folder name. */
    val id: String,
    val startedAt: Double,
    /** Wall-clock start, ms since the epoch. */
    val startedWall: Long,
    /** Free storage when the recording started. It can never grow past this. */
    val startFree: Long,
)

/** A recording deleted a moment ago, which can still be brought back. */
data class Deleted(val recording: Recording, val at: Double)

data class AppState(
    val permissions: Permissions = Permissions(),
    val settings: Settings = Settings(),
    val measurements: Measurements = Measurements(),
    val recordings: List<Recording> = emptyList(),
    val recording: ActiveRecording? = null,
    /** Saved calibrations that fit the camera, newest first. */
    val calibrations: List<Calibration> = emptyList(),
    val calibrating: Calibrating? = null,
    val calibrationResult: CalibrationResult? = null,
    val page: Page? = null,
    val card: Card? = null,
    /**
     * Deleting hides a recording first; its files go once this is cleared without an undo (on the
     * next delete, after motion.recordings.undoWindow, or when the page closes). See [forgotten].
     */
    val deleted: Deleted? = null,
    val nextId: Int = 1,
)

sealed interface Event {
    /** Tap on a drop on the main screen, or on the close button it became. */
    data class TapDrop(val drop: PageId) : Event

    data object TapShutter : Event

    /** The platform's back gesture or button. */
    data object Back : Event

    /** The fix on a pinned problem or on the camera message: Allow, Grant access, Retry. */
    data class RequestAccess(val sensor: Sensor) : Event

    data class ToggleSetting(val setting: Setting) : Event

    data class SelectRecording(val id: String) : Event

    data class DeleteRecording(val id: String) : Event

    /** Bring back the recording deleted last, while its undo card is up. */
    data object UndoDelete : Event

    /** Use this saved calibration for recordings, or with null the phone's own values. */
    data class ChooseCalibration(val id: String?) : Event

    /** The trash on a calibration: asks before deleting; again, takes the question back. */
    data class AskDeleteCalibration(val id: String) : Event

    data class DeleteCalibration(val id: String) : Event

    /** "Calibrate" on the settings page: opens the calibration page. */
    data object NewCalibration : Event

    /** "Camera" or "Camera and IMU" on the calibration page: the page closes and views are collected. */
    data class StartCalibration(val withImu: Boolean) : Event

    /** The square size field on the calibration page holds a size, in mm. */
    data class SetBoardSquare(val mm: Double) : Event

    /** "Move again" on a result: only the moving about is done again, with the views as they are. */
    data object MoveAgain : Event

    /** The camera's latest frame: how many views are taken, and what it shows of the board. */
    data class CalibrationProgress(val views: Int, val sight: BoardSight) : Event

    /** The values are worked out; null if the views didn't allow it. */
    data class CalibrationComputed(val result: CalibrationResult?) : Event

    /** A calibration was saved or imported: it is listed and chosen. */
    data class CalibrationSaved(val calibration: Calibration) : Event

    /** The file picked to import isn't a calibration of this camera. */
    data object ImportFailed : Event

    /** The saved calibrations that fit the camera, newest first. */
    data class CalibrationsChanged(val calibrations: List<Calibration>) : Event

    data object DismissCard : Event

    /** Something outside the app changed: permissions, the camera got busy or came back. */
    data class PermissionsChanged(
        val camera: CameraAccess? = null,
        val motion: Access? = null,
        val location: LocationAccess? = null,
    ) : Event

    data object StorageFull : Event

    /** The user left the app: a recording stops. */
    data object AppClosed : Event

    /** Writing the recording failed for another reason than a full storage. */
    data object WriteFailed : Event

    /** New measurements from the sensors and the storage. */
    data class Measured(val measurements: Measurements) : Event

    /** The recordings on disk, newest first. */
    data class RecordingsChanged(val recordings: List<Recording>) : Event

    /** Time passed. */
    data object Tick : Event
}

data class Timing(val closeDuration: Double, val cardAutoDismiss: Double, val undoWindow: Double)

data class Context(
    /** Monotonic time in ms. */
    val now: Double,
    /** Wall-clock time, ms since the epoch. */
    val wall: Long,
    /** Thumbnail for a recording that stops now. */
    val thumbnail: String?,
    val timing: Timing,
    /** Folder name for a recording that starts now. */
    val newRecordingId: String = "r",
    /** Simulate free storage going down while recording (the mock's behaviour; tests only). */
    val simulateStorage: Boolean = false,
)

fun AppState.pageOpen(): Boolean = page?.phase == Page.Phase.OPEN

fun AppState.canRecord(): Boolean =
    permissions.camera == CameraAccess.GRANTED && (recording != null || !storageFull(measurements))

/** The record button does something: it records, or ends a calibration. */
fun AppState.shutterEnabled(): Boolean = calibrating != null || canRecord()

/** Whether the platform's back does something here; if not, it leaves the app as usual. */
fun AppState.handlesBack(): Boolean = pageOpen() || calibrating != null

/** The saved calibration recordings carry, or null for the phone's own values. */
fun AppState.chosenCalibration(): Calibration? = calibrations.firstOrNull { it.id == settings.calibration }

/** Views a calibration is worked out from: it ends by itself at [CALIBRATION_VIEWS]. */
const val CALIBRATION_VIEWS = 30

/** Ended by hand, a calibration is worked out from at least this many views; with fewer it is dropped. */
const val CALIBRATION_MIN_VIEWS = 15

/** How long the phone is moved about for the camera–IMU calibration, in ms. */
const val CALIBRATION_MOTION_MS = 60_000.0

/** Of that, how long it is held still at first, in ms. */
const val CALIBRATION_STILL_MS = 3_000.0

/** The board's squares as printed on A4 at their size, in mm, until measured. */
const val BOARD_SQUARE_MM = 35.0

/** The IMU's samples can be set against the camera's frames: it is on, there, allowed, and on the camera's clock. */
fun AppState.imuUsable(): Boolean =
    settings.imu && measurements.imu.available && permissions.motion == Access.GRANTED && measurements.imu.onCameraClock

fun update(s: AppState, e: Event, ctx: Context): AppState {
    val next = apply(s, e, ctx)
    return if (next === s) s else announce(s, next, ctx)
}

/**
 * A new problem shows once as a warning card. Not while a page is open (the status page lists
 * every problem), and never over an error card that waits to be dismissed.
 */
private fun announce(before: AppState, after: AppState, ctx: Context): AppState {
    if (after.page != null || after.card?.sticky == true) return after
    // A problem that got worse (storage: low, then full) counts as new.
    fun key(i: Issue) = "${i.id}:${i.level}"
    val known = issues(before).map(::key).toSet()
    val fresh = issues(after).firstOrNull { key(it) !in known && it.card != null } ?: return after
    return withCard(after, fresh.level, fresh.card!!, ctx, fresh.level == Level.ERROR)
}

private fun apply(s: AppState, e: Event, ctx: Context): AppState = when (e) {
    is Event.TapDrop -> when {
        s.recording != null || s.calibrating != null -> s
        s.page?.phase == Page.Phase.OPEN -> close(s, ctx)
        else -> s.copy(card = null, page = Page(e.drop, Page.Phase.OPEN, ctx.now, null))
    }

    Event.Back -> if (s.pageOpen()) close(s, ctx) else stopCalibrating(s, ctx)

    Event.TapShutter -> when {
        s.pageOpen() -> s
        s.calibrating != null -> nextStage(s, s.calibrating, ctx)
        !s.canRecord() -> s
        s.recording != null -> stopRecording(s, ctx, null)
        else -> s.copy(
            card = null,
            recording = ActiveRecording(ctx.newRecordingId, ctx.now, ctx.wall, s.measurements.freeBytes),
        )
    }

    is Event.RequestAccess -> {
        // The mock grants at once; the app asks the system and reports back with PermissionsChanged.
        val p = s.permissions
        s.copy(
            permissions = when (e.sensor) {
                Sensor.CAMERA -> p.copy(camera = CameraAccess.GRANTED)
                Sensor.IMU -> p.copy(motion = Access.GRANTED)
                Sensor.GPS -> p.copy(location = LocationAccess.GRANTED)
            },
        )
    }

    is Event.ToggleSetting -> s.copy(settings = s.settings.toggle(e.setting))

    is Event.SelectRecording -> {
        val page = s.page
        if (page?.id != PageId.RECORDINGS) {
            s
        } else {
            s.copy(page = page.copy(selected = if (page.selected == e.id) null else e.id))
        }
    }

    is Event.DeleteRecording -> {
        val gone = s.recordings.firstOrNull { it.id == e.id }
        if (gone == null) {
            s
        } else {
            forget(s).copy(
                recordings = s.recordings.filter { it.id != e.id },
                page = s.page?.copy(selected = null),
                deleted = Deleted(gone, ctx.now),
            )
        }
    }

    Event.UndoDelete -> {
        val back = s.deleted?.recording
        // Newest first, as always: it goes back where it was.
        if (back == null) s else s.copy(recordings = (s.recordings + back).sortedByDescending { it.startedAt }, deleted = null)
    }

    is Event.ChooseCalibration ->
        if (e.id != null && s.calibrations.none { it.id == e.id }) s else s.copy(settings = s.settings.copy(calibration = e.id))

    is Event.AskDeleteCalibration -> {
        val page = s.page
        if (page?.id != PageId.SETTINGS) s else s.copy(page = page.copy(selected = if (page.selected == e.id) null else e.id))
    }

    is Event.DeleteCalibration -> withCalibrations(s, s.calibrations.filter { it.id != e.id })

    Event.NewCalibration ->
        if (s.pageOpen() && s.page?.id == PageId.SETTINGS) s.copy(page = Page(PageId.CALIBRATION, Page.Phase.OPEN, ctx.now, null)) else s

    is Event.StartCalibration ->
        if (s.pageOpen() && s.page?.id == PageId.CALIBRATION && s.calibrationResult == null && s.permissions.camera == CameraAccess.GRANTED) {
            close(s, ctx).copy(calibrating = Calibrating(ctx.now, withImu = e.withImu))
        } else {
            s
        }

    is Event.SetBoardSquare -> s.copy(settings = s.settings.copy(boardSquareMm = e.mm))

    Event.MoveAgain -> {
        val result = s.calibrationResult
        if (s.pageOpen() && s.page?.id == PageId.CALIBRATION && result != null && result.moved && s.imuUsable()) {
            close(s, ctx).copy(calibrating = Calibrating(ctx.now, withImu = true, views = result.values.views, movingSince = ctx.now, still = true, redoOf = result))
        } else {
            s
        }
    }

    is Event.CalibrationProgress -> {
        val c = s.calibrating
        when {
            c == null || c.computing -> s
            // While the phone is moved about no views are taken any more.
            c.movingSince != null -> s.copy(calibrating = c.copy(sight = e.sight))
            else -> {
                val next = c.copy(views = e.views, sight = e.sight)
                if (e.views >= CALIBRATION_VIEWS) nextStage(s, next, ctx) else s.copy(calibrating = next)
            }
        }
    }

    is Event.CalibrationComputed -> when {
        s.calibrating?.computing != true -> s
        e.result == null -> withCard(s.copy(calibrating = null), Level.WARNING, Text.CALIBRATION_FAILED, ctx, false)
        else -> s.copy(
            calibrating = null,
            calibrationResult = e.result,
            card = null,
            page = Page(PageId.CALIBRATION, Page.Phase.OPEN, ctx.now, null),
        )
    }

    is Event.CalibrationSaved -> {
        val listed = (s.calibrations.filter { it.id != e.calibration.id } + e.calibration).sortedByDescending { it.createdAt }
        val page = if (s.pageOpen()) Page(PageId.SETTINGS, Page.Phase.OPEN, ctx.now, null) else s.page
        s.copy(calibrations = listed, settings = s.settings.copy(calibration = e.calibration.id), calibrationResult = null, page = page)
    }

    // A card is only seen on the main screen, so the page gives way to it.
    Event.ImportFailed -> withCard(close(s, ctx), Level.WARNING, Text.IMPORT_FAILED, ctx, false)

    is Event.CalibrationsChanged -> if (e.calibrations == s.calibrations) s else withCalibrations(s, e.calibrations)

    Event.DismissCard -> if (s.card != null) s.copy(card = null) else s

    is Event.PermissionsChanged -> {
        val p = s.permissions
        val next = s.copy(
            permissions = Permissions(e.camera ?: p.camera, e.motion ?: p.motion, e.location ?: p.location),
        )
        if (next == s) {
            s
        } else if (next.recording != null && !next.canRecord()) {
            stopRecording(next, ctx, "Recording stopped: camera lost.")
        } else if (next.permissions.camera != CameraAccess.GRANTED) {
            stopCalibrating(next, ctx)
        } else {
            next
        }
    }

    Event.StorageFull ->
        // Something else filled the storage: what was written so far stays, nothing more fits.
        if (s.recording == null) {
            s.copy(measurements = s.measurements.copy(freeBytes = 0))
        } else {
            stopRecording(s, ctx, "Recording stopped: storage full.", filledByOthers = true)
        }

    Event.AppClosed -> stopCalibrating(stopRecording(s, ctx, "Recording stopped: app closed."), ctx)

    Event.WriteFailed -> stopRecording(s, ctx, "Recording stopped: can't write to storage.")

    is Event.Measured -> if (e.measurements == s.measurements) s else s.copy(measurements = e.measurements)

    is Event.RecordingsChanged -> {
        val page = s.page
        // A deleted recording stays hidden while it can still come back.
        val recordings = e.recordings.filter { it.id != s.deleted?.recording?.id }
        val selected = page?.selected?.takeIf { id -> recordings.any { it.id == id } }
        if (recordings == s.recordings) s else s.copy(recordings = recordings, page = page?.copy(selected = selected))
    }

    Event.Tick -> {
        var next = if (s.recording != null && ctx.simulateStorage) recordingTick(s, ctx) else s
        val page = s.page
        if (page?.phase == Page.Phase.CLOSING && ctx.now - page.since >= ctx.timing.closeDuration) {
            next = next.copy(page = null)
        }
        val card = s.card
        if (card != null && !card.sticky && ctx.now - card.shownAt >= ctx.timing.cardAutoDismiss) {
            next = next.copy(card = null)
        }
        val deleted = s.deleted
        if (deleted != null && ctx.now - deleted.at >= ctx.timing.undoWindow) next = forget(next)
        val calibrating = next.calibrating
        val moving = calibrating?.movingSince?.let { ctx.now - it }
        if (calibrating != null && moving != null && moving >= CALIBRATION_MOTION_MS) {
            next = nextStage(next, calibrating, ctx)
        } else if (calibrating != null && calibrating.still && moving != null && moving >= CALIBRATION_STILL_MS) {
            next = next.copy(calibrating = calibrating.copy(still = false))
        }
        next
    }
}

/** Closing the calibration page drops a result that wasn't saved. */
private fun close(s: AppState, ctx: Context): AppState =
    s.page?.let { forget(s).copy(page = it.copy(phase = Page.Phase.CLOSING, since = ctx.now), calibrationResult = null) } ?: s

/**
 * A calibration that is given up: its views are dropped. If only the moving about was done again,
 * the result so far comes back instead.
 */
private fun stopCalibrating(s: AppState, ctx: Context): AppState {
    val c = s.calibrating ?: return s
    val result = c.redoOf ?: return s.copy(calibrating = null)
    return s.copy(calibrating = null, calibrationResult = result, card = null, page = Page(PageId.CALIBRATION, Page.Phase.OPEN, ctx.now, null))
}

/**
 * A stage of the calibration [c] ends, by itself or by the record button. After the views, with
 * enough of them, the phone is moved about if the camera and the IMU were chosen and the IMU can
 * be used; then the values are worked out. With too few views it was for nothing.
 */
private fun nextStage(s: AppState, c: Calibrating, ctx: Context): AppState = when {
    c.computing -> s
    c.views < CALIBRATION_MIN_VIEWS -> s.copy(calibrating = null)
    c.movingSince == null && c.withImu && s.imuUsable() -> s.copy(calibrating = c.copy(movingSince = ctx.now, still = true, sight = BoardSight.NONE))
    else -> s.copy(calibrating = c.copy(computing = true, still = false))
}

/** The saved calibrations changed: one that is gone can't stay chosen, nor be asked about. */
private fun withCalibrations(s: AppState, calibrations: List<Calibration>): AppState {
    fun kept(id: String?) = id?.takeIf { calibrations.any { c -> c.id == it } }
    val page = s.page?.let { if (it.id == PageId.SETTINGS) it.copy(selected = kept(it.selected)) else it }
    return s.copy(calibrations = calibrations, settings = s.settings.copy(calibration = kept(s.settings.calibration)), page = page)
}

/** The deleted recording can't come back any more: its files go and its space is free. */
private fun forget(s: AppState): AppState {
    val gone = s.deleted ?: return s
    return s.copy(deleted = null, measurements = s.measurements.copy(freeBytes = s.measurements.freeBytes + gone.recording.sizeBytes))
}

/**
 * The recording whose files go now: it was deleted, and has neither come back nor can any more.
 * The app deletes its files when this is not null.
 */
fun forgotten(before: AppState, after: AppState): String? {
    val gone = before.deleted?.recording?.id ?: return null
    if (after.deleted?.recording?.id == gone) return null
    return if (after.recordings.any { it.id == gone }) null else gone
}

/** The longest the recording can run before it fills the storage, in ms. */
private fun capacityMs(r: ActiveRecording, m: Measurements): Double = r.startFree / m.dataRate * 1000

/** Bytes written after [ms] of recording. */
private fun written(ms: Double, m: Measurements): Long = Math.round(ms / 1000 * m.dataRate)

/**
 * While recording, free storage goes down with every second written, and the recording stops on
 * its own when the storage is full. (The mock's simulation; the app measures instead.)
 */
private fun recordingTick(s: AppState, ctx: Context): AppState {
    val r = s.recording ?: return s
    val elapsed = ctx.now - r.startedAt
    if (elapsed >= capacityMs(r, s.measurements)) return stopRecording(s, ctx, "Recording stopped: storage full.")
    // Whole seconds only, so the state changes once a second rather than every frame.
    val free = r.startFree - written(Math.floor(elapsed / 1000) * 1000, s.measurements)
    return if (free == s.measurements.freeBytes) s else s.copy(measurements = s.measurements.copy(freeBytes = free))
}

/**
 * Stops cleanly and keeps what was recorded. [reason] makes it an error card. [filledByOthers]
 * means the storage is full whatever this recording wrote.
 */
private fun stopRecording(s: AppState, ctx: Context, reason: String?, filledByOthers: Boolean = false): AppState {
    val r = s.recording ?: return s
    val m = s.measurements
    val durationMs = maxOf(0.0, minOf(ctx.now - r.startedAt, capacityMs(r, m)))
    val sizeBytes = minOf(written(durationMs, m), r.startFree)
    val recording = Recording(r.id, r.startedWall, Math.round(durationMs), sizeBytes, ctx.thumbnail)
    val next = s.copy(
        recording = null,
        recordings = listOf(recording) + s.recordings.filter { it.id != r.id },
        measurements = m.copy(freeBytes = if (filledByOthers) 0 else r.startFree - sizeBytes),
        nextId = s.nextId + 1,
    )
    if (reason == null) return next
    val saved = "$reason ${Math.round(durationMs / 1000)} s saved."
    return withCard(next, Level.ERROR, saved, ctx, true)
}

private fun withCard(s: AppState, level: Level, text: String, ctx: Context, sticky: Boolean): AppState =
    s.copy(card = Card(s.nextId, level, text, ctx.now, sticky), nextId = s.nextId + 1)
