package ch.vamr.calibration

import ch.vamr.dataset.ImuSample
import ch.vamr.dataset.RecordingInfo.CameraParameters
import ch.vamr.dataset.RecordingInfo.Distortion
import java.io.File
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag

/**
 * The spline calibration against a simulated phone like the Pixel 9 Pro the app was tried on:
 * the ultra-wide camera (1024 × 768, f ≈ 357 px, 26 ms rolling-shutter readout), the A4 board
 * (5 × 7 squares of 35 mm) held at about 70 cm, 20 s of hand motion, IMU at 400 Hz with noise
 * and biases. Every corner is projected at the time its own image row was read out.
 */
class SplineCalibrationTest {
    private val intrinsics = listOf(357.0, 357.0, 512.0, 384.0)
    private val distortion = Distortion(Distortion.Model.RADTAN, listOf(-0.014, -0.004, -0.001, -0.0005))
    private val lens = Lens(intrinsics, distortion)
    private val width = 1024
    private val rows = 768
    private val readout = 0.026

    private val cameraInImu = doubleArrayOf(0.012, -0.025, -0.004)
    private val offset = 0.012
    private val gyroBias = doubleArrayOf(0.004, -0.003, 0.002)
    private val accelBias = doubleArrayOf(0.05, -0.08, 0.03)
    private val gravity = doubleArrayOf(0.1, 0.9, 0.4).let { it * (9.80665 / norm(it)) }
    private val startNs = 1_000_000_000_000L

    /** How the recording is made. */
    private class Scenario(
        val seconds: Double = 20.0,
        val brisk: Double = 1.0,
        val distance: Double = 0.7,
        val square: Double = 0.035,
        val pixelSigma: Double = 0.3,
        /** Per sample, at 400 Hz: densities 1e-4 rad/s/√Hz and 1e-3 m/s²/√Hz, about a phone's IMU's. */
        val gyroSigma: Double = 0.002,
        val accelSigma: Double = 0.02,
    )

    /** The camera in the board's frame [t] seconds in (IMU clock): rotation camera → board, position in metres. */
    private class Path(val scenario: Scenario) {
        val centre = doubleArrayOf(2.5 * scenario.square, 3.5 * scenario.square, 0.0)
        val brisk = scenario.brisk

        fun rotation(t: Double): Matrix = rotation(
            doubleArrayOf(0.35 * sin(1.7 * brisk * t), 0.3 * sin(1.3 * brisk * t + 1), 0.4 * sin(2.1 * brisk * t + 2)),
        )

        fun position(t: Double): Vector = centre + doubleArrayOf(
            0.15 * sin(1.1 * brisk * t + 0.3),
            0.12 * sin(0.9 * brisk * t + 1),
            -scenario.distance + 0.1 * sin(1.3 * brisk * t + 2),
        )
    }

    private fun imuRotation(path: Path, t: Double) = multiply(path.rotation(t), transpose(PHONE))

    private fun imuPosition(path: Path, t: Double) = path.position(t) - transform(imuRotation(path, t), cameraInImu)

    private fun samples(path: Path, scenario: Scenario, random: Random): List<ImuSample> =
        List((scenario.seconds * 400).toInt()) { i ->
            val t = i / 400.0
            val h = 1e-5
            val rate = logRotation(multiply(transpose(imuRotation(path, t - h)), imuRotation(path, t + h))) * (1 / (2 * h))
            val ha = 1e-3
            val acc = (imuPosition(path, t + ha) - imuPosition(path, t) * 2.0 + imuPosition(path, t - ha)) * (1 / (ha * ha))
            val specific = transformTransposed(imuRotation(path, t), acc - gravity) + accelBias
            val w = rate + gyroBias
            val gs = scenario.gyroSigma
            val asg = scenario.accelSigma
            ImuSample(
                startNs + (t * 1e9).toLong(),
                w[0] + random.gaussian(gs), w[1] + random.gaussian(gs), w[2] + random.gaussian(gs),
                specific[0] + random.gaussian(asg), specific[1] + random.gaussian(asg), specific[2] + random.gaussian(asg),
            )
        }

