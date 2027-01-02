package io.github.slam_dunk_app.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.floor

/**
 * What the pages and messages say, derived from the state: the port of design/src/core/content.ts.
 * All user-facing text lives here and matches design/behaviour.md, "Text".
 */
enum class IconName { ALERT, BACK, BAROMETER, CAMERA, CAMERA_OFF, CHECK, CHEVRON, CLOSE, DELETE, DOWNLOAD, FOLDER, GLOBE, GPS, HELP, IMU, MAGNETOMETER, RECORDINGS, SETTINGS, SHARE, STATUS, STORAGE }

/** Sensor id, or null for storage. */
data class Issue(
    val id: Sensor?,
    val level: Level,
    val title: String,
    val detail: String,
    /** The one fix, if there is one. */
    val action: String?,
    /** Text of the card that announces it on the main screen. Null if it never gets a card. */
    val card: String?,
    /** The fix opens this page instead of asking the system for something. */
    val opens: PageId? = null,
)

enum class RowState { HEALTHY, WARNING, ERROR, OFF, INFO }

data class Row(
    val id: Sensor?,
    val icon: IconName,
    val name: String,
    val state: RowState,
    val word: String,
    val detail: String,
)

/** [action] is the one fix; null where there is none (no camera at all). */
data class FeedMessage(val title: String, val body: String, val action: String?)

enum class Overall { OK, WARNING, ERROR }

fun issues(s: AppState): List<Issue> {
    val list = ArrayList<Issue>()
    val p = s.permissions
    val on = s.settings
    val m = s.measurements
    val used = s.camera()
    when (p.camera) {
        CameraAccess.DENIED -> list += Issue(Sensor.CAMERA, Level.ERROR, "Camera access needed", "Needed to record.", "Grant access", null)
        CameraAccess.BUSY -> list += Issue(Sensor.CAMERA, Level.ERROR, "Camera in use", "Another app is using it.", "Retry", null)
        CameraAccess.GRANTED -> if (used == null) {
            list += Issue(Sensor.CAMERA, Level.ERROR, "No camera", "This device has none the app can use.", null, null)
        } else if (!usable(used)) {
            list += Issue(
                Sensor.CAMERA, Level.ERROR, "Camera not supported", "It can't record at any of the frame rates.",
                null, "Camera not supported – can't record",
            )
        }
    }
    val missing = unavailableCamera(on.camera, m.cameras)
    if (missing != null && used != null && usable(used)) {
        val instead = phrase(cameraName(s).orEmpty())
        list += Issue(
            Sensor.CAMERA, Level.WARNING, "${missing.name} not available", "Recording with $instead.",
            "Change", "${missing.name} not available – recording with $instead", opens = PageId.SETTINGS,
        )
    }
    val chosen = unavailableChoice(on.frameRate, s.possibleRates())
    val rate = s.frameRate()
    if (chosen != null && rate != null) {
        list += Issue(
            Sensor.CAMERA, Level.WARNING, "$chosen fps not available", "This camera records at $rate fps.",
            "Change", "$chosen fps not available – recording at $rate fps", opens = PageId.SETTINGS,
        )
    }
    if (p.camera == CameraAccess.GRANTED && s.factoryValues().intrinsics == null && s.chosenCalibration() == null) {
        list += Issue(
            Sensor.CAMERA, Level.WARNING, "Camera not calibrated", "SLAM needs a calibration.",
            "Calibrate", "Camera not calibrated – see Settings", opens = PageId.CALIBRATION,
        )
    }
    // Missing motion sensors and an IMU clock that can't be matched are limitations, not problems:
    // nothing the user can do (behaviour.md, "Problems"). The IMU row says "Camera only".
    if (on.imu && m.imu.available && p.motion == Access.DENIED) {
        list += Issue(
            Sensor.IMU, Level.WARNING, "Motion sensors not allowed", "Recording camera only.", "Allow",
            "Motion sensors not allowed – recording camera only",
        )
    }
    if (on.gps && p.location == LocationAccess.OFF) {
        list += Issue(Sensor.GPS, Level.WARNING, "Location is off", "Recording without GPS.", "Turn on", "Location is off – recording without GPS")
    } else if (on.gps && p.location == LocationAccess.DENIED) {
        list += Issue(Sensor.GPS, Level.WARNING, "Location not allowed", "Recording without GPS.", "Allow", "Location not allowed – recording without GPS")
    }
    if (storageFull(m)) {
        list += Issue(null, Level.ERROR, "Storage full", "Free up space to record.", null, "Storage full – free up space to record")
    } else if (m.freeBytes / m.dataRate < LOW_STORAGE_SECONDS) {
        val left = formatMinutes(m.freeBytes / m.dataRate)
        list += Issue(null, Level.WARNING, "Storage almost full", "About $left of recording left.", null, "$left of storage left")
    }
    return list
}

/** Storage is full when not even a second of recording fits. */
fun storageFull(m: Measurements): Boolean = m.freeBytes < m.dataRate

/** Below this much recording time left, storage becomes a warning. */
const val LOW_STORAGE_SECONDS = 120

/** The status drop's state: fine, will record worse, or can't record. */
fun overall(s: AppState): Overall {
    val list = issues(s)
    return when {
        list.any { it.level == Level.ERROR } -> Overall.ERROR
        list.isNotEmpty() -> Overall.WARNING
        else -> Overall.OK
    }
}

