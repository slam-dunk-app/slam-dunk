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
 */
enum class PageId { STATUS, RECORDINGS, SETTINGS }

enum class DropId { STATUS, RECORDINGS, SHUTTER, SETTINGS }

enum class CameraAccess { GRANTED, DENIED, BUSY }

enum class Access { GRANTED, DENIED }

/** Location also has a system-wide switch, separate from the app's permission. */
enum class LocationAccess { GRANTED, DENIED, OFF }

/**
 * Network access, which laptops need to fetch recordings and to pair: DENIED while the system can
 * still ask (its dialog), BLOCKED once only the app's settings can allow it.
 */
enum class NetworkAccess { GRANTED, DENIED, BLOCKED }

/** MAGNETOMETER and BAROMETER need no permission: they only name status rows. */
enum class Sensor { CAMERA, IMU, GPS, MAGNETOMETER, BAROMETER }

enum class Level { WARNING, ERROR }

/** The settings that are switches. */
enum class Setting { AUTO_CAMERA, AUTO_FRAME_RATE, AUTO_EXPOSURE, AUTO_GRID, LOSSLESS_IMAGES, IMU, GPS, MAGNETOMETER, BAROMETER }

data class Permissions(
    val camera: CameraAccess = CameraAccess.GRANTED,
    /** Motion sensors (IMU). Android has no permission for them; kept for the design's sake. */
    val motion: Access = Access.GRANTED,
    val location: LocationAccess = LocationAccess.GRANTED,
    /**
     * Network access, which laptops need to fetch recordings: the local network permission
     * (Android 17 and later), and network access at all, which the user can turn off too.
     */
    val localNetwork: NetworkAccess = NetworkAccess.GRANTED,
)