    /** The board's corners in frame [index] (30 a second), each where its row's readout time puts it, with pixel noise. */
    private fun view(path: Path, scenario: Scenario, index: Int, random: Random): Pair<Long, View>? {
        val cameraTime = 0.2 + index / 30.0
        val ids = ArrayList<Int>()
        val points = ArrayList<Float>()
        val out = DoubleArray(2)
        for (id in 0 until Board.CORNERS) {
            val board = doubleArrayOf(Board.x(id) * scenario.square, Board.y(id) * scenario.square, 0.0)
            var row = rows / 2.0
            var seen = false
            repeat(4) {
                val t = cameraTime + offset + row * readout / rows
                val p = transformTransposed(path.rotation(t), board - path.position(t))
                seen = lens.project(p[0], p[1], p[2], out)
                row = out[1]
            }
            if (!seen || out[0] !in 0.0..width - 1.0 || out[1] !in 0.0..rows - 1.0) continue
            ids += id
            points += (out[0] + random.gaussian(scenario.pixelSigma)).toFloat()
            points += (out[1] + random.gaussian(scenario.pixelSigma)).toFloat()
        }
        if (ids.size < 8) return null
        return startNs + (cameraTime * 1e9).toLong() to View(ids.toIntArray(), points.toFloatArray())
    }

    /** A recording: the frames' corners, the same frames' poses (as solvePnP would give them) and the IMU's samples. */
    private class Recording(val corners: List<SplineCalibration.Frame>, val poses: List<SplineCalibration.Frame>, val samples: List<ImuSample>)

    private fun record(scenario: Scenario, seed: Int): Recording {
        val random = Random(seed)
        val path = Path(scenario)
        val views = (0 until ((scenario.seconds - 0.5) * 30).toInt()).mapNotNull { view(path, scenario, it, random) }
        val poses = views.mapNotNull { (time, view) ->
            val pose = PlanarPose.estimate(view, time, lens) ?: return@mapNotNull null
            val meanRow = (0 until view.size).sumOf { view.points[2 * it + 1].toDouble() } / view.size
            SplineCalibration.Frame(time, pose = pose, poseRow = meanRow)
        }
        return Recording(views.map { SplineCalibration.Frame(it.first, view = it.second) }, poses, samples(path, scenario, random))
    }

    /** Where the fit starts: the phone's rotation 2° off, no time offset, no translation. */
    private val start = multiply(PHONE, rotation(doubleArrayOf(0.02, -0.025, 0.015)))

    private fun input(frames: List<SplineCalibration.Frame>, samples: List<ImuSample>, square: Double, readoutS: Double = readout) =
        SplineCalibration.Input(
            frames, samples, CameraParameters(intrinsics, distortion),
            readoutS = readoutS, rows = rows,
            imuFromCamera = start, timeOffsetS = 0.0,
            squareM = square,
        )

    private class Errors(val rotationDeg: Double, val translationM: Double, val offsetS: Double)

    private fun errors(tImuCamera: List<List<Double>>, timeOffsetS: Double): Errors {
        val r = DoubleArray(9) { tImuCamera[it / 3][it % 3] }
        val t = DoubleArray(3) { tImuCamera[it][3] }
        return Errors(
            Math.toDegrees(norm(logRotation(multiply(transpose(PHONE), r)))),
            norm(t - cameraInImu),
            abs(timeOffsetS - offset),
        )
    }

    private fun describe(name: String, result: SplineCalibration.Result): String {
        val e = errors(result.tImuCamera, result.timeOffsetS)
        return "$name: rotation off ${"%.3f".format(e.rotationDeg)}° (std ${result.rotationStdDeg.joinToString { "%.3f".format(it) }}), " +
            "translation off ${"%.1f".format(e.translationM * 1000)} mm (std ${result.translationStdM.joinToString { "%.1f".format(it * 1000) }} mm), " +
            "offset off ${"%.2f".format(e.offsetS * 1000)} ms (std ${"%.2f".format(result.timeOffsetStdS * 1000)}), " +
            "reprojection ${result.reprojectionRmsPx?.let { "%.2f".format(it) }} px, frames ${result.frames}, " +
            "iterations ${result.iterations}, ${"%.1f".format(result.seconds)} s"
    }

