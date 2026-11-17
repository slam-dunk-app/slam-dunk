package ch.vamr.core

import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
        val imuOnCameraClock: Boolean = true,
        /** Seconds the recording has been running, or null for not recording. */
        val recordingFor: Double? = null,
        val page: PageId? = null,
        /** Index of the selected recording on the recordings page. */
        val selected: Int? = null,
        /** Index of the chosen calibration; null for the phone's own values. */
        val calibration: Int? = null,
        val noRecordings: Boolean = false,
    )

    sealed interface Action {
        val at: Double

        data class Tap(override val at: Double, val target: String) : Action

        data class Back(override val at: Double) : Action

        data class Permissions(override val at: Double, val change: Event.PermissionsChanged) : Action

        data class StorageFull(override val at: Double) : Action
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

    /** Saved calibrations of the camera. None is chosen: the phone's own values are. */
    private val calibrations: List<Calibration>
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
        val c = m.obj("camera")
        val i = m.obj("imu")
        val g = m.obj("gps")
        measurements = Measurements(
            Measurements.Camera(c.str("lens"), c.num("height").toInt(), c.num("fps").toInt(), c.bool("focusLocked"), c.bool("stabilisationOff"), own(c.obj("own"))),
            Measurements.Imu(i.bool("available"), i.num("rateHz").toInt(), i.bool("onCameraClock")),
            Measurements.Gps(g["accuracyM"]?.jsonPrimitive?.let { if (it.isString || it.content == "null") null else it.double }, g.num("intervalS").toInt()),
            m.getValue("freeBytes").jsonPrimitive.long,
            m.num("dataRate"),
        )
        fixtures = f.getValue("recordings").jsonArray.map {
            val o = it.jsonObject
            o to OffsetDateTime.parse(o.str("startedAt")).toInstant().toEpochMilli()
        }
        calibrations = f.getValue("calibrations").jsonArray.mapIndexed { index, it ->
            val o = it.jsonObject
            Calibration("c$index", o.str("name"), OffsetDateTime.parse(o.str("createdAt")).toInstant().toEpochMilli(), o.num("errorPx"), values(o.obj("values")))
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
        val m = measurements.copy(imu = measurements.imu.copy(onCameraClock = spec.imuOnCameraClock))
        val recordings = if (spec.noRecordings) {
            emptyList()
        } else {
            fixtures.mapIndexed { index, (o, started) ->
                val durationS = o.num("durationS")
                val t = o.obj("thumbnail")
                Recording(
                    "f$index", started, Math.round(durationS * 1000), Math.round(durationS * m.dataRate),
                    "scene:${t.str("feed")}:${t.num("x")}:${t.num("y")}:${t.num("zoom")}",
                )
            }
        }
        val selected = spec.selected?.let { recordings.getOrNull(it)?.id }
        return AppState(
            permissions = Permissions(spec.camera, spec.motion, spec.location),
            settings = Settings(spec.imu, spec.gps, spec.calibration?.let { calibrations.getOrNull(it)?.id }),
            measurements = m,
            recordings = recordings,
            calibrations = calibrations,
            recording = spec.recordingFor?.let {
                ActiveRecording(
                    "scenario", now - it * 1000, nowMs - Math.round(it * 1000),
                    // The free storage given in the fixtures is what's left now.
                    m.freeBytes + Math.round(it * m.dataRate),
                )
            },
            page = spec.page?.let { Page(it, Page.Phase.OPEN, now - SETTLE, selected) },
        )
    }

    private fun scenario(o: JsonObject, video: Boolean): Scenario {
        val s = o["state"]?.jsonObject ?: JsonObject(emptyMap())
        fun <E : Enum<E>> enum(key: String, values: Array<E>): E? = s[key]?.jsonPrimitive?.content?.let { v -> values.first { it.name.equals(v, ignoreCase = true) } }
        val spec = StateSpec(
            feed = s["feed"]?.jsonPrimitive?.content ?: DEFAULT_FEED,
            camera = enum("camera", CameraAccess.entries.toTypedArray()) ?: CameraAccess.GRANTED,
            motion = enum("motion", Access.entries.toTypedArray()) ?: Access.GRANTED,
            location = enum("location", LocationAccess.entries.toTypedArray()) ?: LocationAccess.GRANTED,
            imu = s["imu"]?.jsonPrimitive?.boolean ?: true,
            gps = s["gps"]?.jsonPrimitive?.boolean ?: true,
            imuOnCameraClock = s["imuOnCameraClock"]?.jsonPrimitive?.boolean ?: true,
            recordingFor = s["recordingFor"]?.jsonPrimitive?.double,
            page = enum("page", PageId.entries.toTypedArray()),
            selected = s["selected"]?.jsonPrimitive?.int,
            calibration = s["calibration"]?.jsonPrimitive?.int,
            noRecordings = s["recordings"]?.jsonPrimitive?.content == "none",
        )
        val actions = o["actions"]?.jsonArray.orEmpty().map { a ->
            val ao = a.jsonObject
            val at = ao.num("at")
            when (val event = ao.str("event")) {
                "tap" -> Action.Tap(at, ao.str("target"))
                "back" -> Action.Back(at)
                "storageFull" -> Action.StorageFull(at)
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

    private fun own(o: JsonObject): OwnValues {
        fun numbers(key: String) = (o[key] as? JsonArray)?.map { it.jsonPrimitive.double }
        return OwnValues(numbers("intrinsics"), numbers("distortion"), (o["transform"] as? JsonArray)?.map { row -> row.jsonArray.map { it.jsonPrimitive.double } })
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
        /** How long a still waits for everything to settle by default, in ms. */
        const val SETTLE = 2000.0
        const val DEFAULT_FEED = "bright"

        private fun JsonObject.obj(key: String) = getValue(key).jsonObject
        private fun JsonObject.num(key: String) = getValue(key).jsonPrimitive.double
        private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
        private fun JsonObject.bool(key: String) = getValue(key).jsonPrimitive.boolean
    }
}
