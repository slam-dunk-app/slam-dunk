package io.github.slam_dunk_app.core

import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * The design's scenarios (design/scenarios.json): named states (stills) and scripted sequences
 * (videos) that every platform renders the same way, for comparison. Port of
 * design/src/scenarios/index.ts.
 */
class Scenarios(text: String) {
    data class StateSpec(
        val feed: String = DEFAULT_FEED,
        val camera: CameraAccess = CameraAccess.GRANTED,
        val motion: Access = Access.GRANTED,
        val location: LocationAccess = LocationAccess.GRANTED,
        val imu: Boolean = true,
        val gps: Boolean = true,
        val magnetometer: Boolean = true,
        val barometer: Boolean = true,
        val losslessImages: Boolean = false,
        /** Null for the fixture's (or the profile's). */
        val imuOnCameraClock: Boolean? = null,
        /** Seconds the recording has been running, or null for not recording. */
        val recordingFor: Double? = null,
        val page: PageId? = null,
        /** Index of the selected recording on the recordings page. */
        val selected: Int? = null,
        /** Indices of the chosen calibrations, at most one for each camera; none for the factory's. */
        val calibration: List<Int> = emptyList(),
        val noCalibrations: Boolean = false,
        /** On the calibration pages, what shows its details: a saved calibration (by index), "own" (the factory's) or "result". */
        val details: String? = null,
        /** The camera being calibrated, by default the one in use; on the calibration page, one shown in full. */
        val calibrationCamera: String? = null,
        val calibrationWithImu: Boolean = true,
        /** The square size a laptop worked out from its screen, in mm; null without one. */
        val screenSquareMm: Double? = null,
        /** A calibration in progress; nothing moves it on. */
        val calibrating: CalibratingSpec? = null,
        /** A calibration worked out, on the new calibration page: the first fixture's values. */
        val result: ResultSpec? = null,
        val noRecordings: Boolean = false,
        val frameRate: FrameRateSetting = FrameRateSetting.Auto,
        val exposure: ExposureChoice = ExposureChoice.DEFAULT,
        /** Automatic (the grid guessed, [mainsHz]) or a grid set. */
        val grid: GridSetting = GridSetting.Auto,
        /** The device's cameras: a set of `fixtures.cameraSets`; null for the profile's, else the fixture's. */
        val cameraSet: String? = null,
        val cameraChoice: CameraSetting = CameraSetting.Auto,
        /** The rates the camera in use can do; null for the fixture's. */
        val frameRates: List<Int>? = null,
        /** The rates the camera in use can do with the phone's auto-exposure; null for [frameRates]. */
        val autoFrameRates: List<Int>? = null,
        /** The grid guessed from the country; null for the fixture's. */
        val mainsHz: Int? = null,
        /**
         * A device from `fixtures.profiles`: what its camera and IMU can do. (Scenarios of the web
         * version, `web`, play as this app on that device.)
         */
        val profile: String? = null,
        /** Paired laptops, oldest pairing first. */
        val laptops: List<LaptopSpec> = emptyList(),
        val localNetwork: NetworkAccess = NetworkAccess.GRANTED,
        /** A fixture recording (by index) being sent to a laptop (by index). */
        val sending: SendingSpec? = null,
        /** For each fixture recording (by index), the laptops (by index) that have it. */
        val onLaptops: List<List<Int>> = emptyList(),
    )

    /** [movingFor]: seconds the phone has been moved about for; null while views are taken. */
    data class CalibratingSpec(val views: Int, val sight: BoardSight, val movingFor: Double? = null, val computing: Boolean = false)

    /** [imu]: what moving about told of the IMU, "found", "noDistance" or an [ImuProblem]; null for the camera alone. */
    data class ResultSpec(val errorPx: Double, val ownErrorPx: Double? = null, val imu: String? = null)

    data class LaptopSpec(val name: String, val connected: Boolean = false, val lastSeenMinutesAgo: Double? = null)

    data class SendingSpec(val recording: Int, val laptop: Int, val fraction: Double)

    sealed interface Action {
        val at: Double

        data class Tap(override val at: Double, val target: String) : Action

        data class Back(override val at: Double) : Action

        data class Permissions(override val at: Double, val change: Event.PermissionsChanged) : Action

