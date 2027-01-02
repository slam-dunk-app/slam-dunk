package io.github.slam_dunk_app.calibration

import io.github.slam_dunk_app.dataset.RecordingInfo.CameraParameters
import io.github.slam_dunk_app.dataset.RecordingInfo.Distortion
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * A calibration as it is kept and passed on: one JSON file (docs/calibration.md, "The file").
 * It names the camera it was made with, because the values hold for that camera at that image
 * size only. A factory calibration passed on is one too: what its phone reports, measured on no
 * views, so without errors, [views] and a time offset.
 */
data class SavedCalibration(
    val name: String,
    /** When it was made, ms since the epoch. */
    val createdAt: Long,
    /** The phone, as recording.yaml's device.model. */
    val device: String,
    /** The camera, as recording.yaml's camera.id. */
    val camera: String,
    val width: Int,
    val height: Int,
    /**
     * What goes into recording.yaml's camera.calibration: intrinsics and distortion and, if the
     * calibration found them, how the camera sits to the IMU and the offset between their clocks.
     */
    val parameters: CameraParameters,
    /** Its reprojection error on the views it was fitted to; null for a factory calibration. */
    val errorPx: Double? = null,
    /** The number of views taken for it: those it was fitted to and those it was tested on; 0 for a factory calibration. */
    val views: Int = 0,
    /** Its reprojection error on the [testViews] views kept out of the fit; null if none were. */
    val testErrorPx: Double? = null,
    val testViews: Int = 0,
    /** The error of the factory calibration on the same views, if the phone reports one. */
    val deviceErrorPx: Double? = null,
    /** With the IMU: whether the distance between it and the camera was measured (if not, it is zero). */
    val imuDistanceMeasured: Boolean? = null,
    /** With the IMU: how far the gyroscope's rates stayed from the fitted motion's, in rad/s RMS. */
    val gyroResidual: Double? = null,
    /** With the IMU: the size of the board's squares as measured on the print, in metres. */
    val boardSquareM: Double? = null,
) {
    /** Whether the values hold for this camera of this phone model at this image size. */
    fun fits(device: String, camera: String, width: Int, height: Int): Boolean =
        this.device == device && this.camera == camera && this.width == width && this.height == height

    /**
     * Whether [other] is the same calibration, passed on and back. A factory calibration is the
     * same whenever it was passed on.
     */
    fun sameAs(other: SavedCalibration): Boolean =
        this == if (views == 0) other.copy(createdAt = createdAt) else other

    fun toJson(): String = FORMAT.encodeToString(
        JsonElement.serializer(),
        buildJsonObject {
            put("format", FORMAT_NAME)
            put("format_version", FORMAT_VERSION)
            put("name", name)
            put("created", Instant.ofEpochMilli(createdAt).toString())
            put("device", device)
            put("camera", camera)
            putJsonArray("image_size") {
                add(width)
                add(height)
            }
            putJsonArray("intrinsics") { parameters.intrinsics!!.forEach { add(it) } }
            putJsonObject("distortion") {
                put("model", parameters.distortion!!.model.yaml)
                putJsonArray("values") { parameters.distortion!!.values.forEach { add(it) } }
            }
            errorPx?.let { put("error_px", it) }
            if (views > 0) put("views", views)
            testErrorPx?.let {
                put("test_error_px", it)
                put("test_views", testViews)
            }
            deviceErrorPx?.let { put("device_error_px", it) }
            parameters.tImuCamera?.let { rows -> putJsonArray("T_imu_camera") { rows.forEach { row -> addJsonArray { row.forEach { add(it) } } } } }
            parameters.timeOffsetS?.let { put("time_offset_s", it) }
            imuDistanceMeasured?.let { put("imu_distance_measured", it) }
            gyroResidual?.let { put("gyro_residual", it) }
            boardSquareM?.let { put("board_square_m", it) }
        },
    )

    companion object {
        const val FORMAT_NAME = "vamr-calibration"
        const val FORMAT_VERSION = 1
        private val FORMAT = Json { prettyPrint = true }

        /** Reads a calibration file; null if [text] isn't one. */
        fun parse(text: String): SavedCalibration? = runCatching {
            val o = Json.parseToJsonElement(text).jsonObject
            require(o.text("format") == FORMAT_NAME && o.getValue("format_version").jsonPrimitive.int == FORMAT_VERSION)
            val size = o.getValue("image_size").jsonArray.map { it.jsonPrimitive.int }
            val distortion = o.getValue("distortion").jsonObject
            val model = Distortion.Model.entries.first { it.yaml == distortion.text("model") }
            SavedCalibration(
                name = o.text("name"),
                createdAt = Instant.parse(o.text("created")).toEpochMilli(),
                device = o.text("device"),
                camera = o.text("camera"),
                width = size[0],
                height = size[1],
                parameters = CameraParameters(
                    o.numbers("intrinsics"),
                    Distortion(model, distortion.numbers("values")),
                    o["T_imu_camera"]?.jsonArray?.map { row -> row.jsonArray.map { it.jsonPrimitive.double } },
                    o["time_offset_s"]?.jsonPrimitive?.double,
                ),
                errorPx = o["error_px"]?.jsonPrimitive?.double,
                views = o["views"]?.jsonPrimitive?.int ?: 0,
                testErrorPx = o["test_error_px"]?.jsonPrimitive?.double,
                testViews = o["test_views"]?.jsonPrimitive?.int ?: 0,
                deviceErrorPx = o["device_error_px"]?.jsonPrimitive?.double,
                imuDistanceMeasured = o["imu_distance_measured"]?.jsonPrimitive?.boolean,
                gyroResidual = o["gyro_residual"]?.jsonPrimitive?.double,
                boardSquareM = o["board_square_m"]?.jsonPrimitive?.double,
            )
        }.getOrNull()

        private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.also { require(it.isString) }.content

        private fun JsonObject.numbers(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.double }
    }
}
