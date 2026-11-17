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
        CameraAccess.GRANTED -> if (!cameraUsable(m)) {
            list += Issue(
                Sensor.CAMERA, Level.ERROR, "Camera not supported", "It can't record at any of the frame rates.",
                null, "Camera not supported – can't record",
            )
        }
    }
    if (!m.camera.stabilisationOff) {
        list += Issue(
            Sensor.CAMERA, Level.WARNING, "Stabilisation stays on", "This lens can't turn it off; images may wobble.",
            null, "Stabilisation stays on – images may wobble",
        )
    }
    val chosen = unavailableChoice(on.frameRate, m.camera.frameRates)
    val used = s.frameRate()
    if (chosen != null && used != null) {
        list += Issue(
            Sensor.CAMERA, Level.WARNING, "$chosen fps not available", "This camera records at $used fps.",
            "Change", "$chosen fps not available – recording at $used fps", opens = PageId.SETTINGS,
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
    val camera = if (p.camera == CameraAccess.GRANTED && !cameraUsable(m)) {
        Row(Sensor.CAMERA, IconName.CAMERA, "Camera", RowState.ERROR, "Unsupported", "None of the frame rates")
    } else if (p.camera == CameraAccess.GRANTED) {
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
        Setting.AUTO_FRAME_RATE to SettingText("Automatic frame rate", "Best rate for this camera and the local lights"),
    )
    const val FRAME_RATE_GROUP = "Frame rate"
    val pageTitle = mapOf(PageId.STATUS to "Status", PageId.SETTINGS to "Settings", PageId.RECORDINGS to "Recordings")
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
    val status = mapOf(
        Overall.OK to "Status: all fine",
        Overall.WARNING to "Status: recording degraded",
        Overall.ERROR to "Status: cannot record",
    )
}

/** "About 1.4 GB per minute": what a minute takes at the rate in use. */
fun perMinute(m: Measurements): String = "About ${formatSize(jsRound(m.dataRate * 60))} per minute"

/** The note while a manual choice can't be used on this camera, else null. */
fun frameRateNote(s: AppState): String? {
    val chosen = unavailableChoice(s.settings.frameRate, s.measurements.camera.frameRates) ?: return null
    val used = s.frameRate() ?: return null
    return "$chosen fps isn't available on this camera. Recording at $used fps."
}

/** What a screen reader says for a rate of the frame rate control. */
fun frameRateLabel(fps: Int, chosenButUnavailable: Boolean): String =
    "$fps frames per second${if (chosenButUnavailable) ", chosen, not available on this camera" else ""}"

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