        data class StorageFull(override val at: Double) : Action

        /** The views allowed no calibration. */
        data class CalibrationFailed(override val at: Double) : Action

        /** The file picked to import isn't a calibration. */
        data class ImportFailed(override val at: Double) : Action

        data class FrameRates(override val at: Double, val frameRates: List<Int>) : Action

        /** The device's cameras become a set of `fixtures.cameraSets` (a backup from another phone). */
        data class Cameras(override val at: Double, val cameras: List<DeviceCamera>) : Action

        /** The feed shows a laptop's pairing code (see [codeLaptop]). */
        data class Code(override val at: Double, val laptop: String) : Action

        /** A laptop (by name) reaches the phone: it is connected. */
        data class Connect(override val at: Double, val laptop: String) : Action
    }

    data class Scenario(
        val name: String,
        val description: String,
        val state: StateSpec,
        val actions: List<Action>,
        /** Still: when to take the picture. Video: its length. In ms. */
        val at: Double,
        val video: Boolean,
    )

    val device: Viewport
    val timeZone: String
    val nowMs: Long
    val measurements: Measurements
    private val fixtures: List<Pair<JsonObject, Long>>

    /** Saved calibrations. None is chosen: the factory calibration is. */
    private val calibrations: List<Calibration>
    private val profiles: Map<String, JsonObject>
    /** Other devices' cameras, by name, for `cameraSet` and the "cameras" action. */
    val cameraSets: Map<String, List<DeviceCamera>>
    val stills: List<Scenario>
    val videos: List<Scenario>

    init {
        val root = Json.parseToJsonElement(text).jsonObject
        val d = root.obj("device")
        val safe = d.obj("safeArea")
        device = Viewport(d.num("width"), d.num("height"), Insets(safe.num("top"), safe.num("right"), safe.num("bottom"), safe.num("left")))
        timeZone = root.str("timeZone")
        nowMs = OffsetDateTime.parse(root.str("now")).toInstant().toEpochMilli()
        val f = root.obj("fixtures")
        val m = f.obj("measurements")
        measurements = Measurements(
            cameras = cameras(m.getValue("cameras").jsonArray),
            camera = camera(m.obj("camera"), Measurements.Camera()),
            imu = imu(m.obj("imu"), Measurements.Imu()),
            gps = gps(m.obj("gps")),
            magnetometer = stream(m, "magnetometer", null),
            barometer = stream(m, "barometer", null),
            freeBytes = m.getValue("freeBytes").jsonPrimitive.long,
            storageKept = m.bool("storageKept"),
            dataRate = m.num("dataRate"),
            mainsHz = m.num("mainsHz").toInt(),
        )
        cameraSets = f["cameraSets"]?.jsonObject.orEmpty().mapValues { cameras(it.value.jsonArray) }
        profiles = f["profiles"]?.jsonObject.orEmpty().mapValues { it.value.jsonObject }
        for ((name, p) in profiles) p["cameraSet"]?.jsonPrimitive?.content?.let { cameraSet(it, "profile $name") }
        fixtures = f.getValue("recordings").jsonArray.map {
            val o = it.jsonObject
            o to OffsetDateTime.parse(o.str("startedAt")).toInstant().toEpochMilli()
        }
        calibrations = f.getValue("calibrations").jsonArray.mapIndexed { index, it ->
            val o = it.jsonObject
            Calibration(
                "c$index", o.str("camera"), o.str("name"), OffsetDateTime.parse(o.str("createdAt")).toInstant().toEpochMilli(),
                o.num("errorPx"), values(o.obj("values")), o["ownErrorPx"]?.jsonPrimitive?.double,
            )
        }
        stills = root.getValue("stills").jsonArray.map { scenario(it.jsonObject, video = false) }
        videos = root.getValue("videos").jsonArray.map { scenario(it.jsonObject, video = true) }
    }

    fun find(name: String): Scenario? = (stills + videos).firstOrNull { it.name == name }

