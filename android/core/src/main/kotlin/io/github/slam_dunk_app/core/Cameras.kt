package io.github.slam_dunk_app.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.tan

/**
 * Which camera records (behaviour.md, "Camera"): the port of design/src/core/cameras.ts. Pure.
 *
 * The phone reports its cameras; the setting is what the user asked for: automatic, or one camera.
 * It never changes on its own. What is used follows from it and from the cameras: the chosen one
 * where it can record, else the automatic one. Names are made here from what the platforms report,
 * so all of them name a camera the same way.
 */
enum class Facing { BACK, FRONT }

/** A value that is given, even if it is null; for [CapabilityPatch]. */
data class Given<T>(val value: T)

/**
 * Where a camera's capabilities differ from what the device's cameras can do in general
 * ([Measurements.Camera]); null fields don't differ.
 */
data class CapabilityPatch(
    val manualExposure: Boolean? = null,
    val focus: Measurements.Focus? = null,
    val focusM: Given<Double?>? = null,
    val stabilisation: Measurements.Stabilisation? = null,
    val distortionCorrection: Measurements.DistortionCorrection? = null,
    val edgeEnhancement: Measurements.EdgeEnhancement? = null,
    val whiteBalance: Measurements.WhiteBalance? = null,
    val frameTiming: Measurements.Timing? = null,
    val readoutMs: Given<Double?>? = null,
) {
    fun applyTo(c: Measurements.Camera) = c.copy(
        manualExposure = manualExposure ?: c.manualExposure,
        focus = focus ?: c.focus,
        focusM = focusM?.let { it.value } ?: c.focusM,
        stabilisation = stabilisation ?: c.stabilisation,
        distortionCorrection = distortionCorrection ?: c.distortionCorrection,
        edgeEnhancement = edgeEnhancement ?: c.edgeEnhancement,
        whiteBalance = whiteBalance ?: c.whiteBalance,
        frameTiming = frameTiming ?: c.frameTiming,
        readoutMs = readoutMs?.let { it.value } ?: c.readoutMs,
    )
}

/** A camera of the device, as reported and checked. */
data class DeviceCamera(
    /** The platform's id for it, stable on one phone (Android: "0", or "0/3" for a physical lens). */
    val id: String,
    val facing: Facing,
    /**
     * Horizontal field of view of the recorded image, in degrees. Null where the platform doesn't
     * say (browsers): then the camera is named by its facing alone.
     */
    val fovDeg: Double?,
    /** The camera its facing's 1× is: the one the system camera app opens with. */
    val main: Boolean,
    /** The rates of [FRAME_RATES] it can do (behaviour.md, "Frame rate"). */
    val frameRates: List<Int>,
    /** Where it differs from what the device's cameras can do in general. */
    val capabilities: CapabilityPatch? = null,
    /**
     * The rates it can do while the phone's own auto-exposure runs it (behaviour.md, "Exposure");
     * null for [frameRates].
     */
    val autoFrameRates: List<Int>? = null,
    /** Its factory calibration, where it differs from the one in [Measurements.Camera.own]. */
    val own: OwnValues? = null,
)

/** What the user asked for: [Auto], or one camera. */
sealed interface CameraSetting {
    data object Auto : CameraSetting

    /**
     * A manual choice keeps the name the camera had when it was chosen, to name it when it's gone
     * (a backup restored on another phone).
     */
    data class Chosen(val id: String, val name: String) : CameraSetting
}

enum class Kind(val label: String) { ULTRA_WIDE("Ultra-wide"), MAIN("Main"), TELEPHOTO("Telephoto") }

/** Wider than this times the main camera's view is an ultra-wide. */
private const val ULTRA_WIDE = 1.2

/** From this zoom on, a camera is a telephoto. */
private const val TELEPHOTO = 1.5

/** A normal view, for a camera that doesn't say: the 1× of most phones. */
private const val NORMAL_FOV = 70.0

private fun tanHalf(deg: Double) = tan(deg * PI / 360)

/** The field of view, where known; unknown counts as normal (no zoom). */
private fun fov(c: DeviceCamera) = c.fovDeg ?: NORMAL_FOV

/** The main camera of a facing: the one marked as such, else the one closest to a normal view. */
private fun mainOf(facing: Facing, all: List<DeviceCamera>): DeviceCamera? {
    val same = all.filter { it.facing == facing }
    return same.firstOrNull { it.main } ?: same.sortedBy { abs(fov(it) - NORMAL_FOV) }.firstOrNull()
}

/** How much the camera magnifies, relative to the main camera of its facing (0.5×, 1×, 3×). */
fun zoom(c: DeviceCamera, all: List<DeviceCamera>): Double {
    val main = mainOf(c.facing, all) ?: c
    return tanHalf(fov(main)) / tanHalf(fov(c))
}

