package io.github.slam_dunk_app.calibration

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.slam_dunk_app.dataset.RecordingInfo.CameraParameters
import io.github.slam_dunk_app.dataset.RecordingInfo.Distortion
import kotlin.math.cos
import kotlin.random.Random
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.calib3d.Calib3d
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfPoint2f
import org.opencv.core.MatOfPoint3f
import org.opencv.core.Point3

/**
 * The calibrator against cameras whose values are known: the board is projected through a camera
 * model from many sides, and the calibration must find the model and its values again.
 */
@RunWith(AndroidJUnit4::class)
class CalibratorTest {
    private val width = 1024
    private val height = 768

    /** An ordinary lens, about 80 degrees wide, with tangential distortion as no fisheye model has it. */
    private val ordinary = CameraParameters(listOf(600.0, 598.0, 520.0, 380.0), Distortion(Distortion.Model.RADTAN, listOf(0.08, -0.05, 0.004, -0.003)))

    /** A wide lens, about 110 degrees, as a phone's ultra-wide. */
    private val wide = CameraParameters(listOf(358.0, 357.0, 508.0, 388.0), Distortion(Distortion.Model.EQUIDISTANT, listOf(0.02, -0.01, 0.004, -0.001)))

    /** A lens without any distortion. */
    private val ideal = CameraParameters(listOf(960.0, 960.0, 512.0, 384.0), Distortion(Distortion.Model.RADTAN, listOf(0.0, 0.0, 0.0, 0.0)))

    /**
     * Thirty views of the board through [camera]: in front of it, to all sides, tilted every way.
     * With [noisePx], each corner is that far off at most, as corners found in real pictures are.
     */
    private fun views(camera: CameraParameters, noisePx: Float = 0f): List<View> {
        val noise = Random(1)
        OpenCv.load()
        val (fx, fy, cx, cy) = camera.intrinsics!!
        val k = Mat.eye(3, 3, CvType.CV_64F).apply {
            put(0, 0, fx)
            put(1, 1, fy)
            put(0, 2, cx)
            put(1, 2, cy)
        }
        val d = MatOfDouble(*camera.distortion!!.values.toDoubleArray())
        val ids = IntArray(Board.CORNERS) { it }
        // The board's own coordinates, centred, so that the poses below turn it about its middle.
        val board = MatOfPoint3f(*Array(ids.size) { Point3(Board.x(it) - Board.SQUARES_X / 2.0, Board.y(it) - Board.SQUARES_Y / 2.0, 0.0) })
        return (0 until 30).mapNotNull { i ->
            val turn = i * 2.4
            val distance = 7.0 + i % 4 * 2.5
            val rotation = MatOfDouble(0.45 * sin(turn), 0.45 * cos(turn), 0.3 * sin(0.7 * i))
            val translation = MatOfDouble(distance * 0.55 * cos(1.3 * i), distance * 0.4 * sin(1.3 * i), distance)
            val image = MatOfPoint2f()
            if (camera.distortion!!.model == Distortion.Model.EQUIDISTANT) {
                Calib3d.fisheye_projectPoints(board, image, rotation, translation, k, d)
            } else {
                Calib3d.projectPoints(board, rotation, translation, k, d, image)
            }
            val points = FloatArray(2 * ids.size).also { image.get(0, 0, it) }
            for (p in points.indices) points[p] += (2 * noise.nextFloat() - 1) * noisePx
            // As a camera would: only the corners inside the picture.
            val seen = ids.filter { points[2 * it] in 0f..width.toFloat() && points[2 * it + 1] in 0f..height.toFloat() }
            // Calibrator numbers the corners from the board's top left, not from its middle; a view
            // only says where each corner is in the image, so the shift doesn't matter.
            View(seen.toIntArray(), seen.flatMap { listOf(points[2 * it], points[2 * it + 1]) }.toFloatArray()).takeIf { it.size >= ViewSelector.MIN_CORNERS }
        }
    }

    private fun assertFinds(camera: CameraParameters) {
        val views = views(camera)
        assertTrue("only ${views.size} views", views.size >= 20)
        val fit = Calibrator.calibrate(views, width, height)!!
        assertEquals(camera.distortion!!.model, fit.parameters.distortion!!.model)
        assertTrue("error ${fit.errorPx} px", fit.errorPx < 0.01)
        // Every sixth view was kept out of the fit, and the values hold on those too.
        assertEquals(views.size / Calibrator.TEST_EVERY, fit.testViews)
        assertTrue("error ${fit.testErrorPx} px on the views kept out", fit.testErrorPx!! < 0.01)
        for (i in 0 until 4) {
            assertEquals("intrinsics[$i]", camera.intrinsics!![i], fit.parameters.intrinsics!![i], 0.05)
            assertEquals("distortion[$i]", camera.distortion!!.values[i], fit.parameters.distortion!!.values[i], 1e-3)
        }
    }