    /**
     * The app state a scenario starts in. [now] is the monotonic clock at that moment; the wall
     * clock is the scenarios' fixed `now`.
     */
    fun initialState(spec: StateSpec, now: Double): AppState {
        val fixture = withProfile(spec.profile)
        val given = spec.cameraSet?.let { cameraSet(it, "state") } ?: fixture.cameras
        // `frameRates` are those of the camera in use.
        val inUse = cameraInUse(spec.cameraChoice, given)
        val cameras = given.map {
            if (it.id != inUse?.id) it else it.copy(frameRates = spec.frameRates ?: it.frameRates, autoFrameRates = spec.autoFrameRates ?: it.autoFrameRates)
        }
        val used = cameraInUse(spec.cameraChoice, cameras)
        val manual = used?.capabilities?.manualExposure ?: fixture.camera.manualExposure
        val frameRates = (if (phoneExposes(spec.exposure, manual)) used?.autoFrameRates else null) ?: used?.frameRates.orEmpty()
        val mainsHz = spec.mainsHz ?: fixture.mainsHz
        // The fixture's data rate is for its own frame rate; the camera records at the rate in use.
        val held = heldExposureMs(spec.exposure, manual, gridInUse(spec.grid, mainsHz))
        val fps = rateInUse(spec.frameRate, ratesFitting(frameRates, held)) ?: fixture.camera.fps
        val m = fixture.copy(
            cameras = cameras,
            camera = fixture.camera.copy(fps = fps),
            imu = fixture.imu.copy(onCameraClock = spec.imuOnCameraClock ?: fixture.imu.onCameraClock),
            dataRate = (fixture.dataRate * fps / fixture.camera.fps).let { Math.round(it).toDouble() },
            mainsHz = mainsHz,
        )
        val recordings = if (spec.noRecordings) {
            emptyList()
        } else {
            fixtures.mapIndexed { index, (o, started) ->
                val durationS = o.num("durationS")
                val t = o.obj("thumbnail")
                Recording(
                    "f$index", started, Math.round(durationS * 1000), Math.round(durationS * m.dataRate),
                    "scene:${t.str("feed")}:${t.num("x")}:${t.num("y")}:${t.num("zoom")}",
                    spec.onLaptops.getOrNull(index).orEmpty().map(::laptopId),
                )
            }
        }
        val selected = spec.selected?.let { recordings.getOrNull(it)?.id }
        val laptops = spec.laptops.mapIndexed { i, l ->
            Laptop(laptopId(i), l.name, l.connected, l.lastSeenMinutesAgo?.let { nowMs - Math.round(it * 60_000) })
        }
        val sending = spec.sending?.let { sp ->
            recordings.getOrNull(sp.recording)?.let { Sending(it.id, laptopId(sp.laptop), sp.fraction) }
        }
        return AppState(
            permissions = Permissions(spec.camera, spec.motion, spec.location, spec.localNetwork),
            settings = Settings(
                spec.imu, spec.gps, spec.magnetometer, spec.barometer, spec.frameRate, spec.cameraChoice, spec.exposure, spec.grid, spec.losslessImages,
                spec.calibration.associate { calibrations[it].camera to calibrations[it].id },
                calibrationWithImu = spec.calibrationWithImu,
                boardSquareMm = spec.screenSquareMm ?: BOARD_SQUARE_MM,
                boardSquareFrom = if (spec.screenSquareMm != null) BoardSquareFrom.SCREEN else BoardSquareFrom.GUESS,
            ),
            measurements = m,
            recordings = recordings,
            calibrations = if (spec.noCalibrations) emptyList() else calibrations,
            calibrationCamera = if (spec.page == PageId.NEW_CALIBRATION || spec.calibrating != null) spec.calibrationCamera ?: used?.id else null,
            calibrating = spec.calibrating?.let { c ->
                val movedMs = c.movingFor?.let { it * 1000 }
                Calibrating(
                    now, withImu = movedMs != null, views = c.views, sight = c.sight, movingSince = movedMs?.let { now - it },
                    still = movedMs != null && movedMs < CALIBRATION_STILL_MS, computing = c.computing,
                )
            },
            calibrationResult = spec.result?.let(::result),
            recording = spec.recordingFor?.let {
                ActiveRecording(
                    "scenario", now - it * 1000, nowMs - Math.round(it * 1000),
                    // The free storage given in the fixtures is what's left now.
                    m.freeBytes + Math.round(it * m.dataRate),
                    cameraInUse(spec.cameraChoice, cameras)?.id,
                )
            },
            page = spec.page?.let {
                Page(
                    it, Page.Phase.OPEN, now - SETTLE,
                    selected = selected ?: when (spec.details) {
                        null -> null
                        "own" -> factoryId(spec.calibrationCamera ?: used?.id.orEmpty())
                        "result" -> RESULT
                        else -> "c${spec.details}"
                    },
                    camera = spec.calibrationCamera.takeIf { _ -> it == PageId.CALIBRATION },
                )
            },
            laptops = laptops,
            sending = sending,
        )
    }