/** What the user turned on and chose. The camera is always recorded. */
data class Settings(
    val imu: Boolean = true,
    val gps: Boolean = true,
    val magnetometer: Boolean = true,
    val barometer: Boolean = true,
    /** What the user asked for; the rate in use may differ (see FrameRate.kt). */
    val frameRate: FrameRateSetting = FrameRateSetting.Auto,
    /** What the user asked for; the camera in use may differ (see Cameras.kt). */
    val camera: CameraSetting = CameraSetting.Auto,
    /** Who decides the exposure, and how (see Exposure.kt). */
    val exposure: ExposureSetting = ExposureSetting(),
    /** The power grid the exposure times are whole flicker periods of (see Grid.kt). */
    val grid: GridSetting = GridSetting.Auto,
    /** Images as the camera delivered them, rather than as JPEG (about 6 times smaller). */
    val losslessImages: Boolean = false,
) {
    /** Whether a switch is on. */
    operator fun get(s: Setting) = when (s) {
        Setting.AUTO_CAMERA -> camera == CameraSetting.Auto
        Setting.IMU -> imu
        Setting.GPS -> gps
        Setting.MAGNETOMETER -> magnetometer
        Setting.BAROMETER -> barometer
        Setting.AUTO_FRAME_RATE -> frameRate == FrameRateSetting.Auto
        Setting.AUTO_EXPOSURE -> exposure.auto
        Setting.AUTO_GRID -> grid == GridSetting.Auto
        Setting.LOSSLESS_IMAGES -> losslessImages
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
    /** The paired laptops (their ids) that have fetched and checked it. */
    val onLaptops: List<String> = emptyList(),
)

/** A laptop running the hub, paired by its code (behaviour.md, "Laptops"). */
data class Laptop(
    /** The hub's id, from its pairing code. */
    val id: String,
    val name: String,
    /** Talking to the app now: it fetched something in the last few seconds. */
    val connected: Boolean = false,
    /** Wall-clock time of the last contact, ms since the epoch; null if there was none yet. */
    val lastSeen: Long? = null,
)

/** A recording a laptop is fetching now. [fraction] is 0–1. */
data class Sending(val recordingId: String, val laptopId: String, val fraction: Double)

/** The pairing code seen last in the feed, so it isn't offered on every frame. */
data class CodeSeen(val laptopId: String, val at: Double)

/** What a laptop's pairing code says the user sees: its id and name. */
data class LaptopCode(val id: String, val name: String)

/** What the sensors deliver, as measured. The status page shows these. */
data class Measurements(
    /** Every camera of the device, as reported and checked (see Cameras.kt). */
    val cameras: List<DeviceCamera> = listOf(DeviceCamera("0", Facing.BACK, 72.0, true, FRAME_RATES)),
    /**
     * The camera in use, as measured; its capabilities are those of every camera unless a camera
     * says otherwise (see [cameraCapabilities]).
     */
    val camera: Camera = Camera(),
    val imu: Imu = Imu(),
    val gps: Gps = Gps(),
    /** The magnetometer as measured; null if the device has none the app can record. */
    val magnetometer: Stream? = Stream(100),
    /** The barometer as measured; null if the device has none (many phones don't). */
    val barometer: Stream? = Stream(25),
    val freeBytes: Long = 0,
    /** Recordings stay until the user deletes them. Always true in an app; the web may lose them. */
    val storageKept: Boolean = true,
    /** Bytes written per second of recording, at the rate in use. */
    val dataRate: Double = 1.0,
    /**
     * The local power grid in Hz, guessed from the country (see Grid.kt). Shown only as the grid in
     * use while the grid setting is automatic; the country never is.
     */
    val mainsHz: Int = 50,
) {
    /** What the camera can do: the capability lines (behaviour.md, "Capabilities"). */
    data class Camera(
        val height: Int = 720,
        /** Frames per second as measured. */
        val fps: Int = 30,
        /** The app sets exposure time and ISO itself. */
        val manualExposure: Boolean = true,
        val focus: Focus = Focus.LOCKED,
        /** Where a locked focus is, in metres; null for infinity. */
        val focusM: Double? = null,
        val stabilisation: Stabilisation = Stabilisation.OFF,
        /** The camera's own distortion correction; unknown where the platform can't say. */
        val distortionCorrection: DistortionCorrection = DistortionCorrection.OFF,
        /** The camera's edge enhancement (sharpening); unknown where the platform can't say. */
        val edgeEnhancement: EdgeEnhancement = EdgeEnhancement.OFF,
        /** White balance: locked when recording starts, or automatic where it can't be locked. */
        val whiteBalance: WhiteBalance = WhiteBalance.LOCKED,
        val frameTiming: Timing = Timing.SAMPLE,
        /** The rolling shutter's readout time the frames report, or null if they don't. */
        val readoutMs: Double? = null,
    )

    enum class Focus { LOCKED, FIXED, AUTOMATIC, UNKNOWN }

    enum class Stabilisation { OFF, ON, UNKNOWN }

    enum class DistortionCorrection { OFF, ON, UNKNOWN }

    enum class EdgeEnhancement { OFF, ON, UNKNOWN }

    enum class WhiteBalance { LOCKED, AUTOMATIC, UNKNOWN }

    /**
     * When a frame or sample was taken: its own timestamp (for frames, the start of exposure), or
     * only when it arrived.
     */
    enum class Timing { SAMPLE, ARRIVAL }

    /** A sensor that delivers samples at a rate, as measured. */
    data class Stream(val rateHz: Int)

    data class Imu(
        val available: Boolean = true,
        val rateHz: Int = 200,
        /** The IMU's timestamps are on the camera's clock, or can be converted onto it. */
        val onCameraClock: Boolean = true,
        /** Uncalibrated gyroscope and accelerometer: no bias correction from the platform. */
        val raw: Boolean = true,
        /** The values are rounded (some browsers do). */
        val rounded: Boolean = false,
        val sampleTiming: Timing = Timing.SAMPLE,
    )

    /** [accuracyM] is null until the first fix. */
    data class Gps(val accuracyM: Double? = null, val intervalS: Int = 1)
}

data class Card(
    val id: Int,
    val level: Level,
    val text: String,
    val shownAt: Double,
    /** Errors stay until dismissed; warnings go after a while. */
    val sticky: Boolean,
    /**
     * A card that offers something in place of the cross, or isn't a problem: PAIR offers a
     * laptop's code, LOCAL_NETWORK asks for network access to pair (Allow, or Open settings once
     * only the app's settings can allow it); WAITING for the laptop to reach the phone, HOTSPOT
     * when it hasn't, PAIRED once it has.
     */
    val kind: Kind? = null,
    /** The laptop a pairing card is about. */
    val laptop: LaptopCode? = null,
    /**
     * The code came from a link opened in another app, not from the feed: the card offering it
     * stays for motion.pairing.openedOfferFor, as no code in view keeps it.
     */
    val opened: Boolean = false,
) {
    enum class Kind { PAIR, WAITING, HOTSPOT, PAIRED, LOCAL_NETWORK }

    /** Between Pair and the laptop reaching the phone. */
    val pairing: Boolean get() = kind == Kind.WAITING || kind == Kind.HOTSPOT

    /** Offers a laptop's code: stays while it's in view. */
    val offers: Boolean get() = kind == Kind.PAIR || kind == Kind.LOCAL_NETWORK
}

data class Page(
    val id: PageId,
    /** "closing" lasts motion.page.closeDuration; the drops already fly back meanwhile. */
    val phase: Phase,
    val since: Double,
    /** The recording whose actions are shown, on the recordings page. */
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
    /** The camera it records with, kept until it stops whatever the settings or cameras do. */
    val cameraId: String? = null,
)

/** A recording deleted a moment ago, which can still be brought back. */
data class Deleted(val recording: Recording, val at: Double)

data class AppState(
    val permissions: Permissions = Permissions(),
    val settings: Settings = Settings(),
    val measurements: Measurements = Measurements(),
    val recordings: List<Recording> = emptyList(),
    val recording: ActiveRecording? = null,
    val page: Page? = null,
    val card: Card? = null,
    /**
     * Deleting hides a recording first; its files go once this is cleared without an undo (on the
     * next delete, after motion.recordings.undoWindow, or when the page closes). See [forgotten].
     */
    val deleted: Deleted? = null,
    val nextId: Int = 1,
    /** Paired laptops, oldest pairing first. */
    val laptops: List<Laptop> = emptyList(),
    val sending: Sending? = null,
    val codeSeen: CodeSeen? = null,
    /**
     * Pair, Allow or Open settings tapped without network access: allowing it pairs with this
     * laptop, within motion.pairing.allowWithin, even once the card has gone.
     */
    val pendingPair: PendingPair? = null,
)

data class PendingPair(val laptop: LaptopCode, val at: Double)

sealed interface Event {
    /** Tap on a drop on the main screen, or on the close button it became. */
    data class TapDrop(val drop: PageId) : Event

    data object TapShutter : Event

    /** The platform's back gesture or button. */
    data object Back : Event

    /** The fix on a pinned problem or on the camera message: Allow, Grant access, Retry. */
    data class RequestAccess(val sensor: Sensor) : Event

    data class ToggleSetting(val setting: Setting) : Event

    /** Tap on a camera of the camera list: a manual choice. */
    data class PickCamera(val id: String) : Event

    /** Tap on a rate of the frame rate control: a manual choice. */
    data class PickFrameRate(val fps: Int) : Event

    /** Tap on a segment of the exposure control. */
    data class PickExposure(val choice: ExposureChoice) : Event

    /** Tap on a segment of the power grid control. */
    data class PickGrid(val mainsHz: Int) : Event

    /** A fix that leads to another page: the open page gives way to it. */
    data class OpenPage(val page: PageId) : Event

    /** The camera's rates changed: a rate failed its check, the settings came from a backup. */
    data class FrameRatesChanged(val frameRates: List<Int>) : Event

    /** The device's cameras changed: the settings came from a backup made on another phone. */
    data class CamerasChanged(val cameras: List<DeviceCamera>) : Event

    /** The app started in a country on another power grid. */
    data class MainsChanged(val mainsHz: Int) : Event

    data class SelectRecording(val id: String) : Event

    data class DeleteRecording(val id: String) : Event

    /** Bring back the recording deleted last, while its undo card is up. */
    data object UndoDelete : Event

    data object DismissCard : Event

    /** Something outside the app changed: permissions, the camera got busy or came back. */
    data class PermissionsChanged(
        val camera: CameraAccess? = null,
        val motion: Access? = null,
        val location: LocationAccess? = null,
        val localNetwork: NetworkAccess? = null,
    ) : Event

    data object StorageFull : Event

    /** The user left the app: a recording stops. */
    data object AppClosed : Event

    /** Writing the recording failed for another reason than a full storage. */
    data object WriteFailed : Event

    /**
     * A recording with a fixed exposure got no frame taken with it in time (behaviour.md,
     * "Exposure"): it has no images, so it stops and is discarded.
     */
    data object ExposureNotFixed : Event

    /** New measurements from the sensors and the storage. */
    data class Measured(val measurements: Measurements) : Event

    /** The recordings on disk, newest first. */
    data class RecordingsChanged(val recordings: List<Recording>) : Event

    /** The feed shows a laptop's pairing code (the app looks a few times a second). */
    data class CodeSeen(val laptop: LaptopCode) : Event

    /** A pairing link opened the app: the hub's code, scanned with the phone's camera app. */
    data class CodeOpened(val laptop: LaptopCode) : Event

    /** Pair on the pairing card. The app asks the system for network access first. */
    data object Pair : Event

    /**
     * Allow or Open settings on the network access card or pinned card. The app then asks the
     * system, or opens its settings, and reports the answer with PermissionsChanged.
     */
    data object AllowLocalNetwork : Event

    /** Remove on a laptop in settings. */
    data class RemoveLaptop(val id: String) : Event

    /** The app's report: which laptops are connected, when each was last seen. */
    data class LaptopsChanged(val laptops: List<Laptop>) : Event

    /** The app's report: what is being sent now, or nothing. */
    data class SendingChanged(val sending: Sending?) : Event

    /** A laptop has fetched and checked a recording. */
    data class RecordingFetched(val recordingId: String, val laptopId: String) : Event

    /** Time passed. */
    data object Tick : Event
}

data class Timing(
    val closeDuration: Double,
    val cardAutoDismiss: Double,
    val undoWindow: Double,
    /** A pairing code is offered again after this long out of view. */
    val reofferAfter: Double,
    /** After Pair, the laptop is waited for this long before the hotspot card. */
    val confirmWithin: Double,
    /** After asking for network access to pair, allowing it this long after still pairs. */
    val allowWithin: Double,
    /** A code from an opened link is offered this long. */
    val openedOfferFor: Double,
)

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
    /**
     * Simulate the camera following the rate in use: its measured fps and the data rate change
     * with it (the mock's behaviour; tests only). The app measures instead.
     */
    val simulateCamera: Boolean = false,
)

