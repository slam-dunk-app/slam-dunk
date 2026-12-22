package io.github.slam_dunk_app.dataset

import kotlin.math.PI
import kotlin.math.sin

/**
 * A synthetic recording: IMU at 400 Hz, images at 30 Hz (with padded rows, like camera buffers),
 * GPS once a second, magnetometer at 50 Hz (with bias), barometer at 25 Hz. Samples arrive the
 * way they do on a phone: each source in order, but the sources interleaved with delays.
 */
class Synthetic(
    val startNs: Long = 5_000_000_000L,
    val durationS: Double = 3.0,
    val width: Int = 64,
    val height: Int = 48,
    val rowStride: Int = 80,
    val withImu: Boolean = true,
    val withGps: Boolean = true,
    val withMagBaro: Boolean = true,
    val gpsLatencyNs: Long = 200_000_000L,
) {
    val imu: List<ImuSample> = if (!withImu) emptyList() else (0 until (durationS * 400).toInt() + 40).map { i ->
        val t = startNs - 50_000_000L + i * 2_500_000L
        val s = sin(2 * PI * i / 400.0)
        ImuSample(t, 0.1 * s, -0.05 * s, 0.02, 0.3 * s, 0.1, 9.81)
    }

    val frames: List<FrameSample> = (0 until (durationS * 30).toInt()).map { i -> frame(i) }

    fun frame(i: Int): FrameSample {
        val t = startNs + 10_000_000L + i * 33_333_333L
        val data = ByteArray(rowStride * height)
        for (y in 0 until height) for (x in 0 until width) data[y * rowStride + x] = pixel(i, x, y).toByte()
        // Padding the writer must skip.
        for (y in 0 until height) for (x in width until rowStride) data[y * rowStride + x] = 0x7f
        return FrameSample(t, data, 0, rowStride, width, height, 0.008, 0.012, 100f, 0f, 1.25f)
    }

    fun pixel(i: Int, x: Int, y: Int) = (x + 2 * y + i) and 0xff

    fun pixelSum(i: Int): Long {
        var sum = 0L
        for (y in 0 until height) for (x in 0 until width) sum += pixel(i, x, y)
        return sum
    }

    val gps: List<GpsSample> = if (!withGps) emptyList() else (0 until durationS.toInt()).map { i ->
        GpsSample(startNs + i * 1_000_000_000L, 47.3769 + i * 1e-5, 8.5417, 408.0, 0, 1, doubleArrayOf(4.0, 0.0, 0.0, 0.0, 4.0, 0.0, 0.0, 0.0, 16.0), 2)
    }

    val mag: List<MagSample> = if (!withMagBaro) emptyList() else (0 until (durationS * 50).toInt()).map { i ->
        MagSample(startNs + i * 20_000_000L, 20e-6 + 1e-7 * sin(i / 10.0), 0.0, -43e-6, doubleArrayOf(5e-6, -3e-6, 1e-6))
    }

    val pressure: List<PressureSample> = if (!withMagBaro) emptyList() else (0 until (durationS * 25).toInt()).map { i ->
        PressureSample(startNs + i * 40_000_000L, 96_500.0 + i * 0.1)
    }

    /** In arrival order: IMU about 5 ms late, images 40 ms, GPS [gpsLatencyNs], others 20 ms. */
    fun arrivals(): List<Sample> {
        fun arrival(s: Sample) = s.timeNs + when (s) {
            is ImuSample -> 5_000_000L
            is FrameSample -> 40_000_000L
            is GpsSample -> gpsLatencyNs
            is MagSample, is PressureSample -> 20_000_000L
        }
        return (imu + frames + gps + mag + pressure).sortedBy(::arrival)
    }

    val info = RecordingInfo(
        device = RecordingInfo.Device("Synthetic", "jvm", "slam-dunk test"),
        camera = RecordingInfo.Camera(
            id = "back ultra-wide (3)",
            facing = RecordingInfo.Facing.BACK,
            timestampRefersTo = RecordingInfo.TimestampRefersTo.START_OF_EXPOSURE,
            rollingShutterReadoutS = 0.012,
            device = RecordingInfo.CameraParameters(
                intrinsics = listOf(50.1, 50.2, 31.5, 23.5),
                distortion = RecordingInfo.Distortion(RecordingInfo.Distortion.Model.RADTAN, listOf(0.0137, -0.0239, 0.00003, 0.00067, 0.0107)),
                tImuCamera = listOf(
                    listOf(0.0, -1.0, 0.0, 0.01),
                    listOf(-1.0, 0.0, 0.0, 0.002),
                    listOf(0.0, 0.0, -1.0, 0.0),
                    listOf(0.0, 0.0, 0.0, 1.0),
                ),
            ),
        ),
        imu = if (withImu) RecordingInfo.Imu(400.0, false) else null,
        magnetometer = if (withMagBaro) RecordingInfo.Magnetometer(50.0, false) else null,
        barometer = if (withMagBaro) RecordingInfo.Barometer(25.0) else null,
        extra = mapOf("app" to mapOf("frames_dropped" to 0, "note" to "synthetic: test"), "flag" to true),
    )
}
