package ch.vamr.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.floor

/**
 * What the pages and messages say, derived from the state: the port of design/src/core/content.ts.
 * All user-facing text lives here and matches design/behaviour.md, "Text".
 */
enum class IconName { ALERT, CAMERA, CAMERA_OFF, CHECK, CLOSE, DELETE, FOLDER, GPS, IMU, RECORDINGS, SETTINGS, SHARE, STATUS, STORAGE }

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

data class FeedMessage(val title: String, val body: String, val action: String)

enum class Overall { OK, WARNING, ERROR }

fun issues(s: AppState): List<Issue> {
    val list = ArrayList<Issue>()
    val p = s.permissions
    val on = s.settings
    val m = s.measurements
    when (p.camera) {
        CameraAccess.DENIED -> list += Issue(Sensor.CAMERA, Level.ERROR, "Camera access needed", "Needed to record.", "Grant access", null)
        CameraAccess.BUSY -> list += Issue(Sensor.CAMERA, Level.ERROR, "Camera in use", "Another app is using it.", "Retry", null)
        CameraAccess.GRANTED -> {}
    }
    if (!m.camera.stabilisationOff) {
        list += Issue(
            Sensor.CAMERA, Level.WARNING, "Stabilisation stays on", "This lens can't turn it off; images may wobble.",
            null, "Stabilisation stays on – images may wobble",
        )
    }
    if (p.camera == CameraAccess.GRANTED && !m.camera.ownCalibration && s.chosenCalibration() == null) {
        list += Issue(
            Sensor.CAMERA, Level.WARNING, "Camera not calibrated", "SLAM needs a calibration. Make one in Settings.",
            null, "Camera not calibrated – see Settings",
        )
    }
    if (on.imu && !m.imu.available) {
        list += Issue(Sensor.IMU, Level.WARNING, "No motion sensors", "Recording camera only.", null, "No motion sensors – recording camera only")
    } else if (on.imu && p.motion == Access.DENIED) {
        list += Issue(
            Sensor.IMU, Level.WARNING, "Motion sensors not allowed", "Recording camera only.", "Allow",
            "Motion sensors not allowed – recording camera only",
        )
    } else if (on.imu && !m.imu.onCameraClock) {
        list += Issue(
            Sensor.IMU, Level.WARNING, "IMU clock doesn't match camera", "Recording camera only.", null,
            "IMU clock doesn't match camera – recording camera only",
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
    val camera = if (p.camera == CameraAccess.GRANTED) {
        // Focus is locked by design; only a free focus is worth a word.
        val detail = "${m.camera.lens} · ${m.camera.height}p · ${m.camera.fps} fps${if (m.camera.focusLocked) "" else " · focus free"}"
        if (m.camera.stabilisationOff) {
            Row(Sensor.CAMERA, IconName.CAMERA, "Camera", RowState.HEALTHY, "Healthy", detail)
        } else {
            Row(Sensor.CAMERA, IconName.CAMERA, "Camera", RowState.WARNING, "Stabilised", detail)
        }
    } else {
        Row(
            Sensor.CAMERA, IconName.CAMERA, "Camera", RowState.ERROR,
            if (p.camera == CameraAccess.BUSY) "In use" else "No access", "Can't record without it",
        )
    }
    val imu = when {
        !on.imu -> off(Sensor.IMU, IconName.IMU, "IMU")
        !m.imu.available -> Row(Sensor.IMU, IconName.IMU, "IMU", RowState.WARNING, "Missing", "Camera only")
        p.motion == Access.DENIED -> Row(Sensor.IMU, IconName.IMU, "IMU", RowState.WARNING, "No access", "Camera only")
        m.imu.onCameraClock -> Row(Sensor.IMU, IconName.IMU, "IMU", RowState.HEALTHY, "Healthy", "${m.imu.rateHz} Hz · synced with camera")
        else -> Row(Sensor.IMU, IconName.IMU, "IMU", RowState.WARNING, "Can't sync", "Camera only")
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
    return listOf(camera, imu, gps, storage)
}

private fun off(id: Sensor, icon: IconName, name: String) = Row(id, icon, name, RowState.OFF, "Off", "Turned off in settings")

private fun every(seconds: Int) = if (seconds == 1) "once a second" else "every $seconds s"

/** The message in place of the feed when recording is impossible. */
fun feedMessage(s: AppState): FeedMessage? = when (s.permissions.camera) {
    CameraAccess.GRANTED -> null
    CameraAccess.DENIED -> FeedMessage("Camera access needed", "Allow camera access to record.", "Grant access")
    CameraAccess.BUSY -> FeedMessage("Camera in use", "Another app is using the camera.", "Retry")
}

data class SettingText(val name: String, val detail: String)

object Text {
    val settings = mapOf(
        Setting.IMU to SettingText("IMU", "Gyroscope and accelerometer"),
        Setting.GPS to SettingText("GPS", "Position, about once a second"),
    )
    val pageTitle = mapOf(
        PageId.STATUS to "Status",
        PageId.SETTINGS to "Settings",
        PageId.RECORDINGS to "Recordings",
        PageId.CALIBRATION to "New calibration",
    )
    const val SETTINGS_FOOTNOTE = "The camera is always recorded."
    const val SHOW_FOLDER = "Show folder"
    const val SHARE = "Share"
    const val FOLDER = "Folder"
    const val DELETE = "Delete"
    const val RECORDING_DELETED = "Recording deleted"
    const val UNDO = "Undo"
    const val NO_RECORDINGS = "No recordings yet."
    const val DISMISS = "Dismiss"
    const val CLOSE = "Close"
    const val START_RECORDING = "Start recording"
    const val STOP_RECORDING = "Stop recording"
    const val CALIBRATION = "Camera calibration"
    const val OWN_VALUES = "Phone's own values"
    const val OWN_VALUES_DETAIL = "As the phone reports them"
    const val NO_OWN_VALUES = "This phone reports none"
    const val NO_OWN_INTRINSICS = "This phone reports no intrinsics"
    const val NEW_CALIBRATION = "Calibrate"
    const val IMPORT = "Import"
    const val DELETE_CALIBRATION = "Delete calibration"
    const val DELETE_CALIBRATION_QUESTION = "Delete this calibration? Recordings made with it keep their values."
    const val KEEP = "Keep"
    val calibrationSteps = listOf(
        "Print the board. Tape it flat to a table or a wall.",
        "Tap Camera, or Camera and IMU. Hold the phone about 30 cm from the board.",
        "Hold still until the count goes up. Then move to a new spot.",
        "Repeat $CALIBRATION_VIEWS times: near, far, tilted, and with the board at the picture's edges.",
        "Camera and IMU only: before you start, measure a square and enter its size. " +
            "When the ${(CALIBRATION_MOTION_MS / 1000).toInt()}-second countdown starts, hold still for ${(CALIBRATION_STILL_MS / 1000).toInt()} seconds, " +
            "then keep moving with the board in view: turn the phone about each axis and shift it to and fro, briskly but smoothly. " +
            "If the dots go, slow down.",
        "Name the calibration and tap Save.",
    )
    const val PRINT_BOARD = "Print board"
    const val BOARD_PRINT_NAME = "VAMR calibration board"
    const val START_CAMERA = "Camera"
    const val START_CAMERA_AND_IMU = "Camera and IMU"
    const val BOARD_SQUARE = "Square size (mm)"
    const val FINISH_CALIBRATION = "Finish calibration"
    val boardSight = mapOf(
        BoardSight.NONE to "Point the camera at the board",
        BoardSight.MOVING to "Hold still",
        BoardSight.SEEN to "Now another place or angle",
    )
    const val HOLD_STILL = "Hold still"
    const val KEEP_MOVING = "Keep moving: turn and shift the phone"
    const val KEEP_IN_VIEW = "Board lost: slow down, keep it in view"
    const val MOVE_AGAIN = "Move again"
    val imuProblem = mapOf(
        ImuProblem.FEW_FRAMES to "Camera to IMU: not found. The board was seen in too few frames: move slower and keep it in view.",
        ImuProblem.LITTLE_TURNING to "Camera to IMU: not found. Turn the phone more, each way: tilt it, swing it and twist it.",
        ImuProblem.NO_MATCH to "Camera to IMU: not found. The camera and the motion sensors didn't agree: move more smoothly.",
    )
    const val COMPUTING = "Working it out…"
    const val CALIBRATION_NAME = "Name"
    const val SAVE = "Save"
    const val DISCARD = "Discard"
    const val CALIBRATION_FAILED = "Calibration failed – try again with more varied views"
    const val IMPORT_FAILED = "That file isn't a calibration of this camera"
    val status = mapOf(
        Overall.OK to "Status: all fine",
        Overall.WARNING to "Status: recording degraded",
        Overall.ERROR to "Status: cannot record",
    )
}

/** "0.31 px": a reprojection error. */
fun formatError(px: Double): String = "%.2f px".format(java.util.Locale.ROOT, px)

/** "Today, 14:32 · 0.31 px · with IMU": a saved calibration, on the settings page. */
fun calibrationDetail(c: Calibration, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    "${formatWhen(c.createdAt, nowMs, zone)} · ${formatError(c.errorPx)}${if (c.values.imu != null) " · with IMU" else ""}"

private fun fixed(value: Double, decimals: Int) = "%.${decimals}f".format(java.util.Locale.ROOT, value)

private fun lensLines(intrinsics: List<Double>): List<String> {
    val (fx, fy, cx, cy) = intrinsics
    return listOf("Focal length: ${fixed(fx, 1)} × ${fixed(fy, 1)} px", "Optical centre: ${fixed(cx, 1)}, ${fixed(cy, 1)} px")
}

private fun distortionLine(values: List<Double>) = "Distortion: ${values.joinToString(", ") { fixed(it, 4) }}"

/**
 * The camera's axes, named by the IMU's they lie along, with how far they are off them: camera
 * and IMU are both mounted square to the phone, so a calibration that isn't nearly square is wrong.
 */
private fun axesLine(transform: List<List<Double>>): String {
    // Column c of the rotation is the camera's axis c in the IMU's frame.
    val along = (0 until 3).map { c -> (0 until 3).maxBy { r -> kotlin.math.abs(transform[r][c]) } }
    val axes = (0 until 3).joinToString(", ") { c -> "${"xyz"[c]} = ${if (transform[along[c]][c] < 0) "-" else ""}${"xyz"[along[c]]}" }
    val square = (0 until 3).sumOf { c -> kotlin.math.abs(transform[along[c]][c]) }
    val off = Math.toDegrees(kotlin.math.acos(((square - 1) / 2).coerceIn(-1.0, 1.0)))
    return "Camera axes along the IMU's: $axes (${fixed(off, 1)}° off)"
}

/** What a calibration found, a line each: the lens, then how the camera sits to the IMU. */
fun calibrationValues(v: CalibrationValues, own: OwnValues = OwnValues()): List<String> {
    // Beside each value, what the phone reports for it: a rough check that the calibration isn't far off.
    val reports = own != OwnValues()
    fun phone(value: String?) = if (reports) " (phone: ${value ?: "not reported"})" else ""
    val (fx, fy, cx, cy) = v.intrinsics
    val lens = listOf("Lens model: ${if (v.model == "equidistant") "fisheye (equidistant)" else "standard (radtan)"}") +
        ("Focal length: ${fixed(fx, 1)} × ${fixed(fy, 1)} px" + phone(own.intrinsics?.let { "${fixed(it[0], 1)} × ${fixed(it[1], 1)}" })) +
        (
            "Optical centre: ${fixed(cx, 1)}, ${fixed(cy, 1)} px" +
                phone(own.intrinsics?.let { "${fixed(it[2], 1)}, ${fixed(it[3], 1)}, ${fixed(kotlin.math.hypot(cx - it[2], cy - it[3]), 1)} px apart" })
            ) +
        (distortionLine(v.distortion) + phone(own.distortion?.joinToString(", ") { fixed(it, 4) })) +
        (if (v.testViews > 0) "Views: ${v.views - v.testViews} to calibrate, ${v.testViews} to test" else "Views: ${v.views}") +
        listOfNotNull(v.fitErrorPx?.takeIf { v.testViews > 0 }?.let { "Fit to the views calibrated with: ${formatError(it)}" })
    val imu = v.imu ?: return lens
    val ownPlace = own.transform?.let { t -> placeCm(t).takeUnless { cm -> cm.all { it == 0.0 } }?.joinToString(", ") { fixed(it, 1) } }
    return lens + listOfNotNull(
        axesLine(imu.transform),
        imu.phoneDiffDeg?.let { "Against the phone's rotation: ${fixed(it, 1)}° apart" } ?: if (reports && own.transform == null) "Against the phone's rotation: not reported" else null,
        (if (imu.distanceMeasured) placeLine(imu.transform) else "Camera from IMU: distance not found – shift the phone further, to and fro") + phone(ownPlace?.let { "$it cm" }),
        "Time offset: ${fixed(imu.timeOffsetMs, 1)} ms" + phone(null),
        imu.squareM?.let { "Board squares: ${fixed(it * 1000, 1)} mm" },
    )
}

/** The camera's place from the IMU, in cm. */
private fun placeCm(transform: List<List<Double>>) = (0 until 3).map { transform[it][3] * 100 }

private fun placeLine(transform: List<List<Double>>) = "Camera from IMU: ${placeCm(transform).joinToString(", ") { fixed(it, 1) }} cm"

/** The camera's place from the IMU as the phone reports it; zero if it doesn't (or not from the IMU). */
private fun distanceLine(transform: List<List<Double>>): String =
    if (placeCm(transform).all { it == 0.0 }) "Camera from IMU: not reported" else placeLine(transform)

/** What the phone itself reports, a line each; what it doesn't report is named too. Nothing if it reports nothing. */
fun ownValues(o: OwnValues): List<String> =
    if (o == OwnValues()) {
        emptyList()
    } else {
        (o.intrinsics?.let(::lensLines) ?: listOf("Intrinsics: not reported")) +
            (o.distortion?.let(::distortionLine) ?: "Distortion: not reported") +
            (o.transform?.let { listOf(axesLine(it), distanceLine(it)) } ?: listOf("Camera to IMU: not reported"))
    }

/** Below "Phone's own values" on the settings page: whether recordings can do with them. */
fun ownValuesDetail(o: OwnValues): String = when {
    o.intrinsics != null -> Text.OWN_VALUES_DETAIL
    o == OwnValues() -> Text.NO_OWN_VALUES
    else -> Text.NO_OWN_INTRINSICS
}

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
 * one or the phone's own values, or none if the phone reports no lens values either.
 */
fun recordingCalibration(s: AppState): String = "Calibration: " + when {
    s.chosenCalibration() != null -> s.chosenCalibration()!!.name
    s.measurements.camera.ownCalibration -> "phone's own values"
    else -> "none"
}

/** Below this error a calibration is good; up to [USABLE_ERROR_PX] it will do. */
const val GOOD_ERROR_PX = 0.5
const val USABLE_ERROR_PX = 1.0

/** A calibration that was worked out, in a headline and what is known about it. */
fun resultSummary(r: CalibrationResult, own: OwnValues = OwnValues()): Pair<String, List<String>> {
    val verdict = when {
        r.errorPx < GOOD_ERROR_PX -> "Good calibration"
        r.errorPx < USABLE_ERROR_PX -> "Usable calibration"
        else -> "Poor calibration – better try again"
    }
    val ownError = r.ownErrorPx?.let { "With the phone's own values: ${formatError(it)}" }
    val noImu = r.imuProblem?.let(Text.imuProblem::getValue)
    val on = if (r.values.testViews > 0) " on the test views" else ""
    return verdict to listOfNotNull("Accuracy: ${formatError(r.errorPx)}$on (below $GOOD_ERROR_PX is good)", ownError) + calibrationValues(r.values, own) + listOfNotNull(noImu) + r.comparison
}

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