fun AppState.pageOpen(): Boolean = page?.phase == Page.Phase.OPEN

fun AppState.canRecord(): Boolean =
    permissions.camera == CameraAccess.GRANTED &&
        (recording != null || (!storageFull(measurements) && cameraUsable()))

/** The camera can do at least one of the frame rates. */
fun AppState.cameraUsable(): Boolean = camera()?.let(::usable) == true

/**
 * The camera that records now (see Cameras.kt): during a recording the one it started with, else
 * the one the setting and the cameras give. Null on a device without one.
 */
fun AppState.camera(): DeviceCamera? {
    val kept = recording?.cameraId?.let { id -> measurements.cameras.firstOrNull { it.id == id } }
    return kept ?: cameraInUse(settings.camera, measurements.cameras)
}

/** The capabilities of the camera in use: what all cameras have, with its own differences. */
fun AppState.cameraCapabilities(): Measurements.Camera =
    camera()?.capabilities?.applyTo(measurements.camera) ?: measurements.camera

/** The rates the camera in use can do, with the phone's auto-exposure where that runs it. */
fun AppState.cameraRates(): List<Int> {
    val c = camera() ?: return emptyList()
    val phone = phoneExposes(settings.exposure, cameraCapabilities().manualExposure)
    return if (phone) c.autoFrameRates ?: c.frameRates else c.frameRates
}