fun kind(c: DeviceCamera, all: List<DeviceCamera>): Kind {
    if (c.fovDeg == null) return Kind.MAIN
    val main = mainOf(c.facing, all) ?: c
    if (fov(c) > fov(main) * ULTRA_WIDE) return Kind.ULTRA_WIDE
    return if (zoom(c, all) >= TELEPHOTO) Kind.TELEPHOTO else Kind.MAIN
}

/** "0.5×", "1×", "2.5×", "5×". */
fun formatZoom(z: Double): String =
    "%.1f".format(java.util.Locale.ROOT, z).removeSuffix(".0") + "×"

/**
 * Every camera's name, by id: "Ultra-wide", "Main", "Telephoto" for the back cameras; "Front"
 * for a phone's only front camera, else "Front ultra-wide", "Front main". Two of a kind get their
 * zoom: "Telephoto 3×", "Telephoto 5×". A camera without a field of view is named by its facing:
 * "Back camera", "Front camera". Where even that leaves two alike, they're numbered.
 */
fun cameraNames(all: List<DeviceCamera>): Map<String, String> {
    val fronts = all.count { it.facing == Facing.FRONT }
    fun base(c: DeviceCamera): String {
        if (c.fovDeg == null) return if (c.facing == Facing.BACK) "Back camera" else "Front camera"
        val k = kind(c, all).label
        if (c.facing == Facing.BACK) return k
        return if (fronts == 1) "Front" else "Front ${k.lowercase()}"
    }
    val bases = all.map(::base)
    val withZoom = all.mapIndexed { i, c ->
        if (c.fovDeg != null && bases.count { it == bases[i] } > 1) "${bases[i]} ${formatZoom(zoom(c, all))}" else bases[i]
    }
    // Still alike (the same zoom, or no field of view): number them, in the settings' order.
    val ordered = orderCameras(all)
    return all.mapIndexed { i, c ->
        val name = withZoom[i]
        val same = ordered.filter { withZoom[all.indexOf(it)] == name }
        c.id to if (same.size > 1) "$name ${same.indexOf(c) + 1}" else name
    }.toMap()
}

fun cameraName(c: DeviceCamera, all: List<DeviceCamera>): String = cameraNames(all)[c.id] ?: c.id

/**
 * The order the settings list them in: back before front, each from wide to narrow. Cameras
 * without a field of view keep the platform's order.
 */
fun orderCameras(all: List<DeviceCamera>): List<DeviceCamera> = all.sortedWith { a, b ->
    when {
        a.facing == b.facing -> (b.fovDeg ?: 0.0).compareTo(a.fovDeg ?: 0.0)
        a.facing == Facing.BACK -> -1
        else -> 1
    }
}

/** It can record at one of the frame rates at least. */
fun usable(c: DeviceCamera): Boolean = c.frameRates.isNotEmpty()

/**
 * The camera Automatic picks: the widest back camera that can record (a wide view gives odometry
 * the most to track), else the widest front one (a laptop has only that). With none that can
 * record, the widest at all, which then says it can't. Null on a device without a camera.
 */
fun autoCamera(all: List<DeviceCamera>): DeviceCamera? {
    val ordered = orderCameras(all)
    return ordered.firstOrNull(::usable) ?: ordered.firstOrNull()
}

/**
 * The camera a choice means: the one with its id and its name. Ids repeat across phones ("0" is
 * a camera on every Android phone), so a choice restored on another phone only counts where the
 * camera there is of the same kind.
 */
fun chosenCamera(choice: CameraSetting.Chosen, all: List<DeviceCamera>): DeviceCamera? {
    val names = cameraNames(all)
    return all.firstOrNull { it.id == choice.id && names[it.id] == choice.name }
}

/** The camera that records: the chosen one if it's there and can record, else the automatic one. */
fun cameraInUse(setting: CameraSetting, all: List<DeviceCamera>): DeviceCamera? {
    if (setting is CameraSetting.Chosen) {
        val chosen = chosenCamera(setting, all)
        if (chosen != null && usable(chosen)) return chosen
    }
    return autoCamera(all)
}

/** A manual choice that can't record (gone, or none of the rates): the choice, else null. */
fun unavailableCamera(setting: CameraSetting, all: List<DeviceCamera>): CameraSetting.Chosen? {
    if (setting !is CameraSetting.Chosen) return null
    val chosen = chosenCamera(setting, all)
    return if (chosen != null && usable(chosen)) null else setting
}

/** A camera's name inside a sentence: "the ultra-wide", "the main camera", "the front camera". */
fun phrase(name: String): String {
    val lower = name.replaceFirstChar { if (it.isUpperCase()) it.lowercaseChar() else it }
    if (lower == "front") return "the front camera"
    return "the ${lower.replace(Regex("\\bmain\\b"), "main camera")}"
}