    @Test
    fun findsAnOrdinaryLens() = assertFinds(ordinary)

    @Test
    fun findsAWideLens() = assertFinds(wide)

    @Test
    fun takesRadtanWhereBothModelsDescribeTheLensAsWell() {
        // Equidistant follows a lens without distortion closely too; the noise decides which is a hair ahead.
        val fit = Calibrator.calibrate(views(ideal, noisePx = 0.3f), width, height)!!
        assertEquals(Distortion.Model.RADTAN, fit.parameters.distortion!!.model)
        assertEquals(960.0, fit.parameters.intrinsics!![0], 3.0)
    }

    /** The view of the whole board from a camera turned by [turned] and moved by [moved] against it. */
    private fun viewFrom(camera: CameraParameters, turned: DoubleArray, moved: DoubleArray): View {
        OpenCv.load()
        val (fx, fy, cx, cy) = camera.intrinsics!!
        val k = Mat.eye(3, 3, CvType.CV_64F).apply {
            put(0, 0, fx)
            put(1, 1, fy)
            put(0, 2, cx)
            put(1, 2, cy)
        }
        val d = MatOfDouble(*camera.distortion!!.values.toDoubleArray())
        val ids = IntArray(Board.CORNERS) { it }
        val board = MatOfPoint3f(*Array(ids.size) { Point3(Board.x(it).toDouble(), Board.y(it).toDouble(), 0.0) })
        val image = MatOfPoint2f()
        if (camera.distortion!!.model == Distortion.Model.EQUIDISTANT) {
            Calib3d.fisheye_projectPoints(board, image, MatOfDouble(*turned), MatOfDouble(*moved), k, d)
        } else {
            Calib3d.projectPoints(board, MatOfDouble(*turned), MatOfDouble(*moved), k, d, image)
        }
        return View(ids, FloatArray(2 * ids.size).also { image.get(0, 0, it) })
    }

    private fun assertPlacesTheCamera(camera: CameraParameters) {
        val turned = doubleArrayOf(0.3, -0.2, 0.1)
        val moved = doubleArrayOf(-2.5, -3.5, 9.0)
        val pose = Calibrator.pose(viewFrom(camera, turned, moved), 42, camera)!!
        assertEquals(42, pose.timeNs)
        // p_camera = R p_board + t, so the camera's axes in the board's frame are Rᵀ, and it stands at −Rᵀ t.
        val boardFromCamera = transpose(rotation(turned))
        val position = transform(boardFromCamera, moved) * -1.0
        for (i in 0 until 9) assertEquals("rotation[$i]", boardFromCamera[i], pose.rotation[i], 1e-4)
        for (i in 0 until 3) assertEquals("position[$i]", position[i], pose.position[i], 1e-3)
    }

    @Test
    fun placesTheCameraThroughAnOrdinaryLens() = assertPlacesTheCamera(ordinary)

    @Test
    fun placesTheCameraThroughAWideLens() = assertPlacesTheCamera(wide)

    @Test
    fun testsTheValuesOnViewsKeptOutOfTheFit() {
        // Corners up to 0.3 px off each way lie 0.24 px (RMS) from where they should.
        val fit = Calibrator.calibrate(views(wide, noisePx = 0.3f), width, height)!!
        assertEquals(5, fit.testViews)
        assertEquals(0.24, fit.testErrorPx!!, 0.08)
        // Too few views to keep any out.
        assertEquals(0, Calibrator.calibrate(views(wide).take(Calibrator.TEST_EVERY - 1), width, height)?.testViews ?: 0)
        assertEquals(null, Calibrator.error(emptyList(), wide))
    }

    @Test
    fun measuresGivenValuesThroughAWideLensToo() {
        val views = views(wide)
        assertTrue(Calibrator.error(views, wide)!! < 0.01)
        val (fx, fy, cx, cy) = wide.intrinsics!!
        // A wrong optical centre can't be made up for by where the board is placed.
        assertTrue(Calibrator.error(views, wide.copy(intrinsics = listOf(fx, fy, cx + 40, cy - 30)))!! > 0.5)
    }

    @Test
    fun measuresGivenValuesOnTheSameViews() {
        val views = views(ordinary)
        val right = Calibrator.error(views, ordinary)!!
        assertTrue("error $right px with the camera's own values", right < 0.01)
        // The board's pose can make up for a wrong focal length, but not for a wrong distortion.
        val wrong = Calibrator.error(views, ordinary.copy(distortion = Distortion(Distortion.Model.RADTAN, listOf(0.0, 0.0, 0.0, 0.0))))!!
        assertTrue("error $wrong px without the distortion", wrong > 0.5)
    }
}
