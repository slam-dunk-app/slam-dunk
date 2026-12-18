package ch.vamr.slamdunk.calibration

import ch.vamr.calibration.Board
import ch.vamr.calibration.SplineCalibration
import ch.vamr.core.BoardSight
import ch.vamr.core.CALIBRATION_MIN_VIEWS
import ch.vamr.core.CALIBRATION_MOTION_MS
import ch.vamr.core.CALIBRATION_VIEWS
import ch.vamr.dataset.ImuInterpolator
import ch.vamr.dataset.ImuSample
import ch.vamr.dataset.RecordingInfo
import ch.vamr.slamdunk.capture.CapturedFrame
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.objdetect.CharucoBoard
import org.opencv.objdetect.Objdetect

/**
 * The calibration benchmark's phone side (see calibration_sim/README.md): runs the app's own
 * [CalibrationSession] on what a simulated phone recorded, as [ch.vamr.slamdunk.Controller] runs
 * it on a real one. The session gets the frames' pixels with their metadata, the IMU's samples,
 * the image size, which way round the camera sits and the board's square size; nothing else. What
 * it works out is written to a file, which the benchmark compares with what was simulated.
 *
 * Runs only when VAMR_SIM names a simulated recording's folder, with OpenCV's native library
 * built for this computer in VAMR_OPENCV_NATIVE (calibration_sim/build_opencv.sh).
 */