fun rows(s: AppState): List<Row> {
    val p = s.permissions
    val on = s.settings
    val m = s.measurements
    val used = s.camera()
    val camera = if (p.camera == CameraAccess.GRANTED && used == null) {
        Row(Sensor.CAMERA, IconName.CAMERA, "Camera", RowState.ERROR, "Missing", "None on this device")
    } else if (p.camera == CameraAccess.GRANTED && used != null && !usable(used)) {
        Row(Sensor.CAMERA, IconName.CAMERA, "Camera", RowState.ERROR, "Unsupported", "None of the frame rates")
    } else if (p.camera == CameraAccess.GRANTED) {
        // What the camera can't do shows in its capability lines, not here.
        Row(Sensor.CAMERA, IconName.CAMERA, "Camera", RowState.HEALTHY, "Healthy", "${cameraName(s).orEmpty()} · ${m.camera.height}p · ${m.camera.fps} fps")
    } else {
        Row(
            Sensor.CAMERA, IconName.CAMERA, "Camera", RowState.ERROR,
            if (p.camera == CameraAccess.BUSY) "In use" else "No access", "Can't record without it",
        )
    }
    val imu = when {
        !on.imu -> off(Sensor.IMU, IconName.IMU, "IMU")
        !m.imu.available -> Row(Sensor.IMU, IconName.IMU, "IMU", RowState.INFO, "None", "Camera only")
        p.motion == Access.DENIED -> Row(Sensor.IMU, IconName.IMU, "IMU", RowState.WARNING, "No access", "Camera only")
        m.imu.onCameraClock -> Row(Sensor.IMU, IconName.IMU, "IMU", RowState.HEALTHY, "Healthy", "${m.imu.rateHz} Hz · synced with camera")
        else -> Row(Sensor.IMU, IconName.IMU, "IMU", RowState.INFO, "Can't sync", "Camera only")
    }
    val gps = when {
        !on.gps -> off(Sensor.GPS, IconName.GPS, "GPS")
        p.location == LocationAccess.OFF -> Row(Sensor.GPS, IconName.GPS, "GPS", RowState.WARNING, "Location off", "No position")
        p.location == LocationAccess.DENIED -> Row(Sensor.GPS, IconName.GPS, "GPS", RowState.WARNING, "No access", "No position")
        m.gps.accuracyM == null -> Row(Sensor.GPS, IconName.GPS, "GPS", RowState.INFO, "Searching", "No fix yet")
        else -> Row(Sensor.GPS, IconName.GPS, "GPS", RowState.HEALTHY, "Healthy", "±${jsRound(m.gps.accuracyM)} m · ${every(m.gps.intervalS)}")
    }
    val secondsLeft = m.freeBytes / m.dataRate
    val storage = Row(
        null, IconName.STORAGE, "Storage",
        when {
            storageFull(m) -> RowState.ERROR
            secondsLeft < LOW_STORAGE_SECONDS -> RowState.WARNING
            else -> RowState.INFO
        },
        if (storageFull(m)) "Full" else "≈ ${formatMinutes(secondsLeft)} left",
        "${formatSize(m.freeBytes)} free",
    )
    // Only where the device has them, like their switches. Like the IMU, only on the camera's clock.
    fun extra(id: Sensor, icon: IconName, name: String, stream: Measurements.Stream?, on: Boolean): Row? = when {
        stream == null -> null
        !on -> off(id, icon, name)
        m.imu.onCameraClock -> Row(id, icon, name, RowState.HEALTHY, "Healthy", "${stream.rateHz} Hz · synced with camera")
        else -> Row(id, icon, name, RowState.INFO, "Can't sync", "Not recorded")
    }
    return listOfNotNull(
        camera, imu, gps,
        extra(Sensor.MAGNETOMETER, IconName.MAGNETOMETER, "Magnetometer", m.magnetometer, on.magnetometer),
        extra(Sensor.BAROMETER, IconName.BAROMETER, "Barometer", m.barometer, on.barometer),
        storage,
    )
}

/** Has it, hasn't, or the platform can't say. */
enum class Has { YES, NO, UNKNOWN }

/** One capability line under a status row (behaviour.md, "Capabilities"). */
data class Capability(val id: String, val name: String, val has: Has, val value: String)

/**
 * The capability lines under each status row, by the row's sensor (null: storage). Only for what is
 * recorded: none under a camera that can't record or an IMU that isn't recorded. Storage has a line
 * only on the web, so none here.
 */
fun capabilities(s: AppState): Map<Sensor?, List<Capability>> {
    val p = s.permissions
    val m = s.measurements
    val c = s.cameraCapabilities()
    val camera = if (p.camera == CameraAccess.GRANTED && s.cameraUsable()) {
        listOf(
            line("exposure", "Manual exposure", c.manualExposure, "Exposure time and ISO", "Auto-exposure only"),
            when (c.focus) {
                Measurements.Focus.LOCKED -> Capability(
                    "focus", "Focus locked", Has.YES,
                    c.focusM?.let { "At %.1f m".format(java.util.Locale.ROOT, it) } ?: "At infinity",
                )
                Measurements.Focus.FIXED -> Capability("focus", "Focus locked", Has.YES, "Fixed-focus lens")
                Measurements.Focus.AUTOMATIC -> Capability("focus", "Focus locked", Has.NO, "Automatic")
                Measurements.Focus.UNKNOWN -> Capability("focus", "Focus locked", Has.UNKNOWN, "Can't be controlled")
            },
            when (c.stabilisation) {
                Measurements.Stabilisation.OFF -> Capability("stabilisation", "Stabilisation off", Has.YES, "Off")
                Measurements.Stabilisation.ON -> Capability("stabilisation", "Stabilisation off", Has.NO, "Always on")
                Measurements.Stabilisation.UNKNOWN -> Capability("stabilisation", "Stabilisation off", Has.UNKNOWN, "May be on")
            },
            when (c.distortionCorrection) {
                Measurements.DistortionCorrection.OFF ->
                    Capability("distortion-correction", "Distortion correction off", Has.YES, "Off")
                Measurements.DistortionCorrection.ON ->
                    Capability("distortion-correction", "Distortion correction off", Has.NO, "Always on")
                Measurements.DistortionCorrection.UNKNOWN ->
                    Capability("distortion-correction", "Distortion correction off", Has.UNKNOWN, "May be on")
            },
            when (c.edgeEnhancement) {
                Measurements.EdgeEnhancement.OFF -> Capability("edge-enhancement", "Edge enhancement off", Has.YES, "Off")
                Measurements.EdgeEnhancement.ON -> Capability("edge-enhancement", "Edge enhancement off", Has.NO, "Always on")
                Measurements.EdgeEnhancement.UNKNOWN -> Capability("edge-enhancement", "Edge enhancement off", Has.UNKNOWN, "May be on")
            },
            when (c.whiteBalance) {
                Measurements.WhiteBalance.LOCKED -> Capability("white-balance", "White balance locked", Has.YES, "At start")
                Measurements.WhiteBalance.AUTOMATIC -> Capability("white-balance", "White balance locked", Has.NO, "Automatic")
                Measurements.WhiteBalance.UNKNOWN -> Capability("white-balance", "White balance locked", Has.UNKNOWN, "May change")
            },
            line("frame-timing", "Frame timing", c.frameTiming == Measurements.Timing.SAMPLE, "Start of exposure", "Arrival time"),
            line("readout", "Rolling-shutter readout", c.readoutMs != null, "%.1f ms".format(java.util.Locale.ROOT, c.readoutMs ?: 0.0), "Not reported"),
        )
    } else {
        emptyList()
    }
    val recordsImu = s.settings.imu && m.imu.available && p.motion == Access.GRANTED && m.imu.onCameraClock
    val imu = if (recordsImu) {
        listOf(
            line("raw", "Raw sensors", m.imu.raw, "Uncalibrated", if (m.imu.rounded) "Bias-corrected, rounded" else "Bias-corrected"),
            line("sample-timing", "Sample timing", m.imu.sampleTiming == Measurements.Timing.SAMPLE, "Per sample", "Arrival time"),
        )
    } else {
        emptyList()
    }
    return mapOf(
        Sensor.CAMERA to camera, Sensor.IMU to imu, Sensor.GPS to emptyList(),
        Sensor.MAGNETOMETER to emptyList(), Sensor.BAROMETER to emptyList(), null to emptyList(),
    )
}

