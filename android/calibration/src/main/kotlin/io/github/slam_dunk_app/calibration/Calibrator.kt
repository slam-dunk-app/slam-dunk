package io.github.slam_dunk_app.calibration

import io.github.slam_dunk_app.dataset.RecordingInfo.CameraParameters
import io.github.slam_dunk_app.dataset.RecordingInfo.Distortion
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.sqrt
import org.opencv.calib3d.Calib3d
import org.opencv.core.CvException
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfPoint2f
import org.opencv.core.MatOfPoint3f
import org.opencv.core.Point
import org.opencv.core.Point3
import org.opencv.core.Size

/**
 * Computes a camera's intrinsics and distortion from views of the [Board].
 *
 * Both lens models of the dataset format are fitted, each with four distortion values (what
 * OpenVINS, VINS-Mono and Kalibr take): radtan, which suits ordinary lenses, and equidistant,
 * which suits wide ones. They have the same number of parameters, so the one that leaves the
 * smaller error describes the lens better. Where they describe it about equally well, radtan
 * is taken, the model every tool reads.
 *
 * Every sixth view is kept out of the fit and the values are tested on those: how well values
 * explain the views they were fitted to says less than how well they explain views they have
 * never seen.
 */
object Calibrator {
    /**
     * [errorPx] is the reprojection error on the views the values were fitted to: how far their
     * corners lie from where the values put them (RMS). [testErrorPx] is the same on the
     * [testViews] views kept out of the fit; null if there were too few views to keep any out.
     */
    class Fit(val parameters: CameraParameters, val errorPx: Double, val testErrorPx: Double? = null, val testViews: Int = 0)

    /** Every this-many-th view is kept out of the fit, to test it on. */
    const val TEST_EVERY = 6

    /** [views] as those to fit the values to, and those to test them on. */
    fun split(views: List<View>): Pair<List<View>, List<View>> =
        views.withIndex().partition { it.index % TEST_EVERY != TEST_EVERY - 1 }.let { (fit, test) -> fit.map { it.value } to test.map { it.value } }

    /** Equidistant is taken if its error is below this part of radtan's. */
    private const val CLEARLY_BETTER = 0.9

    /** The values that explain [views] of a [width] x [height] camera best, or null if none can be found. */
    fun calibrate(views: List<View>, width: Int, height: Int): Fit? {
        OpenCv.load()
        val (fitted, tested) = split(views)
        val board = fitted.map(::boardPoints)
        val image = fitted.map(::imagePoints)
        val size = Size(width.toDouble(), height.toDouble())
        // An optical centre outside the image is a fit gone astray, whatever its error.
        fun Fit.sound() = parameters.intrinsics!!.let { (_, _, cx, cy) -> cx in 0.0..width.toDouble() && cy in 0.0..height.toDouble() }
        val radtan = fit(Distortion.Model.RADTAN) { k, d ->
            Calib3d.calibrateCamera(board, image, size, k, d, ArrayList(), ArrayList(), Calib3d.CALIB_FIX_K3)
        }?.takeIf { it.sound() }
        val equidistant = fit(Distortion.Model.EQUIDISTANT) { k, d ->
            val flags = Calib3d.fisheye_CALIB_RECOMPUTE_EXTRINSIC or Calib3d.fisheye_CALIB_FIX_SKEW
            Calib3d.fisheye_calibrate(board, image, size, k, d, ArrayList(), ArrayList(), flags)
        }?.takeIf { it.sound() }
        val best = (if (radtan != null && equidistant != null && equidistant.errorPx >= CLEARLY_BETTER * radtan.errorPx) radtan else equidistant ?: radtan) ?: return null
        return Fit(best.parameters, best.errorPx, error(tested, best.parameters), tested.size)
    }