class SimulatedPhoneTest {
    /** The board as the app draws it, for the simulation to print: VAMR_SIM_BOARD is the file to write. */
    @Tag("on-demand")
    @Test
    fun `draws the board`() {
        val file = System.getenv("VAMR_SIM_BOARD")?.let(::File)
        assumeTrue(file != null)
        check(org.opencv.android.OpenCVLoader.initLocal()) { "OpenCV's native library didn't load: is VAMR_OPENCV_NATIVE set?" }
        // As ch.vamr.calibration.boardBitmap draws it: half a square of white around the squares.
        val square = 420
        val margin = square / 2
        val board = CharucoBoard(Size(Board.SQUARES_X.toDouble(), Board.SQUARES_Y.toDouble()), 1f, Board.MARKER_RATIO, Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50))
        val image = Mat()
        board.generateImage(Size((Board.SQUARES_X * square + 2 * margin).toDouble(), (Board.SQUARES_Y * square + 2 * margin).toDouble()), image, margin)
        val gray = BufferedImage(image.cols(), image.rows(), BufferedImage.TYPE_BYTE_GRAY)
        image.get(0, 0, (gray.raster.dataBuffer as DataBufferByte).data)
        file!!.parentFile?.mkdirs()
        ImageIO.write(gray, "png", file)
    }

    @Tag("on-demand")
    @Test
    fun `calibrates a simulated phone`() {
        val dir = System.getenv("VAMR_SIM")?.let(::File)
        assumeTrue(dir != null && File(dir, "phone.txt").exists())
        dir!!
        val out = File(System.getenv("VAMR_SIM_OUT") ?: File(dir.parentFile, "result").path).apply { mkdirs() }
        val phone = File(dir, "phone.txt").readLines().associate { it.substringBefore(' ') to it.substringAfter(' ') }
        val width = phone.getValue("width").toInt()
        val height = phone.getValue("height").toInt()
        val squareM = phone.getValue("square_mm").toDouble() / 1000
        // What a phone reports where it reports nothing of its lens: which way round the camera sits, no more.
        val nominal = phone.getValue("imu_from_camera_nominal").split(' ').map { it.toDouble() }
        val own = RecordingInfo.CameraParameters(
            tImuCamera = (0 until 3).map { r -> nominal.subList(3 * r, 3 * r + 3) + 0.0 } + listOf(listOf(0.0, 0.0, 0.0, 1.0)),
        )

        class Frame(val clip: String, val file: String, val timeNs: Long, val exposureS: Double, val readoutS: Double)
        val frames = File(dir, "frames.csv").readLines().drop(1).map { it.split(',') }.map { Frame(it[0], it[1], it[2].toLong(), it[3].toDouble(), it[4].toDouble()) }
        val samples = if (File(dir, "gyro.csv").exists()) {
            // Gyroscope and accelerometer as Android delivers them, each at its own times: paired by the app's own code.
            class Reading(val gyro: Boolean, val timeNs: Long, val x: Double, val y: Double, val z: Double)
            fun readings(file: String, gyro: Boolean) = File(dir, file).readLines().drop(1).map { it.split(',') }
                .map { Reading(gyro, it[0].toLong(), it[1].toDouble(), it[2].toDouble(), it[3].toDouble()) }
            val paired = ArrayList<ImuSample>()
            val interpolator = ImuInterpolator { paired += it }
            for (r in (readings("gyro.csv", true) + readings("accel.csv", false)).sortedBy { it.timeNs }) {
                if (r.gyro) interpolator.gyro(r.timeNs, r.x, r.y, r.z) else interpolator.accel(r.timeNs, r.x, r.y, r.z)
            }
            paired
        } else {
            File(dir, "imu.csv").readLines().drop(1).map { it.split(',') }.map { f ->
                ImuSample(f[0].toLong(), f[1].toDouble(), f[2].toDouble(), f[3].toDouble(), f[4].toDouble(), f[5].toDouble(), f[6].toDouble())
            }
        }

        // What the app shows while calibrating, frame by frame: for the benchmark's videos.
        val progress = File(out, "progress.csv").bufferedWriter()
        progress.write("clip,file,views,sight,seen\n")
        var views = 0
        var sight = BoardSight.NONE
        var seen = FloatArray(0)
        val session = CalibrationSession(width, height, File(out, "runs")) { v, s, coverage ->
            views = v
            sight = s
            seen = coverage.seen
        }

        /** Hands the session a frame and waits until it has looked at it, as a phone that keeps up with its camera does. */
        fun show(frame: Frame) {
            val image = ImageIO.read(File(dir, frame.file))
            check(image.width == width && image.height == height && image.type == BufferedImage.TYPE_BYTE_GRAY) { "${frame.file} isn't a $width x $height gray image" }
            val looked = CountDownLatch(1)
            val pixels = (image.raster.dataBuffer as DataBufferByte).data
            session.frame(CapturedFrame(frame.timeNs, pixels, width, height, frame.exposureS, frame.readoutS, 100f, 0f, 1f, true) { looked.countDown() })
            check(looked.await(5, TimeUnit.MINUTES)) { "the session didn't look at ${frame.file}" }
            progress.write("${frame.clip},${frame.file},$views,$sight,${seen.joinToString(" ")}\n")
        }

        // Still views, until the app has enough.
        val still = frames.filter { it.clip == "still" }
        var stillShown = 0
        for (frame in still) {
            show(frame)
            stillShown++
            if (views >= CALIBRATION_VIEWS) break
        }
        println("SIM views: $views from $stillShown of ${still.size} still frames")
        assertTrue(views >= CALIBRATION_MIN_VIEWS, "the app took $views views, too few to calibrate")

        // Then moving about: frames and IMU samples in the order a phone delivers them (a frame arrives a while after it was taken).
        session.startMoving()
        Thread.sleep(300)
        val moving = frames.filter { it.clip == "move" }
        var next = 0
        for (frame in moving) {
            val arrives = frame.timeNs + FRAME_DELAY_NS
            while (next < samples.size && samples[next].timeNs <= arrives) session.imu(samples[next++])
            show(frame)
        }
        // The IMU goes on to the end of the minute, also where the last frames were dropped.
        val end = moving.first().timeNs + (CALIBRATION_MOTION_MS * 1e6).toLong() + FRAME_DELAY_NS
        while (next < samples.size && samples[next].timeNs <= end) session.imu(samples[next++])
        progress.close()

        val computed = CountDownLatch(1)
        var result: CalibrationSession.Computed? = null
        val started = System.nanoTime()
        session.compute(own, squareM) {
            result = it
            computed.countDown()
        }
        check(computed.await(60, TimeUnit.MINUTES)) { "the calibration didn't finish" }
        val seconds = (System.nanoTime() - started) / 1e9
        session.close()
        val r = result
        File(out, "result.json").writeText(json(r, stillShown, moving.size, seconds))
        println("SIM result: ${File(out, "result.json")}")
        assertTrue(r != null, "the views allowed no calibration")
    }

    private fun json(r: CalibrationSession.Computed?, stillFrames: Int, movingFrames: Int, seconds: Double): String {
        if (r == null) return "{\"calibrated\": false}\n"
        fun matrix(m: List<List<Double>>?) = m?.joinToString(", ", "[", "]") { row -> row.joinToString(", ", "[", "]") } ?: "null"
        fun numbers(v: DoubleArray?) = v?.joinToString(", ", "[", "]") ?: "null"
        fun number(v: Double?) = v?.takeIf { it.isFinite() }?.toString() ?: "null"
        fun fit(s: SplineCalibration.Result?) = if (s == null) "null" else """{
    "T_imu_camera": ${matrix(s.tImuCamera)},
    "time_offset_s": ${number(s.timeOffsetS)}, "time_offset_std_s": ${number(s.timeOffsetStdS)},
    "rotation_std_deg": ${numbers(s.rotationStdDeg)}, "translation_std_m": ${numbers(s.translationStdM)},
    "translation_observable": ${s.translationObservable},
    "gyro_bias": ${numbers(s.gyroBias)}, "accel_bias": ${numbers(s.accelBias)}, "gravity": ${numbers(s.gravity)},
    "reprojection_rms_px": ${number(s.reprojectionRmsPx)}, "gyro_rms": ${number(s.gyroRms)}, "accel_rms": ${number(s.accelRms)},
    "frames": ${s.frames}, "corners": ${s.corners}, "iterations": ${s.iterations}, "seconds": ${number(s.seconds)},
    "extras": {${s.extras.entries.joinToString(", ") { "\"${it.key}\": ${number(it.value)}" }}}
  }"""
        return """{
  "calibrated": true,
  "intrinsics": ${r.parameters.intrinsics},
  "distortion_model": "${r.parameters.distortion?.model?.name?.lowercase()}",
  "distortion": ${r.parameters.distortion?.values},
  "error_px": ${number(r.errorPx)}, "test_error_px": ${number(r.testErrorPx)}, "test_views": ${r.testViews}, "views": ${r.views},
  "T_imu_camera": ${matrix(r.parameters.tImuCamera)},
  "time_offset_s": ${number(r.parameters.timeOffsetS)},
  "distance_measured": ${r.distanceMeasured},
  "moved": ${r.moved},
  "imu_problem": ${r.imuProblem?.let { "\"$it\"" }},
  "still_frames": $stillFrames, "moving_frames": $movingFrames, "seconds": ${number(seconds)},
  "kalibr": ${fit(r.kalibr)},
  "spline": ${fit(r.spline)},
  "pose_fit": ${r.imu?.let { "{\"T_imu_camera\": ${matrix(it.tImuCamera)}, \"time_offset_s\": ${number(it.timeOffsetS)}, \"gyro_residual\": ${number(it.gyroResidual)}, \"distance_measured\": ${it.distanceMeasured}}" }}
}
"""
    }

    private companion object {
        /** From a frame's exposure to its arrival in the app, about what a phone takes. */
        const val FRAME_DELAY_NS = 80_000_000L
    }
}