private fun line(id: String, name: String, has: Boolean, yes: String, no: String) =
    Capability(id, name, if (has) Has.YES else Has.NO, if (has) yes else no)

private fun off(id: Sensor, icon: IconName, name: String) = Row(id, icon, name, RowState.OFF, "Off", "Turned off in settings")

private fun every(seconds: Int) = if (seconds == 1) "once a second" else "every $seconds s"

/** The message in place of the feed when recording is impossible. */
fun feedMessage(s: AppState): FeedMessage? = when (s.permissions.camera) {
    CameraAccess.GRANTED -> if (s.camera() != null) null else FeedMessage("No camera", "This device has none the app can use.", null)
    CameraAccess.DENIED -> FeedMessage("Camera access needed", "Allow camera access to record.", "Grant access")
    CameraAccess.BUSY -> FeedMessage("Camera in use", "Another app is using the camera.", "Retry")
}

/**
 * A setting's name, with a detail under it where it helps to say what the setting is (what a choice
 * does goes under its control, see [exposureLine]). [label] is what screen readers call the "Auto"
 * switch of a setting that has one.
 */
data class SettingText(val name: String, val detail: String? = null, val label: String? = null)

/** A line's title and the detail under it: the pin and row of the laptops. */
data class TitledText(val name: String, val detail: String)

/** A segment of the compression control, and the line under it while it's in use. */
data class CompressionOption(val lossless: Boolean, val text: String, val line: String)

object Text {
    val settings = mapOf(
        Setting.AUTO_CAMERA to SettingText("Camera", label = "Automatic camera"),
        Setting.IMU to SettingText("IMU", "Rotation and acceleration"),
        Setting.GPS to SettingText("GPS", "Position"),
        Setting.MAGNETOMETER to SettingText("Magnetometer", "Magnetic field"),
        Setting.BAROMETER to SettingText("Barometer", "Air pressure"),
        Setting.AUTO_FRAME_RATE to SettingText("Frame rate", "Images recorded per second.", "Automatic frame rate"),
        Setting.AUTO_GRID to SettingText(
            "Power grid",
            "Lights flicker with the local electricity grid. Exposure times match it to avoid brightness bands.",
            "Automatic power grid",
        ),
    )
    val exposure = SettingText("Exposure")
    val compression = SettingText("Compression")
    /** The word beside an Automatic switch. */
    const val AUTO = "Auto"
    val COMPRESSION = listOf(
        CompressionOption(false, "JPEG", "Much smaller files, with a slight loss of detail."),
        CompressionOption(true, "Lossless", "Exact pixels, in much larger files."),
    )
    const val FRAME_RATE_GROUP = "Frame rate"
    const val EXPOSURE_GROUP = "Exposure"
    const val GRID_GROUP = "Power grid"
    const val COMPRESSION_GROUP = "Compression"
    const val EXPOSURE_NOT_FIXED = "Recording stopped: couldn't fix the exposure. Nothing saved. Try Adaptive exposure."
    const val CAMERA_GROUP = "Camera"
    /** The camera setting where there's nothing to choose. */
    const val CAMERA = "Camera"
    val pageTitle = mapOf(
        PageId.STATUS to "Status",
        PageId.SETTINGS to "Settings",
        PageId.RECORDINGS to "Recordings",
        PageId.CALIBRATION to "Calibration",
        PageId.NEW_CALIBRATION to "New calibration",
    )
    const val SHOW_FOLDER = "Show folder"
    const val SHARE = "Share"
    const val FOLDER = "Folder"
    const val DELETE = "Delete"
    const val RECORDING_DELETED = "Recording deleted"
    const val UNDO = "Undo"
    const val NO_RECORDINGS = "No recordings yet."
    const val DISMISS = "Dismiss"
    const val CLOSE = "Close"
    const val BACK = "Back"
    const val START_RECORDING = "Start recording"
    const val STOP_RECORDING = "Stop recording"
    const val CALIBRATION = "Calibration"
    const val IN_USE = "In use"
    const val OTHER_CAMERAS = "Other cameras"
    const val CAMERAS_LATER = "The cameras show here once the app may use the camera."
    const val NONE_YET = "None yet"
    const val MEASURED = "Measured"
    const val FACTORY = "Factory"
    const val NOT_CALIBRATED = "None yet – SLAM needs one"
    const val OWN_VALUES = "Factory calibration"
    const val OWN_VALUES_DETAIL = "Reported by the phone"
    const val NO_OWN_VALUES = "This phone reports none"
    const val NO_OWN_INTRINSICS = "This phone reports no lens values"
    const val NEW_CALIBRATION = "Calibrate"
    const val IMPORT = "Import"
    const val DELETE_CALIBRATION_QUESTION = "Delete this calibration? Recordings made with it keep their values."
    const val KEEP = "Keep"
    const val DETAILS = "Details"
    const val DETAILS_OF = "Details of"
    const val CALIBRATION_KIND = "What to calibrate"
    const val PRINT_BOARD = "Print it instead"
    const val BOARD_PRINT_NAME = "VAMR calibration board"
    const val START = "Start"
    const val BOARD_SQUARE = "Side of a large black square in mm"
    const val MM = "mm"
    const val FINISH_CALIBRATION = "Finish calibration"
    val boardSight = mapOf(
        BoardSight.NONE to "Point the camera at the board",
        BoardSight.MOVING to "Hold still",
        BoardSight.SEEN to "Now another place or angle",
    )
    const val HOLD_STILL = "Hold still"
    const val KEEP_MOVING = "Keep turning and shifting"
    const val KEEP_IN_VIEW = "Board lost – slow down"
    const val MOVE_AGAIN = "Move again"
    const val POOR_ADVICE = "Better try again, with more varied views."
    const val TRY_AGAIN = "Try again"
    const val IMU_NOT_FOUND = "Position to the IMU not found"
    const val DISTANCE_NOT_FOUND = "Distance to the IMU not found"
    const val DISTANCE_ADVICE = "Shift the phone further, to and fro."
    val imuProblem = mapOf(
        ImuProblem.FEW_FRAMES to "The board was seen in too few frames. Move slower and keep it in view.",
        ImuProblem.LITTLE_TURNING to "Turn the phone more, each way: tilt it, swing it and twist it.",
        ImuProblem.NO_MATCH to "The camera and the motion sensors didn't agree. Move more smoothly.",
    )
    const val COMPUTING = "Working it out…"
    const val CALIBRATION_NAME = "Name"
    const val SAVE = "Save"
    const val NOT_SAVED = "Couldn't save the file"
    const val DISCARD = "Discard"
    const val CALIBRATION_FAILED = "Calibration failed – try again with more varied views"
    const val IMPORT_FAILED = "That file isn't a calibration for this phone"
    const val PAIR = "Pair"
    const val ALLOW = "Allow"
    const val OPEN_SETTINGS = "Open settings"
    const val REMOVE = "Remove"
    const val LAPTOPS_GROUP = "Laptops"
    val localNetworkPin = TitledText("Network access off", "Laptops can't fetch recordings.")
    val noLaptop = TitledText("No laptop yet", "Point the camera at the code on the hub's page.")

