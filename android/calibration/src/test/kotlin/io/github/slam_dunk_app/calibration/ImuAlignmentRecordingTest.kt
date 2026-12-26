package io.github.slam_dunk_app.calibration

import io.github.slam_dunk_app.dataset.ImuSample
import java.io.File
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import kotlin.test.Test

/**
 * The alignment on runs recorded on a phone: the app's debug dump, frames.csv (the board's pose
 * in each frame) and imu.csv, in the folders that CALIBRATION_RECORDING names (separated as in a
 * path). Skipped without them.
 *
 * It prints what the whole run and each of its halves come to: the two halves should agree, to
 * about a degree and a few milliseconds. With CALIBRATION_PHONE_ROTATION, the phone's own
 * rotation (nine numbers, row by row, p_imu = R · p_camera), it also prints how far each is from
 * that.
 *
 *     CALIBRATION_RECORDING=/path/to/dump ./gradlew :calibration:testDebugUnitTest --tests '*Recording*' -i
 */
class ImuAlignmentRecordingTest {
    @Tag("on-demand")
    @Test
    fun `aligns recorded runs`() {
        val folders = System.getenv("CALIBRATION_RECORDING")?.split(File.pathSeparator)?.map(::File)?.filter { File(it, "frames.csv").exists() && File(it, "imu.csv").exists() }
        assumeTrue(!folders.isNullOrEmpty(), "no recording given")
        val phone = System.getenv("CALIBRATION_PHONE_ROTATION")?.split(Regex("[\\s,]+"))?.filter { it.isNotEmpty() }?.map { it.toDouble() }?.toDoubleArray()
        for (folder in folders!!) {
            println(folder)
            val poses = poses(File(folder, "frames.csv"))
            val samples = samples(File(folder, "imu.csv"))
            val half = poses.size / 2
            for ((name, part) in listOf("whole run" to poses, "first half" to poses.take(half), "second half" to poses.drop(half))) {
                val started = System.nanoTime()
                val outcome = ImuAlignment.align(part, samples)
                val took = "%.1f s".format((System.nanoTime() - started) / 1e9)
                val fit = outcome.fit
                if (fit == null) {
                    println("  $name (${part.size} frames, $took): ${outcome.problem}")
                    continue
                }
                val found = DoubleArray(9) { fit.tImuCamera[it / 3][it % 3] }
                val apart = phone?.let { Math.toDegrees(norm(rotationVector(multiply(transpose(it), found)))) }
                println(
                    "  $name (${part.size} frames, $took): offset ${"%.2f".format(fit.timeOffsetS * 1e3)} ms, gyro residual ${fit.gyroResidual} rad/s" +
                        (apart?.let { ", ${"%.2f".format(it)}° from the phone's rotation" } ?: "") + "\n    T_imu_camera ${fit.tImuCamera}",
                )
            }
        }
    }

    /** The poses in a frames.csv: the frame's time on the camera's clock, then the middle of its exposure where the board was seen. */
    private fun poses(file: File): List<CameraPose> {
        val lines = file.readLines().filter { it.isNotBlank() }
        val columns = lines.first().split(',').withIndex().associate { (i, name) -> name.trim() to i }
        return lines.drop(1).mapNotNull { line ->
            val values = line.split(',')
            val pose = values.getOrNull(columns.getValue("pose"))?.trim()?.split(' ')?.filter { it.isNotEmpty() }?.map { it.toDouble() }
            if (pose == null || pose.size != 12) return@mapNotNull null
            fun number(name: String) = values[columns.getValue(name)].toDouble()
            val seenNs = number("exposure_s") / 2 + number("readout_s") * number("mean_row") / number("rows")
            CameraPose(values[columns.getValue("frame_ns")].toLong() + (seenNs * 1e9).toLong(), pose.take(9).toDoubleArray(), pose.drop(9).toDoubleArray())
        }
    }

    private fun samples(file: File): List<ImuSample> = file.readLines().drop(1).filter { it.isNotBlank() }.map { line ->
        val v = line.split(',')
        ImuSample(v[0].toLong(), v[1].toDouble(), v[2].toDouble(), v[3].toDouble(), v[4].toDouble(), v[5].toDouble(), v[6].toDouble())
    }
}
