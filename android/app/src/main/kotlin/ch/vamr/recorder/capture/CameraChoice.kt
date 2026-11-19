package ch.vamr.recorder.capture

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.util.Size
import ch.vamr.core.FRAME_RATES
import ch.vamr.dataset.RecordingInfo
import kotlin.math.abs
import kotlin.math.atan

/**
 * Which camera records, at which size. The default is the widest back camera the app can use: the
 * ultra-wide where there is one (a wide view gives odometry more to track), otherwise the main
 * camera. A phone's ultra-wide is often only reachable as a "physical camera" behind the logical
 * back camera; then [physicalId] is set and the streams are requested from it explicitly.
 */
data class CameraChoice(
    val logicalId: String,
    val physicalId: String?,
    /** Characteristics of the camera that actually records (the physical one, if any). */
    val characteristics: CameraCharacteristics,
    val size: Size,
    val horizontalFovDeg: Double,
    val lens: Lens,
    /** The rates of [FRAME_RATES] this camera can record at [size] (behaviour.md, "Frame rate"). */
    val frameRates: List<Int> = emptyList(),
    /** True if the frame duration is ours to set (manual sensor control, our auto-exposure). */
    val manualFrameDuration: Boolean = false,
    /** The fixed rates the camera's own auto-exposure offers, for cameras without manual control. */
    val aeRates: List<Int> = emptyList(),
) {
    enum class Lens(val label: String) { ULTRA_WIDE("Ultra-wide"), MAIN("Main") }

    /**
     * How the camera runs to deliver [fps]: at that rate, or, without manual control, at a rate its
     * auto-exposure offers that [fps] divides, keeping every n-th frame.
     */
    fun capture(fps: Int): Capture {
        if (manualFrameDuration || fps in aeRates) return Capture(fps, 1)
        val source = aeRates.filter { it % fps == 0 }.minOrNull() ?: return Capture(fps, 1)
        return Capture(source, source / fps)
    }

    /** The camera runs at [sourceFps]; every [keepEvery]-th frame is kept. */
    data class Capture(val sourceFps: Int, val keepEvery: Int)

    /** As recording.yaml's camera.id, e.g. "back ultra-wide (3)". */
    val datasetId: String
        get() = "back ${lens.label.lowercase()} (${physicalId ?: logicalId})"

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
            if (lens == Lens.ULTRA_WIDE) return 0f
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
     * T_imu_camera from the lens pose. Android gives the rotation from the phone's sensor axes to
     * the camera's axes (x along the image rows, y down, z along the optical axis), and the camera's
     * position, relative to the gyroscope or to the main camera. The translation is used only if
     * it's relative to the gyroscope; otherwise it's left at zero (a few cm off, which calibration
     * corrects).
     */
    private fun imuCameraTransform(): List<List<Double>>? {
        val q = characteristics.get(CameraCharacteristics.LENS_POSE_ROTATION) ?: return null
        if (q.size != 4 || q.all { it == 0f }) return null
        val (x, y, z, w) = q.map { it.toDouble() }
        val n = kotlin.math.sqrt(x * x + y * y + z * z + w * w)
        val (qx, qy, qz, qw) = listOf(x / n, y / n, z / n, w / n)
        // R_camera_sensor from the quaternion; T_imu_camera holds its transpose.
        val r = arrayOf(
            doubleArrayOf(1 - 2 * (qy * qy + qz * qz), 2 * (qx * qy - qz * qw), 2 * (qx * qz + qy * qw)),
            doubleArrayOf(2 * (qx * qy + qz * qw), 1 - 2 * (qx * qx + qz * qz), 2 * (qy * qz - qx * qw)),
            doubleArrayOf(2 * (qx * qz - qy * qw), 2 * (qy * qz + qx * qw), 1 - 2 * (qx * qx + qy * qy)),
        )
        val reference = characteristics.get(CameraCharacteristics.LENS_POSE_REFERENCE)
        val t = characteristics.get(CameraCharacteristics.LENS_POSE_TRANSLATION)
            ?.takeIf { reference == CameraMetadata.LENS_POSE_REFERENCE_GYROSCOPE && it.size == 3 }
            ?.map { it.toDouble() } ?: listOf(0.0, 0.0, 0.0)
        return listOf(
            listOf(r[0][0], r[1][0], r[2][0], t[0]),
            listOf(r[0][1], r[1][1], r[2][1], t[1]),
            listOf(r[0][2], r[1][2], r[2][2], t[2]),
            listOf(0.0, 0.0, 0.0, 1.0),
        ).map { row -> row.map(::round6) }
    }

    companion object {
        /** Rows of the recorded images: the "720p" of the design, at the sensor's aspect ratio. */
        const val TARGET_HEIGHT = 720
        /** The size must allow this rate, as the default always did; faster rates may not fit. */
        private const val SIZE_FPS = 30

        /** Slack on frame durations: cameras report 33 333 334 ns for 30 fps, and the like. */
        private const val SLACK_NS = 1_000_000L

        /** The widest usable back camera, or null if the phone has no back camera. */
        fun choose(manager: CameraManager): List<CameraChoice> {
            val candidates = ArrayList<CameraChoice>()
            for (id in manager.cameraIdList) {
                val logical = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
                if (logical.get(CameraCharacteristics.LENS_FACING) != CameraMetadata.LENS_FACING_BACK) continue
                if (!logical.isBackwardCompatible()) continue
                candidate(id, null, logical)?.let(candidates::add)
                val physical = if (logical.isLogicalMultiCamera()) logical.physicalCameraIds else emptySet()
                for (pid in physical) {
                    val chars = runCatching { manager.getCameraCharacteristics(pid) }.getOrNull() ?: continue
                    candidate(id, pid, chars, streamsFrom = chars)?.let(candidates::add)
                }
            }
            if (candidates.isEmpty()) return emptyList()
            // Widest first; label lenses by field of view relative to the logical (main) camera.
            val main = candidates.filter { it.physicalId == null }.minByOrNull { it.logicalId.toIntOrNull() ?: Int.MAX_VALUE }
            val mainFov = main?.horizontalFovDeg ?: candidates.minOf { it.horizontalFovDeg }
            return candidates
                .map { it.copy(lens = if (it.horizontalFovDeg > mainFov * 1.2) Lens.ULTRA_WIDE else Lens.MAIN) }
                .sortedWith(compareByDescending<CameraChoice> { it.horizontalFovDeg }.thenBy { it.physicalId != null })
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
                .sortedWith(compareBy<Size> { abs(it.width.toDouble() / it.height - aspect) > 0.02 }.thenBy { it.width * it.height })
                .firstOrNull() ?: return null
            val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull() ?: return null
            val physical = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
            val pixels = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            // Width of the active array in mm, for the field of view.
            val widthMm = physical.width * (pixels?.let { array.width().toDouble() / it.width } ?: 1.0)
            val fov = Math.toDegrees(2 * atan(widthMm / (2 * focal)))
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
            return CameraChoice(logicalId, physicalId, chars, size, fov, Lens.MAIN, rates, manual, aeRates)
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

        private fun round4(v: Double) = Math.round(v * 1e4) / 1e4
        /** Rounded, and without negative zero. */
        private fun round6(v: Double) = Math.round(v * 1e6) / 1e6 + 0.0
    }
}