    /**
     * The reprojection error of given [parameters] on [views], with the board placed anew in each:
     * what values are worth on views they weren't fitted to. Null without views, or if the board
     * can't be placed with them.
     */
    fun error(views: List<View>, parameters: CameraParameters): Double? {
        if (views.isEmpty()) return null
        OpenCv.load()
        val k = cameraMatrix(parameters.intrinsics ?: return null)
        val distortion = parameters.distortion ?: return null
        val d = MatOfDouble(*distortion.values.toDoubleArray())
        val wide = distortion.model == Distortion.Model.EQUIDISTANT
        var squares = 0.0
        for (view in views) {
            val board = boardPoints(view)
            val rotation = Mat()
            val translation = Mat()
            val projected = MatOfPoint2f()
            try {
                val placed = if (wide) {
                    // OpenCV places a board through a radtan lens only: so without the lens, as [pose] does.
                    val ideal = MatOfPoint2f()
                    Calib3d.fisheye_undistortPoints(imagePoints(view), ideal, k, d)
                    Calib3d.solvePnP(board, ideal, Mat.eye(3, 3, CvType.CV_64F), MatOfDouble(), rotation, translation)
                } else {
                    Calib3d.solvePnP(board, imagePoints(view), k, d, rotation, translation)
                }
                if (!placed) return null
                if (wide) Calib3d.fisheye_projectPoints(board, projected, rotation, translation, k, d) else Calib3d.projectPoints(board, rotation, translation, k, d, projected)
            } catch (_: CvException) {
                return null
            }
            val points = FloatArray(view.points.size).also { projected.get(0, 0, it) }
            for (i in points.indices) squares += (points[i] - view.points[i]).let { it * it }
        }
        return sqrt(squares / views.sumOf { it.size }).takeIf { it.isFinite() }?.let { round(it, 3) }
    }

    /**
     * Where the camera was when it took [view] at [timeNs], given its [parameters]; null if the
     * view doesn't tell.
     */
    fun pose(view: View, timeNs: Long, parameters: CameraParameters): CameraPose? {
        OpenCv.load()
        val k = cameraMatrix(parameters.intrinsics ?: return null)
        val distortion = parameters.distortion ?: return null
        val d = MatOfDouble(*distortion.values.toDoubleArray())
        // The corners as a camera without a lens would see them: focal length 1, no distortion.
        val ideal = MatOfPoint2f()
        val rotation = Mat()
        val translation = Mat()
        val found = try {
            when (distortion.model) {
                Distortion.Model.RADTAN -> Calib3d.undistortPoints(imagePoints(view), ideal, k, d)
                Distortion.Model.EQUIDISTANT -> Calib3d.fisheye_undistortPoints(imagePoints(view), ideal, k, d)
            }
            // IPPE: the solver for flat targets.
            Calib3d.solvePnP(boardPoints(view), ideal, Mat.eye(3, 3, CvType.CV_64F), MatOfDouble(), rotation, translation, false, Calib3d.SOLVEPNP_IPPE)
        } catch (_: CvException) {
            // OpenCV throws on views it can't place, such as corners all in one line.
            false
        }
        if (!found) return null
        val cameraFromBoard = Mat()
        Calib3d.Rodrigues(rotation, cameraFromBoard)
        val boardFromCamera = transpose(DoubleArray(9).also { cameraFromBoard.get(0, 0, it) })
        val position = transform(boardFromCamera, DoubleArray(3).also { translation.get(0, 0, it) }) * -1.0
        return CameraPose(timeNs, boardFromCamera, position).takeIf { boardFromCamera.all(Double::isFinite) && position.all(Double::isFinite) }
    }

    private fun cameraMatrix(intrinsics: List<Double>): Mat = Mat.eye(3, 3, CvType.CV_64F).apply {
        put(0, 0, intrinsics[0])
        put(1, 1, intrinsics[1])
        put(0, 2, intrinsics[2])
        put(1, 2, intrinsics[3])
    }

    /** Runs one model's solver, which fills the camera matrix and the distortion and returns the error. */
    private fun fit(model: Distortion.Model, solve: (Mat, Mat) -> Double): Fit? {
        val k = Mat()
        val d = Mat()
        // OpenCV throws when a model can't be fitted to the views at all.
        val error = try {
            solve(k, d)
        } catch (_: CvException) {
            return null
        }
        val intrinsics = listOf(k.get(0, 0)[0], k.get(1, 1)[0], k.get(0, 2)[0], k.get(1, 2)[0])
        val distortion = DoubleArray(d.total().toInt()).also { d.get(0, 0, it) }.take(4)
        if (!error.isFinite() || (intrinsics + distortion).any { !it.isFinite() } || intrinsics[0] <= 0 || intrinsics[1] <= 0) return null
        // Rounded to what the values are good for: a ten-thousandth of a pixel.
        return Fit(CameraParameters(intrinsics.map { round(it, 4) }, Distortion(model, distortion.map { round(it, 6) })), round(error, 3))
    }

    private fun round(value: Double, decimals: Int): Double = BigDecimal(value).setScale(decimals, RoundingMode.HALF_EVEN).toDouble()

    private fun boardPoints(view: View) = MatOfPoint3f(*Array(view.size) { Point3(Board.x(view.ids[it]).toDouble(), Board.y(view.ids[it]).toDouble(), 0.0) })

    private fun imagePoints(view: View) = MatOfPoint2f(*Array(view.size) { Point(view.points[2 * it].toDouble(), view.points[2 * it + 1].toDouble()) })
}