/** The power grid the app goes by: the one set, else the one guessed. */
fun AppState.grid(): Int = gridInUse(settings.grid, measurements.mainsHz)

/** The exposure time the app holds, in ms; null where the phone's auto-exposure decides. */
fun AppState.heldExposure(): Double? = heldExposureMs(settings.exposure, cameraCapabilities().manualExposure, grid())

/** The rates possible: those the camera can do that fit the exposure time (see Exposure.kt). */
fun AppState.possibleRates(): List<Int> = ratesFitting(cameraRates(), heldExposure())

/** The rate the camera records at now; null if it can do none. */
fun AppState.frameRate(): Int? = rateInUse(settings.frameRate, possibleRates())

/**
 * A time of the exposure control fits the frame rate. Only a manual rate limits the time;
 * automatic picks a rate the time fits (behaviour.md, "Exposure").
 */
fun AppState.exposureFits(c: ExposureChoice): Boolean {
    if (c !is ExposureChoice.Periods || settings.frameRate == FrameRateSetting.Auto) return true
    val rate = frameRate() ?: return true
    return fitsFrame(exposureMs(c, grid()), rate)
}

/** Whether the platform's back does something here; if not, it leaves the app as usual. */
fun AppState.handlesBack(): Boolean = pageOpen()

fun update(s: AppState, e: Event, ctx: Context): AppState {
    val next = apply(s, e, ctx)
    return if (next === s) s else announce(s, if (ctx.simulateCamera) retime(next) else next, ctx)
}

/**
 * A new rate in use: the camera restarts with it and delivers that many frames, and the data
 * written per second scales with them. Never during a recording, which keeps the rate it started
 * with; a change found meanwhile takes effect when it stops. (The mock's simulation.)
 */