    /** IMU noise as the simulation makes it, so that the reported uncertainty can be checked. */
    private val trueNoise = SplineCalibration.Settings(gyroNoiseDensity = 1e-4, accelNoiseDensity = 1e-3)

    @Test
    fun `finds rotation, time offset and translation from the corners`() {
        val recording = record(Scenario(), 1)
        val result = assertNotNull(SplineCalibration.calibrate(input(recording.corners, recording.samples, 0.035), trueNoise))
        println(describe("corners, 20 s", result))
        val e = errors(result.tImuCamera, result.timeOffsetS)
        assertTrue(e.rotationDeg < 0.2, "rotation off by ${e.rotationDeg}°")
        assertTrue(e.offsetS < 0.001, "offset off by ${e.offsetS * 1000} ms")
        assertTrue(e.translationM < 0.01, "translation off by ${e.translationM * 1000} mm")
        // The uncertainty it reports must cover the error.
        val t = DoubleArray(3) { result.tImuCamera[it][3] } - cameraInImu
        for (axis in 0 until 3) assertTrue(abs(t[axis]) < 4 * result.translationStdM[axis] + 0.001, "axis $axis: ${t[axis]} against ${result.translationStdM[axis]}")
        assertTrue(result.translationObservable)
    }

    @Test
    fun `the Kalibr-faithful fit finds them too, and the line delay`() {
        val recording = record(Scenario(seconds = 10.0), 4)
        val settings = SplineCalibration.Settings.kalibr().let {
            SplineCalibration.Settings(
                faithful = true, imuDecimation = 1, huber = 0.0, gyroNoiseDensity = 1e-4, accelNoiseDensity = 1e-3,
                gyroRandomWalk = 1e-4, accelRandomWalk = 1e-3,
            )
        }
        val result = assertNotNull(SplineCalibration.calibrate(input(recording.corners, recording.samples, 0.035), settings))
        println(describe("Kalibr-faithful, 10 s", result) + ", line delay ${"%.2f".format(result.extras.getValue("line_delay_s") * 1e6)} µs")
        val e = errors(result.tImuCamera, result.timeOffsetS)
        assertTrue(e.rotationDeg < 0.2, "rotation off by ${e.rotationDeg}°")
        assertTrue(e.offsetS < 0.001, "offset off by ${e.offsetS * 1000} ms")
        assertTrue(e.translationM < 0.01, "translation off by ${e.translationM * 1000} mm")
        assertTrue(abs(result.extras.getValue("line_delay_s") - readout / rows) < 2e-6)
    }

    @Test
    fun `finds rotation and time offset from poses alone`() {
        val recording = record(Scenario(), 2)
        val result = assertNotNull(SplineCalibration.calibrate(input(recording.poses, recording.samples, 0.035)))
        println(describe("poses, 20 s", result))
        val e = errors(result.tImuCamera, result.timeOffsetS)
        assertTrue(e.rotationDeg < 0.5, "rotation off by ${e.rotationDeg}°")
        assertTrue(e.offsetS < 0.002, "offset off by ${e.offsetS * 1000} ms")
    }

    @Test
    fun `estimates the board's size from the accelerometer`() {
        val recording = record(Scenario(), 3)
        val guess = SplineCalibration.Input(
            recording.corners, recording.samples, CameraParameters(intrinsics, distortion),
            readoutS = readout, rows = rows, imuFromCamera = start, squareM = 0.03, estimateSquare = true,
        )
        val result = assertNotNull(SplineCalibration.calibrate(guess, trueNoise))
        println(describe("corners, square estimated", result) + ", square ${"%.2f".format(result.squareM * 1000)} ± ${"%.2f".format(result.squareStdM * 1000)} mm")
        assertTrue(abs(result.squareM - 0.035) < 0.001, "square ${result.squareM}")
    }