    private fun result(r: ResultSpec): CalibrationResult {
        val values = calibrations.first().values
        val found = r.imu == "found" || r.imu == "noDistance"
        return CalibrationResult(
            r.errorPx, r.ownErrorPx,
            values.copy(imu = if (found) values.imu?.copy(distanceMeasured = r.imu == "found") else null),
            moved = r.imu != null,
            imuProblem = if (found || r.imu == null) null else named(r.imu, ImuProblem.entries),
        )
    }

    /** The laptop a "code" action shows: a paired one by name keeps its id. */
    fun codeLaptop(state: AppState, name: String): LaptopCode =
        state.laptops.firstOrNull { it.name == name }?.let { LaptopCode(it.id, it.name) } ?: LaptopCode("code-$name", name)

    /** The fixture's measurements with a profile's differences. */
    private fun withProfile(name: String?): Measurements {
        val p = profiles[name ?: return measurements] ?: error("scenarios.json: no profile $name")
        val m = measurements
        val cameras = p["cameraSet"]?.jsonPrimitive?.content?.let { cameraSet(it, "profile $name") } ?: m.cameras
        val camera = p["camera"]?.jsonObject
        return m.copy(
            // A profile's factory calibration holds for all its cameras.
            cameras = if (camera != null && "own" in camera) camera(camera, m.camera).let { c -> cameras.map { it.copy(own = c.own) } } else cameras,
            camera = camera?.let { camera(it, m.camera) } ?: m.camera,
            imu = p["imu"]?.jsonObject?.let { imu(it, m.imu) } ?: m.imu,
            gps = p["gps"]?.jsonObject?.let(::gps) ?: m.gps,
            magnetometer = stream(p, "magnetometer", m.magnetometer),
            barometer = stream(p, "barometer", m.barometer),
            freeBytes = p["freeBytes"]?.jsonPrimitive?.long ?: m.freeBytes,
            storageKept = p["storageKept"]?.jsonPrimitive?.boolean ?: m.storageKept,
        )
    }

    /** A set of `fixtures.cameraSets`, by name. */
    fun cameraSet(name: String, where: String = "cameraSet"): List<DeviceCamera> =
        cameraSets[name] ?: error("scenarios.json: $where: no camera set $name")