private fun retime(s: AppState): AppState {
    val to = s.frameRate()
    val m = s.measurements
    if (s.recording != null || to == null || to == m.camera.fps) return s
    return s.copy(measurements = m.copy(camera = m.camera.copy(fps = to), dataRate = m.dataRate * to / m.camera.fps))
}

/**
 * A new problem shows once as a warning card. Not while a page is open (the status page lists
 * every problem), and never over an error card that waits to be dismissed.
 */
private fun announce(before: AppState, after: AppState, ctx: Context): AppState {
    if (after.page != null || after.card?.sticky == true) return after
    // A problem that got worse (storage: low, then full) counts as new, and so does another
    // problem of the same sensor (the camera: a manual rate, then a chosen camera that's gone).
    fun key(i: Issue) = "${i.id}:${i.level}:${i.title}"
    val known = issues(before).map(::key).toSet()
    val fresh = issues(after).firstOrNull { key(it) !in known && it.card != null } ?: return after
    return withCard(after, fresh.level, fresh.card!!, ctx, fresh.level == Level.ERROR)
}

private fun apply(s: AppState, e: Event, ctx: Context): AppState = when (e) {
    is Event.TapDrop -> when {
        s.recording != null -> s
        s.page?.phase == Page.Phase.OPEN -> close(s, ctx)
        else -> s.copy(card = null, page = Page(e.drop, Page.Phase.OPEN, ctx.now, null))
    }

    Event.Back -> if (s.pageOpen()) close(s, ctx) else s

    Event.TapShutter -> when {
        s.pageOpen() || !s.canRecord() -> s
        s.recording != null -> stopRecording(s, ctx, null)
        else -> s.copy(
            card = null,
            // Sending pauses while recording (behaviour.md, "Laptops").
            sending = null,
            recording = ActiveRecording(ctx.newRecordingId, ctx.now, ctx.wall, s.measurements.freeBytes, s.camera()?.id),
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
                Sensor.MAGNETOMETER, Sensor.BAROMETER -> p
            },
        )
    }

    is Event.ToggleSetting -> when (e.setting) {
        // Off keeps the camera in use, now as a manual choice, like the frame rate.
        Setting.AUTO_CAMERA -> {
            val used = s.camera()
            val choice = if (s.settings.camera == CameraSetting.Auto && used != null) {
                CameraSetting.Chosen(used.id, cameraName(used, s.measurements.cameras))
            } else {
                CameraSetting.Auto
            }
            s.copy(settings = s.settings.copy(camera = choice))
        }
        Setting.IMU -> s.copy(settings = s.settings.copy(imu = !s.settings.imu))
        Setting.GPS -> s.copy(settings = s.settings.copy(gps = !s.settings.gps))
        Setting.MAGNETOMETER -> s.copy(settings = s.settings.copy(magnetometer = !s.settings.magnetometer))
        Setting.BAROMETER -> s.copy(settings = s.settings.copy(barometer = !s.settings.barometer))
        Setting.LOSSLESS_IMAGES -> s.copy(settings = s.settings.copy(losslessImages = !s.settings.losslessImages))
        Setting.AUTO_EXPOSURE -> {
            val on = s.settings.exposure
            s.copy(settings = s.settings.copy(exposure = on.copy(auto = !on.auto)))
        }
        // Off keeps the grid in use, now set, like the frame rate.
        Setting.AUTO_GRID -> {
            val choice = if (s.settings.grid == GridSetting.Auto) GridSetting.Set(s.grid()) else GridSetting.Auto
            s.copy(settings = s.settings.copy(grid = choice))
        }
        // Off keeps the rate in use, now as a manual choice, so nothing changes until one is picked.
        Setting.AUTO_FRAME_RATE -> {
            val choice = if (s.settings.frameRate == FrameRateSetting.Auto) {
                s.frameRate()?.let { FrameRateSetting.Manual(it) } ?: FrameRateSetting.Auto
            } else {
                FrameRateSetting.Auto
            }
            s.copy(settings = s.settings.copy(frameRate = choice))
        }
    }

    is Event.PickCamera -> {
        // Only cameras that can record take taps, and only while automatic is off.
        val all = s.measurements.cameras
        val picked = all.firstOrNull { it.id == e.id }
        if (s.settings.camera == CameraSetting.Auto || picked == null || !usable(picked)) {
            s
        } else {
            val choice = CameraSetting.Chosen(picked.id, cameraName(picked, all))
            if (s.settings.camera == choice) s else s.copy(settings = s.settings.copy(camera = choice))
        }
    }

    is Event.PickFrameRate -> when {
        // Only rates the camera can do take taps, and only while automatic is off.
        s.settings.frameRate == FrameRateSetting.Auto || e.fps !in s.possibleRates() -> s
        s.settings.frameRate == FrameRateSetting.Manual(e.fps) -> s
        else -> s.copy(settings = s.settings.copy(frameRate = FrameRateSetting.Manual(e.fps)))
    }

    is Event.PickExposure -> {
        // Only while automatic is off, and a time only with manual exposure and if it fits.
        val on = s.settings.exposure
        val manual = s.cameraCapabilities().manualExposure
        val time = e.choice is ExposureChoice.Periods
        if (on.auto || on.choice == e.choice || (time && (!manual || !s.exposureFits(e.choice)))) {
            s
        } else {
            s.copy(settings = s.settings.copy(exposure = on.copy(choice = e.choice)))
        }
    }

    is Event.PickGrid -> when {
        // Only while automatic is off.
        s.settings.grid == GridSetting.Auto || e.mainsHz !in GRIDS -> s
        s.settings.grid == GridSetting.Set(e.mainsHz) -> s
        else -> s.copy(settings = s.settings.copy(grid = GridSetting.Set(e.mainsHz)))
    }

    is Event.OpenPage ->
        // From one page straight to another: no stack, so closing it leads to the main screen.
        if (s.recording != null || s.page?.id == e.page) {
            s
        } else {
            forget(s).copy(card = null, page = Page(e.page, Page.Phase.OPEN, ctx.now, null))
        }

    is Event.FrameRatesChanged -> {
        val used = s.camera()
        if (used == null || e.frameRates == used.frameRates) {
            s
        } else {
            val cameras = s.measurements.cameras.map { 
                // A rate that fails fails with either exposure.
                if (it.id == used.id) it.copy(frameRates = e.frameRates, autoFrameRates = it.autoFrameRates?.filter { r -> r in e.frameRates }) else it
            }
            s.copy(measurements = s.measurements.copy(cameras = cameras))
        }
    }

    is Event.CamerasChanged ->
        if (e.cameras == s.measurements.cameras) s else s.copy(measurements = s.measurements.copy(cameras = e.cameras))

    is Event.MainsChanged ->
        if (e.mainsHz == s.measurements.mainsHz) s else s.copy(measurements = s.measurements.copy(mainsHz = e.mainsHz))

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

    Event.DismissCard -> if (s.card != null) s.copy(card = null) else s

    is Event.PermissionsChanged -> {
        val p = s.permissions
        val next = s.copy(
            permissions = Permissions(
                e.camera ?: p.camera,
                e.motion ?: p.motion,
                e.location ?: p.location,
                e.localNetwork ?: p.localNetwork,
            ),
        )
        if (next == s) {
            s
        } else if (next.recording != null && !next.canRecord()) {
            stopRecording(next, ctx, "Recording stopped: camera lost.")
        } else {
            followAccess(next, ctx)
        }
    }

    Event.StorageFull ->
        // Something else filled the storage: what was written so far stays, nothing more fits.
        if (s.recording == null) {
            s.copy(measurements = s.measurements.copy(freeBytes = 0))
        } else {
            stopRecording(s, ctx, "Recording stopped: storage full.", filledByOthers = true)
        }

    Event.AppClosed -> stopRecording(s, ctx, "Recording stopped: app closed.")

    Event.WriteFailed -> stopRecording(s, ctx, "Recording stopped: can't write to storage.")
    Event.ExposureNotFixed -> s.recording?.let { r ->
        val discarded = s.copy(recording = null, measurements = s.measurements.copy(freeBytes = r.startFree))
        withCard(discarded, Level.ERROR, Text.EXPOSURE_NOT_FIXED, ctx, true)
    } ?: s

    is Event.Measured -> if (e.measurements == s.measurements) s else s.copy(measurements = e.measurements)

    is Event.RecordingsChanged -> {
        val page = s.page
        // A deleted recording stays hidden while it can still come back.
        val recordings = e.recordings.filter { it.id != s.deleted?.recording?.id }
        val selected = page?.selected?.takeIf { id -> recordings.any { it.id == id } }
        if (recordings == s.recordings) s else s.copy(recordings = recordings, page = page?.copy(selected = selected))
    }

    is Event.CodeSeen -> {
        // A code in view the whole time is offered once; again only after it was gone a while.
        val seen = s.codeSeen
        val again = seen?.laptopId == e.laptop.id && ctx.now - seen.at < ctx.timing.reofferAfter
        val next = s.copy(codeSeen = CodeSeen(e.laptop.id, ctx.now))
        val card = s.card
        // The card offering this code stays while the code is in view.
        if (card?.offers == true && card.laptop?.id == e.laptop.id) {
            return next.copy(card = card.copy(shownAt = ctx.now))
        }
        // Pair was tapped: the code stays on the hub until the laptop has reached the phone.
        if (card?.pairing == true && card.laptop?.id == e.laptop.id) return next
        val paired = s.laptops.firstOrNull { it.id == e.laptop.id }
        if (again || s.recording != null || s.page != null || s.card?.sticky == true || paired?.connected == true) {
            next
        } else {
            offer(next, e.laptop, ctx)
        }
    }

    is Event.CodeOpened -> {
        // The user asked for this: it's offered at once, over a page or a card waiting to be
        // dismissed. Not while recording.
        if (s.recording != null) return s
        // The page closes, but a deleted recording can still come back until the undo window ends.
        val shown = if (s.page != null) s.copy(page = null) else s
        val card = shown.card
        // Pair was tapped already: waiting for the laptop goes on.
        if (card?.pairing == true && card.laptop?.id == e.laptop.id) return shown
        if (shown.laptops.firstOrNull { it.id == e.laptop.id }?.connected == true) {
            return withCard(shown, Level.WARNING, Text.pairedText(e.laptop.name), ctx, false, Card.Kind.PAIRED, e.laptop)
        }
        offer(shown, e.laptop, ctx, opened = true)
    }

    Event.Pair -> {
        val laptop = s.card?.takeIf { it.kind == Card.Kind.PAIR }?.laptop
        if (laptop == null) {
            s
        } else if (s.permissions.localNetwork == NetworkAccess.GRANTED) {
            startPairing(s, laptop, ctx)
        } else {
            // Without access, nothing is paired until it's allowed: the app asks the system meanwhile.
            askAccess(s.copy(pendingPair = PendingPair(laptop, ctx.now)), laptop, ctx, s.card?.opened == true)
        }
    }

    // The app then asks the system, or opens its settings; scenarios report it granted right away.
    Event.AllowLocalNetwork -> {
        val laptop = s.card?.takeIf { it.kind == Card.Kind.LOCAL_NETWORK }?.laptop
        if (laptop != null) s.copy(pendingPair = PendingPair(laptop, ctx.now)) else s
    }

    is Event.RemoveLaptop -> if (s.laptops.none { it.id == e.id }) {
        s
    } else {
        s.copy(
            laptops = s.laptops.filter { it.id != e.id },
            recordings = s.recordings.map { r ->
                if (e.id in r.onLaptops) r.copy(onLaptops = r.onLaptops - e.id) else r
            },
            sending = s.sending?.takeUnless { it.laptopId == e.id },
        )
    }

    is Event.LaptopsChanged -> {
        val report = e.laptops.associateBy { it.id }
        val laptops = s.laptops.map { l ->
            report[l.id]?.let { l.copy(connected = it.connected, lastSeen = it.lastSeen) } ?: l
        }
        val card = s.card
        val laptop = card?.laptop
        if (card?.pairing == true && laptop != null && laptops.any { it.id == laptop.id && it.connected }) {
            // The laptop waited for has reached the phone: paired.
            withCard(s.copy(laptops = laptops), Level.WARNING, Text.pairedText(laptop.name), ctx, false, Card.Kind.PAIRED, laptop)
        } else if (laptops == s.laptops) {
            s
        } else {
            s.copy(laptops = laptops)
        }
    }

    is Event.SendingChanged -> {
        val to = e.sending
        if (to != null && (s.recording != null || s.laptops.none { it.id == to.laptopId })) s else s.copy(sending = to)
    }

    is Event.RecordingFetched -> if (s.laptops.none { it.id == e.laptopId }) {
        s
    } else {
        s.copy(
            recordings = s.recordings.map { r ->
                if (r.id == e.recordingId && e.laptopId !in r.onLaptops) r.copy(onLaptops = r.onLaptops + e.laptopId) else r
            },
            sending = s.sending?.takeUnless { it.recordingId == e.recordingId },
        )
    }

    Event.Tick -> {
        var next = if (s.recording != null && ctx.simulateStorage) recordingTick(s, ctx) else s
        val page = s.page
        if (page?.phase == Page.Phase.CLOSING && ctx.now - page.since >= ctx.timing.closeDuration) {
            next = next.copy(page = null)
        }
        val pending = s.pendingPair
        if (pending != null && ctx.now - pending.at >= ctx.timing.allowWithin) next = next.copy(pendingPair = null)
        val card = s.card
        if (card?.kind == Card.Kind.WAITING) {
            // Still not there: it's probably not on the phone's hotspot.
            val laptop = card.laptop
            if (laptop != null && ctx.now - card.shownAt >= ctx.timing.confirmWithin) {
                next = withCard(next, Level.WARNING, Text.hotspotText(laptop.name), ctx, true, Card.Kind.HOTSPOT, laptop)
            }
        } else if (card != null && !card.sticky && ctx.now - card.shownAt >= if (card.opened) ctx.timing.openedOfferFor else ctx.timing.cardAutoDismiss) {
            next = next.copy(card = null)
        }
        val deleted = s.deleted
        if (deleted != null && ctx.now - deleted.at >= ctx.timing.undoWindow) next = forget(next)
        next
    }
}

