package io.github.slam_dunk_app.slamdunk.capture

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.util.Size
import io.github.slam_dunk_app.core.DeviceCamera
import io.github.slam_dunk_app.core.FRAME_RATES
import io.github.slam_dunk_app.core.Facing
import io.github.slam_dunk_app.core.Kind
import io.github.slam_dunk_app.core.kind
import io.github.slam_dunk_app.dataset.RecordingInfo
import kotlin.math.abs
import kotlin.math.atan

/**
 * A camera the app can record with, at the size it records at (behaviour.md, "Camera"). Which one
 * records is the state's to say (io.github.slam_dunk_app.core.camera); [choose] lists them all. A phone's
 * ultra-wide is often only reachable as a "physical camera" behind the logical back camera; then
 * [physicalId] is set and the streams are requested from it explicitly.
 */
data class CameraChoice(
    val logicalId: String,
    val physicalId: String?,
    val facing: Facing,
    /** Characteristics of the camera that actually records (the physical one, if any). */
    val characteristics: CameraCharacteristics,
    val size: Size,
    val horizontalFovDeg: Double,
    /** Its facing's 1×: the first logical camera of that facing, which camera apps open with. */
    val main: Boolean = false,
    /** Ultra-wide, main or telephoto, among the cameras of its facing. */
    val kind: Kind = Kind.MAIN,
    /** The rates of [FRAME_RATES] this camera can record at [size] (behaviour.md, "Frame rate"). */
    val frameRates: List<Int> = emptyList(),
    /** True if exposure and frame duration can be ours to set (manual sensor control). */
    val manualFrameDuration: Boolean = false,
    /** The fixed rates the camera's own auto-exposure offers. */
    val aeRates: List<Int> = emptyList(),
) {
    /**
     * The rates of [FRAME_RATES] while the camera's own auto-exposure runs it: listed, or made from
     * a listed rate by keeping every n-th frame. Without manual control, [frameRates].
     */
    val autoRates: List<Int>
        get() = FRAME_RATES.filter { fps -> aeRates.any { it % fps == 0 } }

    /** The design's id for it: "0", or "0/3" for a physical camera behind logical camera 0. */
    val id: String
        get() = physicalId?.let { "$logicalId/$it" } ?: logicalId

    /** Its auto-exposure can be locked (At start, behaviour.md "Exposure"). */
    val aeLockAvailable: Boolean
        get() = characteristics.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true

    /** Its white balance can be locked (when recording starts, behaviour.md "Capabilities"). */
    val awbLockAvailable: Boolean
        get() = characteristics.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true

    /** The exposure can be fixed: by the app, or by locking its auto-exposure where that runs. */
    fun canFix(phoneExposes: Boolean) = manualFrameDuration && !phoneExposes || aeLockAvailable

    /** As the state knows it, with the rates it can do now (and with its own auto-exposure). */
    fun device(frameRates: List<Int>, autoFrameRates: List<Int>? = null) =
        DeviceCamera(id, facing, horizontalFovDeg, main, frameRates, autoFrameRates = autoFrameRates)

    /**
     * How the camera runs to deliver [fps]: at that rate, or, while its own auto-exposure runs it
     * ([phoneExposes], or no manual control), at a rate that auto-exposure offers that [fps]
     * divides, keeping every n-th frame.
     */
    fun capture(fps: Int, phoneExposes: Boolean): Capture {
        if ((manualFrameDuration && !phoneExposes) || fps in aeRates) return Capture(fps, 1)
        val source = aeRates.filter { it % fps == 0 }.minOrNull() ?: return Capture(fps, 1)
        return Capture(source, source / fps)
    }

    /** The camera runs at [sourceFps]; every [keepEvery]-th frame is kept. */
    data class Capture(val sourceFps: Int, val keepEvery: Int)

    /** As recording.yaml's camera.id, e.g. "back ultra-wide (3)", "front main (1)". */
    val datasetId: String
        get() = "${facing.name.lowercase()} ${kind.label.lowercase()} (${physicalId ?: logicalId})"

    val timestampOnBootClock: Boolean
        get() = characteristics.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME

    val hasManualSensor: Boolean
        get() = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true

    /** Fixed focus: the lens can't move (most ultra-wides). */
    val fixedFocus: Boolean
        get() = (characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) == 0f

    /**
     * Where to fix the focus, in diopters: infinity (0) for the ultra-wide, where everything is
     * sharp anyway; for a main camera the hyperfocal distance where the phone reports a calibrated
     * one, so that things from a metre or two on stay sharp indoors.
     */
    val focusDiopters: Float
        get() {
            if (kind == Kind.ULTRA_WIDE) return 0f
            val calibrated = characteristics.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION) !=
                CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED
            val hyperfocal = characteristics.get(CameraCharacteristics.LENS_INFO_HYPERFOCAL_DISTANCE) ?: 0f
            return if (calibrated && hyperfocal > 0f) hyperfocal else 0f
        }

    val canDisableOis: Boolean
        get() = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.let { modes -> modes.isEmpty() || modes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF) } ?: true

    /** Focus can be set by hand: autofocus can be turned off. */
    val manualFocus: Boolean
        get() = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.contains(CameraMetadata.CONTROL_AF_MODE_OFF) == true

    /**
     * The distortion correction modes the camera that records lists; empty where it lists none
     * (it has no control, but may still correct inside).
     */
    private val distortionCorrectionModes: IntArray
        get() = characteristics.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES) ?: IntArray(0)

    /** Distortion correction can be controlled at all: the camera lists its modes. */
    val controlsDistortionCorrection: Boolean
        get() = distortionCorrectionModes.isNotEmpty()

    /** Distortion correction can be turned off: the camera lists that mode. */
    val canDisableDistortionCorrection: Boolean
        get() = distortionCorrectionModes.contains(CameraMetadata.DISTORTION_CORRECTION_MODE_OFF)

    /**
     * The edge enhancement (sharpening) modes the camera that records lists; empty where it lists
     * none (it has no control, but may still sharpen).
     */
    private val edgeModes: IntArray
        get() = characteristics.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)

    /** Edge enhancement can be controlled at all: the camera lists its modes. */
    val controlsEdgeEnhancement: Boolean
        get() = edgeModes.isNotEmpty()

    /** Edge enhancement can be turned off: the camera lists that mode. */
    val canDisableEdgeEnhancement: Boolean
        get() = edgeModes.contains(CameraMetadata.EDGE_MODE_OFF)

    /** True if the lens has optical stabilisation at all. */
    val hasOis: Boolean
        get() = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true

    /**
     * Camera parameters the phone reports, converted to the stored images (recording.yaml's
     * camera.device). Null fields where the phone doesn't say.
     */
    fun deviceParameters(): RecordingInfo.CameraParameters {
        val c = characteristics
        // Intrinsics are given in the pre-correction active array; the output is a centred crop
        // of it with the output's aspect ratio, scaled to the output size. Android puts the
        // origin at the top-left corner of the array; OpenCV at the centre of the first pixel.
        val array = c.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
            ?: c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val intrinsics = c.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
            ?.takeIf { array != null && it.size >= 4 && it[0] > 0f && it[1] > 0f }
            ?.let { k ->
                val crop = centredCrop(array!!, size)
                val s = size.width.toDouble() / crop.width()
                listOf(
                    k[0] * s,
                    k[1] * s,
                    (k[2] - crop.left) * s - 0.5,
                    (k[3] - crop.top) * s - 0.5,
                ).map(::round4)
            }
        val distortion = c.get(CameraCharacteristics.LENS_DISTORTION)
            ?.takeIf { it.size == 5 && it.any { v -> v != 0f } }
            ?.let { d ->
                // Android orders them [k1, k2, k3, p1, p2]; the format wants OpenCV's order.
                RecordingInfo.Distortion(
                    RecordingInfo.Distortion.Model.RADTAN,
                    listOf(d[0], d[1], d[3], d[4], d[2]).map { round6(it.toDouble()) },
                )
            }
        return RecordingInfo.CameraParameters(intrinsics, distortion, imuCameraTransform())
    }

    /**
     * The factory calibration: [deviceParameters] without what the app fills in. That is the
     * rotation to the IMU of a camera that doesn't report a plausible one.
     */
    fun factoryParameters(): RecordingInfo.CameraParameters =
        deviceParameters().let { if (plausibleRotation() == null) it.copy(tImuCamera = null) else it }

    /**
     * Rough intrinsics for a camera that reports none of its own (`LENS_INTRINSIC_CALIBRATION` is
     * missing on many phones, the Galaxy S20 among them): a pinhole with the lens's focal length
     * over the part of the sensor the stored images show, and the optical centre in the middle of
     * the image. No more than a start for a backend, and no calibration. Null if the phone doesn't
     * say enough for that either.
     */
    fun estimatedIntrinsics(): List<Double>? {
        val c = characteristics
        val focalMm = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull()?.takeIf { it > 0f } ?: return null
        val sensor = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.takeIf { it.width > 0f && it.height > 0f } ?: return null
        val pixels = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.takeIf { it.width > 0 && it.height > 0 }
        val array = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            ?: c.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
        // The physical size is that of the whole pixel array; the images show a centred crop of the active array.
        val shown = if (array != null && pixels != null) centredCrop(array, size).width().toDouble() / pixels.width else 1.0
        return pinhole(focalMm.toDouble(), sensor.width * shown, size.width, size.height)
    }

    /**
     * T_imu_camera from the lens pose. Android gives the rotation from the phone's sensor axes to
     * the camera's axes (x along the image rows, y down, z along the optical axis), and the camera's
     * position, relative to the gyroscope or to the main camera. The translation is used only if
     * it's relative to the gyroscope; otherwise it's left at zero (a few cm off, which calibration
     * corrects).
     *
     * Some cameras report no rotation, or one that contradicts their facing and sensor orientation
     * (the Pixel 9a's front camera reports none at all: the identity). Then the rotation follows
     * from the facing and the sensor orientation alone, which is right to within the lens's
     * mounting, a degree or so.
     */
    private fun imuCameraTransform(): List<List<Double>> {
        val reported = plausibleRotation()
        val r = reported ?: nominalRotation()
        val reference = characteristics.get(CameraCharacteristics.LENS_POSE_REFERENCE)
        val t = characteristics.get(CameraCharacteristics.LENS_POSE_TRANSLATION)
            ?.takeIf { reported != null && reference == CameraMetadata.LENS_POSE_REFERENCE_GYROSCOPE && it.size == 3 }
            ?.map { it.toDouble() } ?: listOf(0.0, 0.0, 0.0)
        return listOf(
            listOf(r[0][0], r[1][0], r[2][0], t[0]),
            listOf(r[0][1], r[1][1], r[2][1], t[1]),
            listOf(r[0][2], r[1][2], r[2][2], t[2]),
            listOf(0.0, 0.0, 0.0, 1.0),
        ).map { row -> row.map(::round6) }
    }

    /** The [reportedRotation], if it doesn't contradict the camera's facing and sensor orientation. */
    private fun plausibleRotation(): Array<DoubleArray>? =
        reportedRotation()?.takeIf { angleDeg(it, nominalRotation()) <= POSE_AGREEMENT_DEG }

    /** R_camera_sensor from the lens pose's quaternion; null if there is none. */
    private fun reportedRotation(): Array<DoubleArray>? {
        val q = characteristics.get(CameraCharacteristics.LENS_POSE_ROTATION) ?: return null
        if (q.size != 4 || q.all { it == 0f }) return null
        val (x, y, z, w) = q.map { it.toDouble() }
        val n = kotlin.math.sqrt(x * x + y * y + z * z + w * w)
        val (qx, qy, qz, qw) = listOf(x / n, y / n, z / n, w / n)
        return arrayOf(
            doubleArrayOf(1 - 2 * (qy * qy + qz * qz), 2 * (qx * qy - qz * qw), 2 * (qx * qz + qy * qw)),
            doubleArrayOf(2 * (qx * qy + qz * qw), 1 - 2 * (qx * qx + qz * qz), 2 * (qy * qz - qx * qw)),
            doubleArrayOf(2 * (qx * qz - qy * qw), 2 * (qy * qz + qx * qw), 1 - 2 * (qx * qx + qy * qy)),
        )
    }

    /**
     * R_camera_sensor as the facing and the sensor orientation give it. Shown upright (the image
     * turned clockwise by the orientation), a back camera's image has x along the phone's x and y
     * along its −y, looking along −z; a front camera's, unmirrored, has x along −x and y along −y,
     * looking along +z. Rows: the camera's axes in the phone's sensor axes.
     */
    private fun nominalRotation(): Array<DoubleArray> {
        val orientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val (rx, ry, rz) = if (facing == Facing.BACK) {
            Triple(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, -1.0, 0.0), doubleArrayOf(0.0, 0.0, -1.0))
        } else {
            Triple(doubleArrayOf(-1.0, 0.0, 0.0), doubleArrayOf(0.0, -1.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0))
        }
        // The sensor's own x and y are the upright ones turned back by the orientation.
        val a = Math.toRadians(orientation.toDouble())
        val c = kotlin.math.round(kotlin.math.cos(a))
        val s = kotlin.math.round(kotlin.math.sin(a))
        val x = DoubleArray(3) { c * rx[it] + s * ry[it] }
        val y = DoubleArray(3) { -s * rx[it] + c * ry[it] }
        return arrayOf(x, y, rz)
    }

    /** The angle between two rotations, in degrees. */
    private fun angleDeg(a: Array<DoubleArray>, b: Array<DoubleArray>): Double {
        val trace = (0..2).sumOf { i -> (0..2).sumOf { j -> a[i][j] * b[i][j] } }
        return Math.toDegrees(kotlin.math.acos(((trace - 1) / 2).coerceIn(-1.0, 1.0)))
    }

    companion object {
        /** Rows of the recorded images: the "720p" of the design, at the sensor's aspect ratio. */
        const val TARGET_HEIGHT = 720
        /** The size must allow this rate, as the default always did; faster rates may not fit. */
        private const val SIZE_FPS = 30

        /** How far a size's aspect ratio may be from the sensor's and still count as the same. */
        private const val ASPECT_SLACK = 0.05

        /** A reported lens pose this close to the nominal one is taken; beyond, it's a placeholder. */
        private const val POSE_AGREEMENT_DEG = 30.0

        /** Slack on frame durations: cameras report 33 333 334 ns for 30 fps, and the like. */
        private const val SLACK_NS = 1_000_000L

        /**
         * Every camera the app can record with, back and front, in the platform's order: each
         * logical camera that is one lens, and the lenses behind a logical multi-camera (where
         * phones hide their ultra-wide and telephoto). A logical multi-camera itself is never
         * offered: it switches between its lenses on its own, which would change the calibration
         * in the middle of a recording (behaviour.md, "Camera"). A lens that also has an id of its
         * own is listed once, by that id. External cameras aren't offered.
         *
         * The 1× of a side is its first logical camera; behind a multi-camera, the lens whose view
         * is closest to the multi-camera's own.
         */
        fun choose(manager: CameraManager): List<CameraChoice> {
            val ids = manager.cameraIdList.toList()
            val candidates = ArrayList<CameraChoice>()
            /** Per side, its first logical camera: its view, and the ids its lenses are offered by. */
            val firsts = HashMap<Facing, Pair<Double?, Set<String>>>()
            /** Multi-cameras, by the ids their lenses are offered by: kept back until all are known. */
            val multis = ArrayList<Triple<CameraChoice?, Set<String>, Double?>>()
            for (id in ids) {
                val logical = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
                val facing = when (logical.get(CameraCharacteristics.LENS_FACING)) {
                    CameraMetadata.LENS_FACING_BACK -> Facing.BACK
                    CameraMetadata.LENS_FACING_FRONT -> Facing.FRONT
                    else -> continue
                }
                if (!logical.isBackwardCompatible()) continue
                if (!logical.isLogicalMultiCamera()) {
                    candidate(id, null, facing, logical)?.let(candidates::add)
                    firsts.putIfAbsent(facing, fieldOfView(logical) to setOf(id))
                    continue
                }
                val members = logical.physicalCameraIds
                // A lens with an id of its own is listed by that id, where the loop gets to it.
                val hidden = members - ids.toSet()
                val lenses = hidden.mapNotNull { pid ->
                    val chars = runCatching { manager.getCameraCharacteristics(pid) }.getOrNull() ?: return@mapNotNull null
                    candidate(id, pid, facing, chars, streamsFrom = chars)
                }
                candidates += lenses
                val offeredBy = (members.filter { it in ids } + hidden.map { "$id/$it" }).toSet()
                firsts.putIfAbsent(facing, fieldOfView(logical) to offeredBy)
                multis += Triple(candidate(id, null, facing, logical), offeredBy, fieldOfView(logical))
            }
            // Only where none of its lenses can be used, by any id, is a multi-camera itself
            // offered, rather than no camera at all.
            for ((own, offeredBy, fov) in multis) {
                if (own == null || candidates.any { it.id in offeredBy }) continue
                candidates += own
                if (firsts[own.facing]?.second == offeredBy) firsts[own.facing] = fov to setOf(own.id)
            }
            // The 1× of a side: its first logical camera, or the lens behind it closest to its view.
            val mains = firsts.mapValues { (_, first) ->
                val (fov, offeredBy) = first
                candidates.filter { it.id in offeredBy }.minByOrNull { abs(it.horizontalFovDeg - (fov ?: it.horizontalFovDeg)) }?.id
            }
            val marked = candidates.map { it.copy(main = mains[it.facing] == it.id) }
            val devices = marked.map { it.device(it.frameRates) }
            return marked.mapIndexed { i, c -> c.copy(kind = kind(devices[i], devices)) }
        }

        /** The horizontal field of view of the active array, in degrees; null if unknown. */
        private fun fieldOfView(chars: CameraCharacteristics): Double? {
            val array = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
            val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull() ?: return null
            val physical = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
            val pixels = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            // Width of the active array in mm.
            val widthMm = physical.width * (pixels?.let { array.width().toDouble() / it.width } ?: 1.0)
            return Math.toDegrees(2 * atan(widthMm / (2 * focal)))
        }

        private fun CameraCharacteristics.isBackwardCompatible() =
            get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE) == true

        private fun CameraCharacteristics.isLogicalMultiCamera() =
            get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true

        private fun candidate(
            logicalId: String,
            physicalId: String?,
            facing: Facing,
            chars: CameraCharacteristics,
            streamsFrom: CameraCharacteristics = chars,
        ): CameraChoice? {
            val map = streamsFrom.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
            val array = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
            val aspect = array.width().toDouble() / array.height()
            val yuv = map.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
            val preview = map.getOutputSizes(SurfaceTexture::class.java)?.toSet().orEmpty()
            val frameNs = 1_000_000_000L / SIZE_FPS + SLACK_NS
            val size = yuv
                .filter { it in preview && it.height >= TARGET_HEIGHT && map.getOutputMinFrameDuration(ImageFormat.YUV_420_888, it) <= frameNs }
                // The sensor's aspect ratio, or close to it (a 4208×3072 sensor offers 4:3), at
                // the smallest such size; a full-resolution stream would need hundreds of MB.
                .sortedWith(compareBy<Size> { abs(it.width.toDouble() / it.height - aspect) > ASPECT_SLACK }.thenBy { it.width * it.height })
                .firstOrNull() ?: return null
            val fov = fieldOfView(chars) ?: return null
            // Both streams of a session (recording and preview) at this size: the slower one sets
            // the shortest frame the camera can deliver.
            val minNs = maxOf(
                map.getOutputMinFrameDuration(ImageFormat.YUV_420_888, size),
                map.getOutputMinFrameDuration(SurfaceTexture::class.java, size),
            )
            val maxNs = chars.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION) ?: Long.MAX_VALUE
            val manual = Overrides.manualExposure &&
                chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true &&
                chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) != null &&
                chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) != null
            fun fits(fps: Int) = 1_000_000_000L / fps + SLACK_NS >= minNs
            val aeRates = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
                .filter { it.lower == it.upper && fits(it.upper) }
                .map { it.upper }
                .distinct()
                .sorted()
            val rates = FRAME_RATES.filter { fps ->
                if (manual) {
                    fits(fps) && 1_000_000_000L / fps <= maxNs
                } else {
                    // Listed, or made from a listed rate by keeping every n-th frame.
                    aeRates.any { it % fps == 0 }
                }
            }
            return CameraChoice(logicalId, physicalId, facing, chars, size, fov, frameRates = rates, manualFrameDuration = manual, aeRates = aeRates)
        }

        /** The centred region of [array] with [size]'s aspect ratio. */
        fun centredCrop(array: Rect, size: Size): Rect {
            val target = size.width.toDouble() / size.height
            val current = array.width().toDouble() / array.height()
            return if (current > target) {
                val w = (array.height() * target).toInt()
                val left = array.left + (array.width() - w) / 2
                Rect(left, array.top, left + w, array.bottom)
            } else {
                val h = (array.width() / target).toInt()
                val top = array.top + (array.height() - h) / 2
                Rect(array.left, top, array.right, top + h)
            }
        }

        /**
         * fx, fy, cx, cy of a pinhole whose lens of [focalMm] throws an image [widthMm] of sensor
         * wide onto [width] × [height] square pixels, centred. Null if the sizes aren't sizes.
         */
        fun pinhole(focalMm: Double, widthMm: Double, width: Int, height: Int): List<Double>? {
            if (focalMm <= 0 || widthMm <= 0 || width <= 0 || height <= 0) return null
            val focalPx = width * focalMm / widthMm
            return listOf(focalPx, focalPx, (width - 1) / 2.0, (height - 1) / 2.0).map(::round4)
        }

        private fun round4(v: Double) = Math.round(v * 1e4) / 1e4
        /** Rounded, and without negative zero. */
        private fun round6(v: Double) = Math.round(v * 1e6) / 1e6 + 0.0
    }
}