    private fun scenario(o: JsonObject, video: Boolean): Scenario {
        val s = o["state"]?.jsonObject ?: JsonObject(emptyMap())
        fun <E : Enum<E>> enum(key: String, values: Array<E>): E? = s[key]?.jsonPrimitive?.content?.let { named(it, values.toList()) }
        val spec = StateSpec(
            feed = s["feed"]?.jsonPrimitive?.content ?: DEFAULT_FEED,
            camera = enum("camera", CameraAccess.entries.toTypedArray()) ?: CameraAccess.GRANTED,
            motion = enum("motion", Access.entries.toTypedArray()) ?: Access.GRANTED,
            location = enum("location", LocationAccess.entries.toTypedArray()) ?: LocationAccess.GRANTED,
            imu = s["imu"]?.jsonPrimitive?.boolean ?: true,
            gps = s["gps"]?.jsonPrimitive?.boolean ?: true,
            magnetometer = s["magnetometer"]?.jsonPrimitive?.boolean ?: true,
            barometer = s["barometer"]?.jsonPrimitive?.boolean ?: true,
            losslessImages = s["losslessImages"]?.jsonPrimitive?.boolean ?: false,
            imuOnCameraClock = s["imuOnCameraClock"]?.jsonPrimitive?.boolean,
            recordingFor = s["recordingFor"]?.jsonPrimitive?.double,
            page = enum("page", PageId.entries.toTypedArray()),
            selected = s["selected"]?.jsonPrimitive?.int,
            calibration = when (val c = s["calibration"]) {
                null -> emptyList()
                is JsonArray -> c.map { it.jsonPrimitive.int }
                else -> listOf(c.jsonPrimitive.int)
            },
            noCalibrations = s["calibrations"]?.jsonPrimitive?.content == "none",
            details = s["details"]?.jsonPrimitive?.content,
            calibrationCamera = s["calibrationCamera"]?.jsonPrimitive?.content,
            calibrationWithImu = s["calibrationWithImu"]?.jsonPrimitive?.boolean ?: true,
            screenSquareMm = s["screenSquareMm"]?.jsonPrimitive?.double,
            calibrating = s["calibrating"]?.jsonObject?.let { c ->
                CalibratingSpec(
                    c.num("views").toInt(), named(c.str("sight"), BoardSight.entries),
                    c["movingFor"]?.jsonPrimitive?.double, c["computing"]?.jsonPrimitive?.boolean ?: false,
                )
            },
            result = s["result"]?.jsonObject?.let { r ->
                ResultSpec(r.num("errorPx"), r["ownErrorPx"]?.jsonPrimitive?.double, r["imu"]?.jsonPrimitive?.content)
            },
            noRecordings = s["recordings"]?.jsonPrimitive?.content == "none",
            frameRate = s["frameRate"]?.jsonPrimitive?.let {
                if (it.content == "auto") FrameRateSetting.Auto else FrameRateSetting.Manual(it.int)
            } ?: FrameRateSetting.Auto,
            exposure = s["exposure"]?.jsonPrimitive?.content?.let {
                ExposureChoice.parse(it) ?: error("scenarios.json: no exposure $it")
            } ?: ExposureChoice.DEFAULT,
            cameraSet = s["cameraSet"]?.jsonPrimitive?.content?.also { cameraSet(it, o.str("name")) },
            cameraChoice = s["cameraChoice"]?.jsonObject?.let { CameraSetting.Chosen(it.str("id"), it.str("name")) } ?: CameraSetting.Auto,
            frameRates = s["frameRates"]?.let { s.rates("frameRates") },
            autoFrameRates = s["autoFrameRates"]?.let { s.rates("autoFrameRates") },
            grid = s["grid"]?.jsonPrimitive?.let {
                if (it.content == "auto") GridSetting.Auto else GridSetting.Set(it.int)
            } ?: GridSetting.Auto,
            mainsHz = s["mainsHz"]?.jsonPrimitive?.int?.also { require(it in GRIDS) { "scenarios.json: no power grid $it" } },
            profile = s["profile"]?.jsonPrimitive?.content?.also { require(it in profiles) { "scenarios.json: no profile $it" } },
            laptops = s["laptops"]?.jsonArray.orEmpty().map { l ->
                val lo = l.jsonObject
                LaptopSpec(lo.str("name"), lo["connected"]?.jsonPrimitive?.boolean ?: false, lo.nullableNum("lastSeenMinutesAgo"))
            },
            localNetwork = enum("localNetwork", NetworkAccess.entries.toTypedArray()) ?: NetworkAccess.GRANTED,
            sending = s["sending"]?.jsonObject?.let { SendingSpec(it.num("recording").toInt(), it.num("laptop").toInt(), it.num("fraction")) },
            onLaptops = s["onLaptops"]?.jsonArray.orEmpty().map { list -> list.jsonArray.map { it.jsonPrimitive.int } },
        )
        val actions = o["actions"]?.jsonArray.orEmpty().map { a ->
            val ao = a.jsonObject
            val at = ao.num("at")
            when (val event = ao.str("event")) {
                "tap" -> Action.Tap(at, ao.str("target"))
                "back" -> Action.Back(at)
                "storageFull" -> Action.StorageFull(at)
                "calibrationFailed" -> Action.CalibrationFailed(at)
                "importFailed" -> Action.ImportFailed(at)
                "frameRates" -> Action.FrameRates(at, ao.rates("set"))
                "cameras" -> Action.Cameras(at, cameraSet(ao.str("set"), o.str("name")))
                "code" -> Action.Code(at, ao.str("laptop"))
                "connect" -> Action.Connect(at, ao.str("laptop"))
                "permissions" -> {
                    val set = ao.obj("set")
                    fun <E : Enum<E>> e(key: String, values: Array<E>): E? = set[key]?.jsonPrimitive?.content?.let { v -> values.first { it.name.equals(v, ignoreCase = true) } }
                    Action.Permissions(
                        at,
                        Event.PermissionsChanged(
                            e("camera", CameraAccess.entries.toTypedArray()),
                            e("motion", Access.entries.toTypedArray()),
                            e("location", LocationAccess.entries.toTypedArray()),
                        ),
                    )
                }
                else -> error("scenarios.json: unknown event $event")
            }
        }
        val at = if (video) o.num("duration") else o["at"]?.jsonPrimitive?.double ?: SETTLE
        return Scenario(o.str("name"), o.str("description"), spec, actions, at, video)
    }