/**
 * Offers a laptop's code: Pair, or, when only the app's settings can allow network access, the
 * card that says so (behaviour.md, "Laptops").
 */
private fun offer(s: AppState, laptop: LaptopCode, ctx: Context, opened: Boolean = false): AppState {
    // Another laptop's code: what was asked for before doesn't pair any more.
    val next = if (s.pendingPair?.laptop?.id == laptop.id) s else s.copy(pendingPair = null)
    val access = next.permissions.localNetwork
    return if (access == NetworkAccess.BLOCKED || (access == NetworkAccess.DENIED && next.pendingPair != null)) {
        askAccess(next, laptop, ctx, opened)
    } else {
        withCard(next, Level.WARNING, Text.pairText(laptop.name), ctx, false, Card.Kind.PAIR, laptop, opened)
    }
}

/** Network access is off: the card asks for it, to pair with the laptop. */
private fun askAccess(s: AppState, laptop: LaptopCode, ctx: Context, opened: Boolean = false): AppState =
    withCard(s, Level.WARNING, Text.localNetworkText(laptop.name), ctx, false, Card.Kind.LOCAL_NETWORK, laptop, opened)

/**
 * Pair tapped with network access: the app keeps a new key, and the two are paired once the
 * laptop has reached the phone with it. Meanwhile, waiting for the laptop.
 */
