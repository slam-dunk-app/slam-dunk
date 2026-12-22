package io.github.slam_dunk_app.dataset

/**
 * The content of recording.yaml (docs/dataset-format.md, "recording.yaml"): what is fixed for the
 * whole recording. Every field is optional; unknown values are left out.
 */
data class RecordingInfo(
    val device: Device? = null,
    val camera: Camera? = null,
    /** Null if the recording has no IMU data. */
    val imu: Imu? = null,
    /** Null if the recording has no magnetometer data. */
    val magnetometer: Magnetometer? = null,
    /** Null if the recording has no barometer data. */
    val barometer: Barometer? = null,
    /** Recorder-specific details; nothing in the pipeline relies on them. */
    val extra: Map<String, Any?> = emptyMap(),
) {
    data class Device(val model: String? = null, val platform: String? = null, val recorder: String? = null)

    data class Camera(
        val id: String? = null,
        val facing: Facing? = null,
        val timestampRefersTo: TimestampRefersTo? = null,
        val rollingShutterReadoutS: Double? = null,
        /** The quality of JPEG images; null for lossless ones. */
        val jpegQuality: Int? = null,
        val device: CameraParameters? = null,
        val calibration: CameraParameters? = null,
    )

    enum class Facing(val yaml: String) { BACK("back"), FRONT("front") }

    enum class TimestampRefersTo(val yaml: String) {
        START_OF_EXPOSURE("start_of_exposure"),
        MIDDLE_OF_EXPOSURE("middle_of_exposure"),
        UNKNOWN("unknown"),
    }

    data class CameraParameters(
        /** fx, fy, cx, cy in pixels of the stored images. */
        val intrinsics: List<Double>? = null,
        val distortion: Distortion? = null,
        /** 4x4, rows: p_imu = T_imu_camera * p_camera. */
        val tImuCamera: List<List<Double>>? = null,
        val timeOffsetS: Double? = null,
    ) {
        init {
            intrinsics?.let { require(it.size == 4) { "intrinsics are [fx, fy, cx, cy]" } }
            tImuCamera?.let { require(it.size == 4 && it.all { row -> row.size == 4 }) { "T_imu_camera is 4x4" } }
        }

        val isEmpty: Boolean
            get() = intrinsics == null && distortion == null && tImuCamera == null && timeOffsetS == null
    }

    data class Distortion(val model: Model, val values: List<Double>) {
        enum class Model(val yaml: String) { RADTAN("radtan"), EQUIDISTANT("equidistant") }

        init {
            when (model) {
                Model.RADTAN -> require(values.size in 4..5) { "radtan has 4 or 5 values" }
                Model.EQUIDISTANT -> require(values.size == 4) { "equidistant has 4 values" }
            }
        }
    }

    data class Imu(val rateHz: Double? = null, val biasCorrected: Boolean? = null)

    data class Magnetometer(val rateHz: Double? = null, val biasCorrected: Boolean? = null)

    data class Barometer(val rateHz: Double? = null)

    /** The document as a YAML tree, including `format` and `format_version`. */
    fun toTree(): Map<String, Any?> = buildMap {
        put("format", FORMAT_NAME)
        put("format_version", FORMAT_VERSION)
        device?.let { d ->
            put(
                "device",
                buildMap {
                    d.model?.let { put("model", it) }
                    d.platform?.let { put("platform", it) }
                    d.recorder?.let { put("recorder", it) }
                },
            )
        }
        camera?.let { c ->
            put(
                "camera",
                buildMap {
                    c.id?.let { put("id", it) }
                    c.facing?.let { put("facing", it.yaml) }
                    c.timestampRefersTo?.let { put("timestamp_refers_to", it.yaml) }
                    c.rollingShutterReadoutS?.let { put("rolling_shutter_readout_s", it) }
                    c.jpegQuality?.let { put("jpeg_quality", it) }
                    c.device?.takeUnless { it.isEmpty }?.let { put("device", it.toTree()) }
                    c.calibration?.takeUnless { it.isEmpty }?.let { put("calibration", it.toTree()) }
                },
            )
        }
        imu?.let { i ->
            put(
                "imu",
                buildMap {
                    i.rateHz?.let { put("rate_hz", it) }
                    i.biasCorrected?.let { put("bias_corrected", it) }
                },
            )
        }
        magnetometer?.let { m ->
            put(
                "magnetometer",
                buildMap {
                    m.rateHz?.let { put("rate_hz", it) }
                    m.biasCorrected?.let { put("bias_corrected", it) }
                },
            )
        }
        barometer?.let { b -> put("barometer", buildMap { b.rateHz?.let { put("rate_hz", it) } }) }
        if (extra.isNotEmpty()) put("extra", extra)
    }

    private fun CameraParameters.toTree(): Map<String, Any?> = buildMap {
        intrinsics?.let { put("intrinsics", it) }
        distortion?.let { put("distortion", mapOf("model" to it.model.yaml, "values" to it.values)) }
        tImuCamera?.let { put("T_imu_camera", it) }
        timeOffsetS?.let { put("time_offset_s", it) }
    }

    fun toYaml(): String = Yaml.write(toTree())

    companion object {
        const val FORMAT_NAME = "slam-dunk-dataset"
        const val FORMAT_VERSION = 5
    }
}