    /** The pairing card's text. */
    fun pairText(laptop: String) = "Pair with $laptop?"
    fun pairedText(laptop: String) = "Paired with $laptop"
    fun waitingText(laptop: String) = "Waiting for $laptop…"
    fun hotspotText(laptop: String) = "Connect $laptop to this phone's hotspot"
    fun localNetworkText(laptop: String) = "Network access off – needed to pair with $laptop"

    /** The notification while a laptop fetches a recording in the background. */
    fun sendingNotification(laptop: String, fraction: Double) = "Sending to $laptop · ${jsRound(fraction * 100)} %"
    val status = mapOf(
        Overall.OK to "Status: all fine",
        Overall.WARNING to "Status: recording degraded",
        Overall.ERROR to "Status: cannot record",
    )
}

/** "0.31 px": a reprojection error. */
fun formatError(px: Double): String = "%.2f px".format(java.util.Locale.ROOT, px)

/** "Today, 14:32 · 0.31 px · with IMU": a saved calibration, on the calibration page. */
fun calibrationDetail(c: Calibration, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    listOfNotNull(formatWhen(c.createdAt, nowMs, zone), c.errorPx?.let(::formatError), if (c.values.imu != null) "with IMU" else null).joinToString(" · ")

/**
 * A row of a calibration's details: its value and, beside it, the factory calibration's. Each is
 * a list of lines; null where there is nothing to compare with.
 */
data class Fact(val label: String, val value: List<String>, val factory: List<String>? = null) {
    constructor(label: String, value: String, factory: String? = null) : this(label, listOf(value), factory?.let(::listOf))
}

private fun fixed(value: Double, decimals: Int) = "%.${decimals}f".format(java.util.Locale.ROOT, value)

private fun focalLength(k: List<Double>) = "${fixed(k[0], 1)} × ${fixed(k[1], 1)}"

private fun opticalCentre(k: List<Double>) = "${fixed(k[2], 1)}, ${fixed(k[3], 1)}"

/** A coefficient per line, named: the models' third and fourth mean different things. */
private fun distortion(model: String, values: List<Double>): List<String> {
    val names = if (model == FACTORY_MODEL) listOf("k1", "k2", "p1", "p2", "k3") else listOf("k1", "k2", "k3", "k4")
    return values.mapIndexed { i, d -> "${names.getOrElse(i) { "" }} ${fixed(d, 4)}" }
}

/** What phones report distortion in. */
private const val FACTORY_MODEL = "radtan"

/**
 * The camera's axes, named by the IMU's they lie along, and how far they are off them: camera
 * and IMU are both mounted square to the phone, so a calibration that isn't nearly square is wrong.
 */
private class Axes(transform: List<List<Double>>) {
    // Column c of the rotation is the camera's axis c in the IMU's frame.
    private val nearest = (0 until 3).map { c -> (0 until 3).maxBy { r -> kotlin.math.abs(transform[r][c]) } }
    val along = (0 until 3).map { c -> "${"xyz"[c]} = ${if (transform[nearest[c]][c] < 0) "-" else ""}${"xyz"[nearest[c]]}" }
    val off = (0 until 3).sumOf { c -> kotlin.math.abs(transform[nearest[c]][c]) }.let { square ->
        "${fixed(Math.toDegrees(kotlin.math.acos(((square - 1) / 2).coerceIn(-1.0, 1.0))), 1)}°"
    }
}

/** The camera's place from the IMU, in cm; null if it is zero, which stands for not known. */
private fun place(transform: List<List<Double>>): String? =
    (0 until 3).map { transform[it][3] * 100 }.takeUnless { cm -> cm.all { it == 0.0 } }?.joinToString(", ") { fixed(it, 1) }

/**
 * What a calibration found: the lens, then how the camera sits to the IMU, then how it was made.
 * Beside a value is the factory calibration's, if the phone reports one: a check that the
 * calibration isn't far off. [errorPx] and [ownErrorPx] are both calibrations' errors on the same
 * views.
 */
fun calibrationValues(v: CalibrationValues, own: OwnValues = OwnValues(), errorPx: Double? = null, ownErrorPx: Double? = null): List<Fact> = buildList {
    val k = own.intrinsics
    if (errorPx != null && ownErrorPx != null) add(Fact("Error", formatError(errorPx), formatError(ownErrorPx)))
    add(Fact("Focal length (px)", focalLength(v.intrinsics), k?.let(::focalLength)))
    add(Fact("Optical centre (px)", opticalCentre(v.intrinsics), k?.let(::opticalCentre)))
    add(Fact("Lens model", v.model, own.distortion?.let { FACTORY_MODEL }))
    add(Fact("Distortion", distortion(v.model, v.distortion), own.distortion?.let { distortion(FACTORY_MODEL, it) }))
    val imu = v.imu
    if (imu != null) {
        val found = Axes(imu.transform)
        val factory = own.transform?.let(::Axes)
        add(Fact("Camera axes in IMU's", found.along, factory?.along))
        add(Fact("Off square", found.off, factory?.off))
        if (imu.phoneDiffDeg != null) add(Fact("Rotation from factory's", "${fixed(imu.phoneDiffDeg, 1)}°"))
        add(Fact("Camera from IMU (cm)", if (imu.distanceMeasured) place(imu.transform) ?: "0" else "not found", own.transform?.let(::place)))
        if (imu.timeOffsetMs != null) add(Fact("Time offset", "${fixed(imu.timeOffsetMs, 1)} ms"))
    }
    if (v.views > 0) add(Fact("Views", if (v.testViews > 0) "${v.views - v.testViews} + ${v.testViews} to test" else "${v.views}"))
    if (v.testViews > 0 && v.fitErrorPx != null) add(Fact("Error on the other views", formatError(v.fitErrorPx)))
    if (imu?.squareM != null) add(Fact("Board squares", "${fixed(imu.squareM * 1000, 1)} mm"))
}

/** The factory calibration; what the phone doesn't report is named too. Empty if it reports nothing. */
fun ownValues(o: OwnValues): List<Fact> {
    if (o == OwnValues()) return emptyList()
    val missing = "not reported"
    val turned = o.transform?.let(::Axes)
    return listOfNotNull(
        Fact("Focal length (px)", o.intrinsics?.let(::focalLength) ?: missing),
        Fact("Optical centre (px)", o.intrinsics?.let(::opticalCentre) ?: missing),
        o.distortion?.let { Fact("Lens model", FACTORY_MODEL) },
        Fact("Distortion", o.distortion?.let { distortion(FACTORY_MODEL, it) } ?: listOf(missing)),
        turned?.let { Fact("Camera axes in IMU's", it.along) },
        turned?.let { Fact("Off square", it.off) },
        Fact("Camera from IMU (cm)", o.transform?.let(::place) ?: missing),
    )
}

/** The factory calibration can be passed on: a calibration file holds a whole lens, or it isn't one. */
fun canShareOwnValues(o: OwnValues): Boolean = o.intrinsics != null && o.distortion != null

/** Below "Factory calibration" on the calibration page: whether recordings can do with them. */
fun ownValuesDetail(o: OwnValues): String = when {
    o.intrinsics != null -> Text.OWN_VALUES_DETAIL
    o == OwnValues() -> Text.NO_OWN_VALUES
    else -> Text.NO_OWN_INTRINSICS
}

/** What recordings with a camera carry: "Desk · 0.31 px", "Factory calibration"; null for nothing. */
private fun calibrationOf(s: AppState, of: DeviceCamera?): String? {
    val chosen = s.chosenCalibration(of)
    if (chosen != null) return listOfNotNull(chosen.name, chosen.errorPx?.let(::formatError)).joinToString(" · ")
    return if (s.factoryValues(of).intrinsics != null) Text.OWN_VALUES else null
}

/** Below "Calibration" at the top of the settings: what recordings carry; a warning if nothing. */
fun calibrationInUse(s: AppState): Note {
    val text = calibrationOf(s, s.camera())
    if (text != null) return Note(text, NoteLevel.INFO)
    return Note(Text.NOT_CALIBRATED, if (s.permissions.camera == CameraAccess.GRANTED) NoteLevel.WARNING else NoteLevel.INFO)
}

/** A camera on the calibration page. */
data class CalibrationCamera(
    val camera: DeviceCamera,
    val name: String,
    /** Below the name while its calibrations aren't shown: what recordings with it carry. */
    val detail: String,
)

/** The calibration page's cameras: the one in use, and the others that can record, in the settings' order. */
data class CalibrationCameras(val inUse: CalibrationCamera?, val others: List<CalibrationCamera>)

fun calibrationCameras(s: AppState): CalibrationCameras {
    val all = s.measurements.cameras
    val names = cameraNames(all)
    val used = s.camera()
    fun shown(c: DeviceCamera) = CalibrationCamera(c, names[c.id] ?: c.id, calibrationOf(s, c) ?: Text.NONE_YET)
    return CalibrationCameras(used?.let(::shown), orderCameras(all).filter { it.id != used?.id && usable(it) }.map(::shown))
}

/** Under the new calibration page's title: which camera it is for. */
fun newCalibrationIntro(s: AppState): String? = cameraName(s)?.let { "For ${phrase(it)}." }

/** The name of the file a calibration is shared as; what a file's name can't have becomes a dash. */
fun calibrationFileName(name: String): String =
    "${name.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "-").trim().trimStart('.').take(120).ifEmpty { Text.CALIBRATION }}.json"

/** In place of the timer: "12 / 30", the views taken; then "00:14", how long to keep moving. */
fun calibrationCount(c: Calibrating, now: Double): String =
    c.movingSince?.let { formatTimer(CALIBRATION_MOTION_MS - (now - it) + 999) } ?: "${c.views} / $CALIBRATION_VIEWS"

/** What to do next while calibrating. */
fun calibrationHint(c: Calibrating): String = when {
    c.computing -> Text.COMPUTING
    c.movingSince == null -> Text.boardSight.getValue(c.sight)
    c.still -> Text.HOLD_STILL
    c.sight == BoardSight.NONE -> Text.KEEP_IN_VIEW
    else -> Text.KEEP_MOVING
}

/** The square size as the calibration page shows it: an exact one always with a decimal, "28.0". */
fun boardSquareText(s: Settings): String =
    if (s.boardSquareFrom == BoardSquareFrom.SCREEN) fixed(s.boardSquareMm, 1) else s.boardSquareMm.toBigDecimal().stripTrailingZeros().toPlainString()

/** The square size typed on the calibration page, in mm, with a point or a comma; null if it isn't one. */
fun boardSquareMm(text: String): Double? {
    val trimmed = text.trim()
    if (!Regex("""\d+([.,]\d*)?|[.,]\d+""").matches(trimmed)) return null
    return trimmed.replace(',', '.').toDouble().takeIf { it > 0 }
}

/**
 * The name a calibration that was just worked out gets unless the user gives another: what it
 * calibrated and when, "Camera and IMU, 17 Nov 16:11", so that saved ones tell apart.
 */
fun calibrationName(r: CalibrationResult, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val d = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
    return "${if (r.moved) "Camera and IMU" else "Camera"}, ${d.dayOfMonth} ${MONTHS[d.monthValue - 1]} ${pad(d.hour.toLong())}:${pad(d.minute.toLong())}"
}

/**
 * Above the record button while recording: which calibration the recording carries, the chosen
 * one or the factory calibration, or none if the phone reports no lens values either.
 */
fun recordingCalibration(s: AppState): String =
    "Calibration: ${s.chosenCalibration()?.name ?: if (s.factoryValues().intrinsics != null) "factory" else "none"}"

/** Below this error a calibration is good; up to [USABLE_ERROR_PX] it will do. */
const val GOOD_ERROR_PX = 0.5
const val USABLE_ERROR_PX = 1.0

/** How a calibration that was worked out came out, for the page that offers to save it. */
data class ResultSummary(
    /** Null for a good one. */
    val level: Level?,
    /** The page's title. */
    val verdict: String,
    /** "0.31 px", in large type. */
    val error: String,
    /** What that number is, and how to read it. */
    val lines: List<String>,
    /** What is missing of the IMU and what to do about it, if the phone was moved about for it. */
    val missing: TitledText?,
    val facts: List<Fact>,
)

fun resultSummary(r: CalibrationResult, own: OwnValues = OwnValues()): ResultSummary {
    val (level, verdict) = when {
        r.errorPx < GOOD_ERROR_PX -> null to "Good calibration"
        r.errorPx < USABLE_ERROR_PX -> Level.WARNING to "Usable calibration"
        else -> Level.ERROR to "Poor calibration"
    }
    val problem = r.imuProblem
    return ResultSummary(
        level,
        verdict,
        formatError(r.errorPx),
        listOfNotNull(
            "Error on ${if (r.values.testViews > 0) "views kept for testing" else "the views"}. Below $GOOD_ERROR_PX px is good.",
            r.ownErrorPx?.let { "${Text.OWN_VALUES}: ${formatError(it)}." },
            Text.POOR_ADVICE.takeIf { level == Level.ERROR },
        ),
        when {
            problem != null -> TitledText(Text.IMU_NOT_FOUND, Text.imuProblem.getValue(problem))
            r.values.imu?.distanceMeasured == false -> TitledText(Text.DISTANCE_NOT_FOUND, Text.DISTANCE_ADVICE)
            else -> null
        },
        calibrationValues(r.values, own, r.errorPx, r.ownErrorPx),
    )
}

/** A step on the new calibration page. */
data class Step(val id: Id, val name: String, val detail: String) {
    /** SQUARE has the field for the board's squares. */
    enum class Id { BOARD, SQUARE, POINT, VIEWS, MOVE }
}

/**
 * What to do, on the new calibration page: only what the kind of calibration chosen needs. What
 * to do when is said again while calibrating ([calibrationHint]). A square size that a laptop worked
 * out from its screen needs no ruler.
 */
fun calibrationSteps(withImu: Boolean, squareFrom: BoardSquareFrom): List<Step> = listOf(
    Step(Step.Id.BOARD, "Show the board on a laptop", "In the hub, click Calibration board."),
    if (squareFrom == BoardSquareFrom.SCREEN) {
        Step(Step.Id.SQUARE, "Check square size", "Worked out from the laptop's screen. Measure it if it looks wrong.")
    } else {
        Step(Step.Id.SQUARE, "Measure square size", "With a ruler: one side of a large black square.")
    },
    Step(Step.Id.POINT, "Point the camera at the board", "From about 30 cm. Green dots show it's detected."),
    Step(
        Step.Id.VIEWS, "Take $CALIBRATION_VIEWS different views",
        "Near, far, tilted, and with the board at the picture's edges. Hold still for each: it's taken by itself.",
    ),
    Step(
        Step.Id.MOVE, "Move the phone for ${(CALIBRATION_MOTION_MS / 1000).toInt()} seconds",
        "Turn and shift the phone each way, smoothly, with the board in view.",
    ),
).filter { withImu || (it.id != Step.Id.SQUARE && it.id != Step.Id.MOVE) }

/** What the new calibration page offers to calibrate, with what that finds, a line each. */
data class CalibrationKind(val withImu: Boolean, val text: String, val finds: List<String>)

private const val LENS_FOUND = "Lens: focal length, optical centre, distortion"

val CALIBRATION_KINDS = listOf(
    CalibrationKind(false, "Camera", listOf(LENS_FOUND)),
    CalibrationKind(true, "Camera and IMU", listOf(LENS_FOUND, "Camera to IMU: rotation, distance, time offset")),
)

/** The name of the camera in use: "Ultra-wide", "Front". Null without one. */
fun cameraName(s: AppState): String? = s.camera()?.let { cameraNames(s.measurements.cameras)[it.id] }

/** A row of the camera list. */
data class CameraOption(
    val id: String,
    val name: String,
    /** "108° · up to 60 fps", or why it can't be used. */
    val detail: String,
    /** It records now. */
    val inUse: Boolean,
    /** It can record, so it takes taps (while Automatic is off). */
    val available: Boolean,
    /** Chosen by hand, but it can't record: outlined. */
    val chosenButUnavailable: Boolean,
)

/**
 * The camera list: every camera of the device, back before front, wide to narrow; then a chosen
 * camera that isn't on this device, so the choice stays visible.
 */
fun cameraOptions(s: AppState): List<CameraOption> {
    val all = s.measurements.cameras
    val names = cameraNames(all)
    val used = s.camera()
    val missing = unavailableCamera(s.settings.camera, all)
    val options = orderCameras(all).map { c ->
        val view = c.fovDeg?.let { "${jsRound(it)}° · " }.orEmpty()
        val detail = when {
            !usable(c) -> "None of the frame rates"
            kind(c, all) == Kind.TELEPHOTO -> "${view}narrow view"
            else -> "${view}up to ${c.frameRates.max()} fps"
        }
        val name = names[c.id] ?: c.id
        CameraOption(c.id, name, detail, c.id == used?.id, usable(c), missing?.id == c.id && missing.name == name)
    }
    if (missing == null || options.any { it.chosenButUnavailable }) return options
    return options + CameraOption(missing.id, missing.name, "Not on this device", inUse = false, available = false, chosenButUnavailable = true)
}

enum class NoteLevel { WARNING, INFO }

data class Note(val text: String, val level: NoteLevel)

/** The note under the camera list, else null: why the choice isn't used, or a caveat. */
fun cameraNote(s: AppState): Note? {
    val all = s.measurements.cameras
    val used = s.camera()
    val missing = unavailableCamera(s.settings.camera, all)
    if (missing != null && used != null && usable(used)) {
        val why = if (chosenCamera(missing, all) != null) "can't record at any of the frame rates" else "isn't on this device"
        val name = phrase(missing.name).replaceFirst(Regex("^the"), "The")
        return Note("$name $why. Recording with ${phrase(cameraName(s).orEmpty())}.", NoteLevel.WARNING)
    }
    if (used != null && kind(used, all) == Kind.TELEPHOTO) {
        return Note("A narrow view gives tracking little to hold on to.", NoteLevel.INFO)
    }
    return null
}

/**
 * How the settings offer the cameras: the list; one row where there's nothing to choose (one
 * camera, or none); or, without camera access, a note in place of the list, since a browser
 * names its cameras only once it may use them.
 */
sealed interface CameraChoiceView {
    data object List : CameraChoiceView

    data class Only(val detail: String) : CameraChoiceView

    data class NoAccess(val note: String) : CameraChoiceView
}

fun cameraChoice(s: AppState): CameraChoiceView {
    if (s.permissions.camera == CameraAccess.DENIED) {
        return CameraChoiceView.NoAccess("The cameras show here once the app may use the camera.")
    }
    val options = cameraOptions(s)
    if (options.size > 1) return CameraChoiceView.List
    val only = options.firstOrNull() ?: return CameraChoiceView.Only("None on this device")
    return CameraChoiceView.Only("${only.name} · the only one")
}

/** What a screen reader says for a camera of the camera list. */
fun cameraLabel(o: CameraOption): String =
    "${o.name}, ${o.detail}${if (o.chosenButUnavailable) ", chosen, not available" else ""}"

/** "10 ms", "8.3 ms": an exposure time as the controls and notes show it. */
private fun ms(c: ExposureChoice.Periods, mainsHz: Int) = "${formatMs(exposureMs(c, mainsHz))} ms"

/** The longest time of the exposure control that fits a frame at [fps], as text; null if none. */
private fun longestFitting(fps: Int, mainsHz: Int): String? =
    EXPOSURE_PERIODS.map(ExposureChoice::Periods).lastOrNull { fitsFrame(exposureMs(it, mainsHz), fps) }?.let { ms(it, mainsHz) }

/**
 * The note under the frame rate control, else null: why a manual choice isn't used (a warning),
 * or which rate the exposure time rules out (info).
 */
fun frameRateNote(s: AppState): Note? {
    val possible = s.possibleRates()
    val chosen = unavailableChoice(s.settings.frameRate, possible)
    val used = s.frameRate()
    val mains = s.grid()
    if (chosen != null && used != null) {
        val instead = "Recording at $used fps."
        // The camera can do it, but not with the exposure time.
        val exposure = longestFitting(chosen, mains)
        if (chosen in s.cameraRates() && exposure != null) {
            return Note("$chosen fps needs an exposure of $exposure. $instead", NoteLevel.WARNING)
        }
        // Possible with an exposure time, but not while the phone's auto-exposure runs the camera.
        if (s.camera()?.frameRates?.contains(chosen) == true) {
            return Note("$chosen fps needs an exposure time set. $instead", NoteLevel.WARNING)
        }
        return Note("$chosen fps isn't available on this camera. $instead", NoteLevel.WARNING)
    }
    val ruledOut = s.cameraRates().firstOrNull { it !in possible } ?: return null
    val exposure = longestFitting(ruledOut, mains) ?: return null
    return Note("$ruledOut fps needs an exposure of $exposure.", NoteLevel.INFO)
}

/** What a screen reader says for a rate of the frame rate control. */
fun frameRateLabel(fps: Int, chosenButUnavailable: Boolean): String =
    "$fps frames per second${if (chosenButUnavailable) ", chosen, not available on this camera" else ""}"

/**
 * The note under the exposure control, else null: a time chosen that the camera can't do (a
 * warning), or a time the manual frame rate rules out (info).
 */
fun exposureNote(s: AppState): Note? {
    val mains = s.grid()
    val chosen = unavailableExposure(s.settings.exposure, s.cameraCapabilities().manualExposure)
    if (chosen != null) {
        return Note("${ms(chosen, mains)} needs manual exposure, which this camera doesn't have. Using Locked instead.", NoteLevel.WARNING)
    }
    if (!s.cameraCapabilities().manualExposure) return null
    val ruledOut = EXPOSURE_PERIODS.map(ExposureChoice::Periods).firstOrNull { !s.exposureFits(it) } ?: return null
    val time = exposureMs(ruledOut, mains)
    val fastest = FRAME_RATES.lastOrNull { fitsFrame(time, it) } ?: return null
    return Note("${ms(ruledOut, mains)} needs $fastest fps or less.", NoteLevel.INFO)
}

/** The text of a segment of the exposure control: "Adaptive", "Locked", "10 ms", "8.3 ms". */
fun exposureSegment(c: ExposureChoice, mainsHz: Int): String = when (c) {
    ExposureChoice.Adaptive -> "Adaptive"
    ExposureChoice.AtStart -> "Locked"
    is ExposureChoice.Periods -> ms(c, mainsHz)
}

/** The line under the exposure control: what the choice in use does. */
fun exposureLine(c: ExposureChoice, mainsHz: Int): String = when (c) {
    ExposureChoice.Adaptive -> "Adjusts exposure automatically during recording."
    ExposureChoice.AtStart -> "Selects a fixed exposure automatically at the start of a recording."
    is ExposureChoice.Periods -> "Fixed exposure time of ${ms(c, mainsHz)}."
}

/** What a screen reader says for a segment of the exposure control. */
fun exposureLabel(c: ExposureChoice, mainsHz: Int, chosenButUnavailable: Boolean): String {
    val name = when (c) {
        ExposureChoice.Adaptive -> "Adaptive, set by the phone throughout"
        ExposureChoice.AtStart -> "Locked, set by the phone at the start"
        is ExposureChoice.Periods -> "${formatMs(exposureMs(c, mainsHz))} milliseconds"
    }
    return "$name${if (chosenButUnavailable) ", chosen, not available on this camera" else ""}"
}

/** The text of a segment of the power grid control: "50 Hz". */
fun gridSegment(mainsHz: Int): String = "$mainsHz Hz"

/** What a screen reader says for a segment of the power grid control. */
fun gridLabel(mainsHz: Int): String = "$mainsHz hertz"

fun recordingsSummary(list: List<Recording>): String {
    if (list.isEmpty()) return ""
    val total = list.sumOf { it.sizeBytes }
    return "${list.size} recording${if (list.size == 1) "" else "s"} · ${formatSize(total)}"
}

/** JavaScript's Math.round: halves round up. */
private fun jsRound(x: Double): Long = floor(x + 0.5).toLong()

private fun pad(n: Long) = n.toString().padStart(2, '0')

/** "01:24": the timer while recording. */
fun formatTimer(ms: Double): String {
    val s = maxOf(0L, floor(ms / 1000).toLong())
    return "${pad(s / 60)}:${pad(s % 60)}"
}

/** "1:42", or "1:02:03" from an hour on: the length of a recording. */
fun formatDuration(ms: Long): String {
    val s = maxOf(0L, jsRound(ms / 1000.0))
    val h = s / 3600
    val m = (s % 3600) / 60
    return if (h > 0) "$h:${pad(m)}:${pad(s % 60)}" else "$m:${pad(s % 60)}"
}

/** "850 MB", "2.8 GB" (decimal units, as phones show storage). */
fun formatSize(bytes: Long): String {
    val gb = bytes / 1e9
    return if (gb < 1) "${jsRound(bytes / 1e6)} MB" else "%.1f GB".format(java.util.Locale.ROOT, gb)
}

/** "14 min", "2 h 5 min". */
fun formatMinutes(seconds: Double): String {
    val minutes = maxOf(0L, jsRound(seconds / 60))
    if (minutes < 60) return "$minutes min"
    val rest = minutes % 60
    return "${minutes / 60} h${if (rest > 0) " $rest min" else ""}"
}

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** "Today, 14:32", "Yesterday, 18:51", "10 Nov, 09:17", "10 Nov 2025, 09:17" (local time). */
fun formatWhen(whenMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val d = ZonedDateTime.ofInstant(Instant.ofEpochMilli(whenMs), zone)
    val now = LocalDate.ofInstant(Instant.ofEpochMilli(nowMs), zone)
    val time = "${pad(d.hour.toLong())}:${pad(d.minute.toLong())}"
    val days = now.toEpochDay() - d.toLocalDate().toEpochDay()
    if (days == 0L) return "Today, $time"
    if (days == 1L) return "Yesterday, $time"
    val year = if (d.year == now.year) "" else " ${d.year}"
    return "${d.dayOfMonth} ${MONTHS[d.monthValue - 1]}$year, $time"
}

/** A paired laptop's row in settings: "Connected", "Last seen 14:32", … */
fun laptopDetail(s: AppState, l: Laptop, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    if (s.sending?.laptopId == l.id) return "Sending"
    if (l.connected) return "Connected"
    val seen = l.lastSeen ?: return "Not connected yet"
    val d = ZonedDateTime.ofInstant(Instant.ofEpochMilli(seen), zone)
    val today = LocalDate.ofInstant(Instant.ofEpochMilli(nowMs), zone) == d.toLocalDate()
    return if (today) {
        "Last seen ${pad(d.hour.toLong())}:${pad(d.minute.toLong())}"
    } else {
        "Last seen ${d.dayOfMonth} ${MONTHS[d.monthValue - 1]}"
    }
}

/**
 * Where a recording is, at the end of its detail: "Sending to charge · 45 %" while a laptop
 * fetches it, "On charge" or "On 2 laptops" once fetched; null otherwise.
 */
fun recordingPlace(s: AppState, r: Recording): String? {
    fun name(id: String) = s.laptops.firstOrNull { it.id == id }?.name
    val sending = s.sending
    if (sending?.recordingId == r.id) {
        name(sending.laptopId)?.let { return "Sending to $it · ${jsRound(sending.fraction * 100)} %" }
    }
    val on = r.onLaptops.mapNotNull(::name)
    return when (on.size) {
        0 -> null
        1 -> "On ${on[0]}"
        else -> "On ${on.size} laptops"
    }
}