private fun startPairing(s: AppState, laptop: LaptopCode, ctx: Context): AppState {
    val fresh = Laptop(laptop.id, laptop.name)
    val known = s.laptops.any { it.id == laptop.id }
    val laptops = if (known) s.laptops.map { if (it.id == laptop.id) fresh else it } else s.laptops + fresh
    return withCard(s.copy(laptops = laptops, pendingPair = null), Level.WARNING, Text.waitingText(laptop.name), ctx, false, Card.Kind.WAITING, laptop)
}

/**
 * Network access changed. Allowed after the user asked to pair: pairing, even if the card has
 * gone meanwhile. Otherwise a card offering a code offers what the access allows now.
 */
private fun followAccess(changed: AppState, ctx: Context): AppState {
    val access = changed.permissions.localNetwork
    // Checked here too: no time passes for the app while it's away in the system's settings.
    val pending = changed.pendingPair?.takeIf { ctx.now - it.at < ctx.timing.allowWithin }
    val s = if (changed.pendingPair != null && pending == null) changed.copy(pendingPair = null) else changed
    if (pending != null && access == NetworkAccess.GRANTED && s.recording == null) return startPairing(s, pending.laptop, ctx)
    val card = s.card
    val laptop = card?.laptop
    if (card == null || laptop == null || !card.offers || pending?.laptop?.id == laptop.id) return s
    val wanted = if (access == NetworkAccess.BLOCKED) Card.Kind.LOCAL_NETWORK else Card.Kind.PAIR
    return if (card.kind == wanted) s else offer(s, laptop, ctx, card.opened)
}

private fun close(s: AppState, ctx: Context): AppState =
    s.page?.let { forget(s).copy(page = it.copy(phase = Page.Phase.CLOSING, since = ctx.now)) } ?: s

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

private fun withCard(
    s: AppState,
    level: Level,
    text: String,
    ctx: Context,
    sticky: Boolean,
    kind: Card.Kind? = null,
    laptop: LaptopCode? = null,
    opened: Boolean = false,
): AppState = s.copy(card = Card(s.nextId, level, text, ctx.now, sticky, kind, laptop, opened), nextId = s.nextId + 1)