    /**
     * Compares variants over several seeds: run with VAMR_EXPERIMENTS=1. Prints mean absolute
     * errors; the numbers in the report on Kalibr come from here.
     */
    @Tag("on-demand")
    @Test
    fun experiments() {
        assumeTrue(System.getenv("VAMR_EXPERIMENTS") != null)
        val seeds = 1..5
        fun row(name: String, scenario: Scenario, run: (Recording, Scenario) -> Errors?) {
            val all = seeds.mapNotNull { run(record(scenario, it), scenario) }
            if (all.isEmpty()) {
                println("| $name | 0/${seeds.count()} | | | |")
                return
            }
            fun mean(f: (Errors) -> Double) = all.map(f).average()
            fun worst(f: (Errors) -> Double) = all.maxOf(f)
            println(
                "| $name | ${all.size}/${seeds.count()} | ${"%.2f".format(mean { it.rotationDeg })} (${"%.2f".format(worst { it.rotationDeg })}) | " +
                    "${"%.1f".format(mean { it.translationM } * 1000)} (${"%.1f".format(worst { it.translationM } * 1000)}) | " +
                    "${"%.2f".format(mean { it.offsetS } * 1000)} (${"%.2f".format(worst { it.offsetS } * 1000)}) |",
            )
        }
        val spline = { frames: (Recording) -> List<SplineCalibration.Frame>, readoutS: Double ->
            { r: Recording, s: Scenario ->
                SplineCalibration.calibrate(input(frames(r), r.samples, s.square, readoutS), trueNoise)?.let { errors(it.tImuCamera, it.timeOffsetS) }
            }
        }
        val corners = spline({ it.corners }, readout)
        val poses = spline({ it.poses }, readout)
        val globalShutter = spline({ it.corners }, 0.0)
        val alignment = { r: Recording, s: Scenario ->
            val cameraPoses = r.poses.map { f -> CameraPose(f.timeNs + (f.poseRow * readout / rows * 1e9).toLong(), f.pose!!.rotation, f.pose.position) }
            val outcome = ImuAlignment.align(cameraPoses, r.samples)
            if (outcome.fit == null) println("ImuAlignment: ${outcome.problem}")
            outcome.fit?.let { errors(it.tImuCamera, it.timeOffsetS) }
        }
        println("| variant | runs | rotation ° mean (worst) | translation mm | time offset ms |")
        println("|---|---|---|---|---|")
        row("ImuAlignment (poses), A4 70 cm 20 s", Scenario(), alignment)
        row("spline, poses, A4 70 cm 20 s", Scenario(), poses)
        row("spline, corners, global-shutter model, A4 70 cm 20 s", Scenario(), globalShutter)
        row("spline, corners, A4 70 cm 20 s", Scenario(), corners)
        row("spline, corners, A4 70 cm 60 s", Scenario(seconds = 60.0), corners)
        row("spline, corners, A4 70 cm 20 s, slow (half speed)", Scenario(brisk = 0.5), corners)
        row("spline, corners, A4 70 cm 20 s, 1 px corner noise", Scenario(pixelSigma = 1.0), corners)
        row("spline, corners, A4 40 cm 20 s", Scenario(distance = 0.4), corners)
        row("spline, corners, A2 (70 mm squares) 70 cm 20 s", Scenario(square = 0.07), corners)
        row("spline, poses, A2 (70 mm squares) 70 cm 20 s", Scenario(square = 0.07), poses)
    }

