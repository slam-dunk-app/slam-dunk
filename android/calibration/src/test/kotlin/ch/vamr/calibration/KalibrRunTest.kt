package ch.vamr.calibration

import ch.vamr.dataset.ImuSample
import ch.vamr.dataset.RecordingInfo.CameraParameters
import ch.vamr.dataset.RecordingInfo.Distortion
import java.io.File
import kotlin.test.Test
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag

/**
 * The fast and the Kalibr-faithful fits, and variants of the faithful one, on a calibration run
 * the app saved (its folder in VAMR_RUN: frames.csv with corners, imu.csv, result.txt). Prints
 * one line per variant; asserts nothing.
 */
class KalibrRunTest {
    @Tag("on-demand")
    @Test
    fun `fits on a saved run`() {
        val dir = System.getenv("VAMR_RUN")?.let(::File)
        assumeTrue(dir != null && File(dir, "frames.csv").exists())
        val frames = File(dir, "frames.csv").readLines().drop(1).map { line ->
            val f = line.split(',')
            val exposure = f[1].toDouble()
            val ids = f[7].trim().split(' ').map { it.toInt() }.toIntArray()
            val points = f[8].trim().split(' ').map { it.toFloat() }.toFloatArray()
            val pose = f.getOrNull(9)?.trim()?.takeIf { it.isNotEmpty() }?.split(' ')?.map { it.toDouble() }
            SplineCalibration.Frame(
                f[0].toLong() + (exposure / 2 * 1e9).toLong(),
                View(ids, points),
                pose?.let { CameraPose(f[5].toLong(), it.subList(0, 9).toDoubleArray(), it.subList(9, 12).toDoubleArray()) },
                f[4].toDouble(),
            )
        }
        val first = File(dir, "frames.csv").readLines()[1].split(',')
        val readout = first[2].toDouble()
        val rows = first[3].toInt()
        val samples = File(dir, "imu.csv").readLines().drop(1).map { line ->
            val f = line.split(',').map { it.trim() }
            ImuSample(f[0].toLong(), f[1].toDouble(), f[2].toDouble(), f[3].toDouble(), f[4].toDouble(), f[5].toDouble(), f[6].toDouble())
        }
        val result = File(dir, "result.txt").readLines()
        fun numbers(key: String) = result.first { it.startsWith("$key ") }.substringAfter(' ').substringAfter('[').substringBeforeLast(']')
            .replace("[", "").replace("]", "").replace("values=", "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { it.toDouble() }
        val camera = CameraParameters(numbers("intrinsics"), Distortion(Distortion.Model.RADTAN, numbers("distortion")))
        val phone = numbers("phone_T_imu_camera").let { m -> DoubleArray(9) { m[4 * (it / 3) + it % 3] } }
        val swap = doubleArrayOf(0.0, -1.0, 0.0, -1.0, 0.0, 0.0, 0.0, 0.0, -1.0)
        val t0 = frames.first().timeNs - 200_000_000
        val t1 = frames.last().timeNs + 200_000_000
        val imu = samples.filter { it.timeNs in t0..t1 }
        val input = SplineCalibration.Input(frames, imu, camera, readoutS = readout, rows = rows, imuFromCamera = swap, timeOffsetS = 0.0014, squareM = 0.035)
        val only = System.getenv("VAMR_ONLY")
        fun run(name: String, settings: SplineCalibration.Settings) {
            if (only != null && only.split('|').none { name.contains(it) }) return
            val r = SplineCalibration.calibrate(input, settings)
            if (r == null) {
                println("RUN $name: no result")
                return
            }
            val rot = DoubleArray(9) { r.tImuCamera[it / 3][it % 3] }
            println(
                "RUN $name: t = ${(0 until 3).joinToString { "%.2f".format(r.tImuCamera[it][3] * 100) }} cm " +
                    "± ${r.translationStdM.joinToString { "%.2f".format(it * 100) }}, offset ${"%.2f".format(r.timeOffsetS * 1000)} ms, " +
                    "rotation ${"%.2f".format(Math.toDegrees(norm(logRotation(multiply(transpose(phone), rot)))))}° from the phone's, " +
                    "reproj ${"%.3f".format(r.reprojectionRmsPx)} px, gyro rms ${"%.4f".format(r.gyroRms)}, accel rms ${"%.3f".format(r.accelRms)}, " +
                    "corners ${r.corners}, iterations ${r.iterations}, ${"%.1f".format(r.seconds)} s" +
                    r.extras.entries.joinToString("") { ", ${it.key} ${"%.6g".format(it.value)}" },
            )
        }
        val kalibr = SplineCalibration.Settings.kalibr()
        run("fast", SplineCalibration.Settings())
        run("faithful", kalibr)
        run("faithful, line delay fixed", SplineCalibration.Settings(faithful = true, imuDecimation = 1, huber = 0.0, estimateLineDelay = false))
        run("faithful + accel scale", SplineCalibration.Settings(faithful = true, imuDecimation = 1, huber = 0.0, estimateAccelScale = true))
        run("faithful + intrinsics", SplineCalibration.Settings(faithful = true, imuDecimation = 1, huber = 0.0, estimateIntrinsics = true))
        run("faithful + accel delay", SplineCalibration.Settings(faithful = true, imuDecimation = 1, huber = 0.0, estimateAccelDelay = true))
        run("faithful + distortion", SplineCalibration.Settings(faithful = true, imuDecimation = 1, huber = 0.0, estimateDistortion = true))
        run("faithful + board bow", SplineCalibration.Settings(faithful = true, imuDecimation = 1, huber = 0.0, estimateBoardBow = true))
        run("faithful + intrinsics + distortion", SplineCalibration.Settings(faithful = true, imuDecimation = 1, huber = 0.0, estimateIntrinsics = true, estimateDistortion = true))
        run(
            "faithful + intrinsics + distortion + bow",
            SplineCalibration.Settings(faithful = true, imuDecimation = 1, huber = 0.0, estimateIntrinsics = true, estimateDistortion = true, estimateBoardBow = true),
        )
        run(
            "faithful + all of these",
            SplineCalibration.Settings(
                faithful = true, imuDecimation = 1, huber = 0.0, estimateAccelScale = true, estimateIntrinsics = true,
                estimateDistortion = true, estimateBoardBow = true, estimateAccelDelay = true,
            ),
        )
    }
}