    private fun values(o: JsonObject): CalibrationValues {
        fun numbers(of: JsonObject, key: String) = of.getValue(key).jsonArray.map { it.jsonPrimitive.double }
        val imu = (o["imu"] as? JsonObject)?.let { i ->
            ImuValues(
                i.getValue("transform").jsonArray.map { row -> row.jsonArray.map { it.jsonPrimitive.double } },
                i.num("timeOffsetMs"),
                i.bool("distanceMeasured"),
                i["squareM"]?.jsonPrimitive?.doubleOrNull,
                i["phoneDiffDeg"]?.jsonPrimitive?.doubleOrNull,
            )
        }
        return CalibrationValues(
            o.str("model"), numbers(o, "intrinsics"), numbers(o, "distortion"), o.num("views").toInt(),
            o.num("testViews").toInt(), o["fitErrorPx"]?.jsonPrimitive?.doubleOrNull, imu,
        )
    }

    companion object {
        /** The id of a scenario's laptop: its pairing code's hub id would be random. */
        fun laptopId(index: Int) = "laptop$index"

        /** How long a still waits for everything to settle by default, in ms. */
        const val SETTLE = 2000.0
        const val DEFAULT_FEED = "bright"

        /** The one of [values] with this name, in the scenarios' camelCase: "newCalibration" for NEW_CALIBRATION. */
        fun <E : Enum<E>> named(name: String, values: List<E>): E =
            values.firstOrNull { it.name.replace("_", "").equals(name, ignoreCase = true) } ?: error("scenarios.json: $name isn't one of $values")

        /** A camera from [o], with what it leaves out from [base]. */
        private fun camera(o: JsonObject, base: Measurements.Camera) = Measurements.Camera(
            height = o["height"]?.jsonPrimitive?.int ?: base.height,
            fps = o["fps"]?.jsonPrimitive?.int ?: base.fps,
            manualExposure = o["manualExposure"]?.jsonPrimitive?.boolean ?: base.manualExposure,
            focus = o.enum("focus", Measurements.Focus.entries) ?: base.focus,
            focusM = if ("focusM" in o) o.nullableNum("focusM") else base.focusM,
            stabilisation = o.enum("stabilisation", Measurements.Stabilisation.entries) ?: base.stabilisation,
            distortionCorrection = o.enum("distortionCorrection", Measurements.DistortionCorrection.entries)
                ?: base.distortionCorrection,
            edgeEnhancement = o.enum("edgeEnhancement", Measurements.EdgeEnhancement.entries) ?: base.edgeEnhancement,
            whiteBalance = o.enum("whiteBalance", Measurements.WhiteBalance.entries) ?: base.whiteBalance,
            frameTiming = o.timing("frameTiming") ?: base.frameTiming,
            readoutMs = if ("readoutMs" in o) o.nullableNum("readoutMs") else base.readoutMs,
            own = (o["own"] as? JsonObject)?.let(::own) ?: base.own,
        )

        /** What the phone itself reports about the lens; each part null if it reports none. */
        private fun own(o: JsonObject): OwnValues {
            fun numbers(key: String) = (o[key] as? JsonArray)?.map { it.jsonPrimitive.double }
            return OwnValues(numbers("intrinsics"), numbers("distortion"), (o["transform"] as? JsonArray)?.map { row -> row.jsonArray.map { it.jsonPrimitive.double } })
        }

        /** The cameras of a device, as listed in the fixtures. */
        private fun cameras(a: kotlinx.serialization.json.JsonArray) = a.map { e ->
            val o = e.jsonObject
            DeviceCamera(
                id = o.str("id"),
                facing = o.enum("facing", Facing.entries) ?: error("scenarios.json: a camera without facing"),
                fovDeg = o.nullableNum("fovDeg"),
                main = o["main"]?.jsonPrimitive?.boolean ?: false,
                frameRates = o.rates("frameRates"),
                autoFrameRates = o["autoFrameRates"]?.let { o.rates("autoFrameRates") },
                own = (o["own"] as? JsonObject)?.let(::own),
                capabilities = o["capabilities"]?.jsonObject?.let { c ->
                    CapabilityPatch(
                        manualExposure = c["manualExposure"]?.jsonPrimitive?.boolean,
                        focus = c.enum("focus", Measurements.Focus.entries),
                        focusM = if ("focusM" in c) Given(c.nullableNum("focusM")) else null,
                        stabilisation = c.enum("stabilisation", Measurements.Stabilisation.entries),
                        distortionCorrection = c.enum("distortionCorrection", Measurements.DistortionCorrection.entries),
                        edgeEnhancement = c.enum("edgeEnhancement", Measurements.EdgeEnhancement.entries),
                        whiteBalance = c.enum("whiteBalance", Measurements.WhiteBalance.entries),
                        frameTiming = c.timing("frameTiming"),
                        readoutMs = if ("readoutMs" in c) Given(c.nullableNum("readoutMs")) else null,
                    )
                },
            )
        }

        private fun imu(o: JsonObject, base: Measurements.Imu) = Measurements.Imu(
            available = o["available"]?.jsonPrimitive?.boolean ?: base.available,
            rateHz = o["rateHz"]?.jsonPrimitive?.int ?: base.rateHz,
            onCameraClock = o["onCameraClock"]?.jsonPrimitive?.boolean ?: base.onCameraClock,
            raw = o["raw"]?.jsonPrimitive?.boolean ?: base.raw,
            rounded = o["rounded"]?.jsonPrimitive?.boolean ?: base.rounded,
            sampleTiming = o.timing("sampleTiming") ?: base.sampleTiming,
        )

        /** `{ "rateHz": N }`, or null for a device without the sensor; [base] if absent. */
        private fun stream(o: JsonObject, key: String, base: Measurements.Stream?): Measurements.Stream? = when (val v = o[key]) {
            null -> base
            is JsonNull -> null
            else -> Measurements.Stream(v.jsonObject.getValue("rateHz").jsonPrimitive.int)
        }

        private fun gps(o: JsonObject) = Measurements.Gps(o.nullableNum("accuracyM"), o.num("intervalS").toInt())

        private fun <E : Enum<E>> JsonObject.enum(key: String, values: List<E>): E? =
            this[key]?.jsonPrimitive?.content?.let { v -> values.firstOrNull { it.name.equals(v, ignoreCase = true) } ?: error("scenarios.json: $key can't be $v") }

        /** "exposure" (frames) and "sample" (IMU) both mean the item's own timestamp. */
        private fun JsonObject.timing(key: String): Measurements.Timing? = when (val v = this[key]?.jsonPrimitive?.content) {
            null -> null
            "exposure", "sample" -> Measurements.Timing.SAMPLE
            "arrival" -> Measurements.Timing.ARRIVAL
            else -> error("scenarios.json: $key can't be $v")
        }

        private fun JsonObject.nullableNum(key: String): Double? =
            this[key]?.jsonPrimitive?.let { if (it is kotlinx.serialization.json.JsonNull) null else it.double }

        private fun JsonObject.obj(key: String) = getValue(key).jsonObject
        private fun JsonObject.num(key: String) = getValue(key).jsonPrimitive.double
        private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
        private fun JsonObject.bool(key: String) = getValue(key).jsonPrimitive.boolean
        private fun JsonObject.rates(key: String) = getValue(key).jsonArray.map { r ->
            r.jsonPrimitive.int.also { require(it in FRAME_RATES) { "scenarios.json: no frame rate $it" } }
        }
    }
}