    /**
     * The real recording from the Pixel 9 Pro (frames.csv: per-frame board poses; imu.csv), if
     * VAMR_REAL_DATA names the folder holding them. Prints what the fit finds against the phone's
     * own rotation.
     */
    @Tag("on-demand")
    @Test
    fun `real recording`() {
        val folder = System.getenv("VAMR_REAL_DATA")?.let(::File)
        assumeTrue(folder != null && File(folder, "frames.csv").exists())
        val frames = File(folder, "frames.csv").readLines().drop(1).map { line ->
            val f = line.split(',')
            val timeNs = f[0].toLong()
            val exposure = f[1].toDouble()
            val pose = f[6].trim().split(' ').map { it.toDouble() }
            SplineCalibration.Frame(
                timeNs + (exposure / 2 * 1e9).toLong(),
                pose = CameraPose(timeNs, pose.subList(0, 9).toDoubleArray(), pose.subList(9, 12).toDoubleArray()),
                poseRow = f[3].toDouble(),
            )
        }
        val readoutS = File(folder, "frames.csv").readLines()[1].split(',')[2].toDouble()
        val samples = File(folder, "imu.csv").readLines().drop(1).map { line ->
            val f = line.split(',').map { it.trim() }
            ImuSample(f[0].toLong(), f[1].toDouble(), f[2].toDouble(), f[3].toDouble(), f[4].toDouble(), f[5].toDouble(), f[6].toDouble())
        }
        val axisSwap = doubleArrayOf(0.0, -1.0, 0.0, -1.0, 0.0, 0.0, 0.0, 0.0, -1.0)
        for ((name, settings, estimateTranslation) in listOf(
            Triple("rotation + offset", SplineCalibration.Settings(estimateTranslation = false), false),
            Triple("rotation + offset + translation", SplineCalibration.Settings(), true),
        )) {
            for (estimateSquare in listOf(false, true)) {
                val input = SplineCalibration.Input(
                    frames, samples, CameraParameters(listOf(357.6958, 357.3481, 508.6606, 386.4796), null),
                    readoutS = readoutS, rows = 768, imuFromCamera = axisSwap, squareM = 0.0349, estimateSquare = estimateSquare,
                )
                val result = SplineCalibration.calibrate(input, settings)
                if (result == null) {
                    println("real, $name: no result")
                    continue
                }
                val r = DoubleArray(9) { result.tImuCamera[it / 3][it % 3] }
                val fromPhone = Math.toDegrees(norm(logRotation(multiply(transpose(PHONE), r))))
                val fromSwap = Math.toDegrees(norm(logRotation(multiply(transpose(axisSwap), r))))
                println(
                    "real, $name, square ${if (estimateSquare) "estimated" else "fixed"}: rotation ${"%.2f".format(fromPhone)}° from the phone's " +
                        "(camera axes x, y, z: ${logRotation(multiply(transpose(PHONE), r)).joinToString { "%.2f".format(Math.toDegrees(it)) }}°), " +
                        "${"%.2f".format(fromSwap)}° from the axis swap (std ${result.rotationStdDeg.joinToString { "%.2f".format(it) }}), " +
                        "offset ${"%.2f".format(result.timeOffsetS * 1000)} ± ${"%.2f".format(result.timeOffsetStdS * 1000)} ms, " +
                        "translation ${(0 until 3).joinToString { "%.1f".format(result.tImuCamera[it][3] * 1000) }} mm " +
                        "± ${result.translationStdM.joinToString { "%.1f".format(it * 1000) }} (estimated: $estimateTranslation), " +
                        "square ${"%.2f".format(result.squareM * 1000)} mm, gyro rms ${"%.4f".format(result.gyroRms)}, accel rms ${"%.3f".format(result.accelRms)}, " +
                        "frames ${result.frames}, ${"%.1f".format(result.seconds)} s",
                )
            }
        }
    }

    private companion object {
        /** The Pixel 9 Pro's own T_imu_camera rotation for the ultra-wide camera (LENS_POSE_ROTATION), as a recording's camera.device reports it. */
        val PHONE: Matrix = nearestRotation(doubleArrayOf(-0.003279, -0.999946, -0.009821, -0.999992, 0.003258, 0.002135, -0.002103, 0.009828, -0.999949))!!
    }
}

private fun Random.gaussian(sigma: Double): Double {
    // Box–Muller.
    val u = nextDouble().coerceAtLeast(1e-300)
    val v = nextDouble()
    return sigma * kotlin.math.sqrt(-2 * kotlin.math.ln(u)) * kotlin.math.cos(2 * Math.PI * v)
}
