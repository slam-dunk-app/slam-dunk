package io.github.slam_dunk_app.calibration

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * The detector against the board it prints itself: the printed board is put into a camera frame
 * at a known place, in perspective, and every corner must be found where it was put.
 */
@RunWith(AndroidJUnit4::class)
class BoardDetectorTest {
    private val width = 1024
    private val height = 768
    private val squarePx = 60
    private val margin = squarePx / 2
    private val detector = BoardDetector()

    /** A frame showing the printed board with its outline at [quad] (top left, top right, bottom right, bottom left). */
    private fun frame(vararg quad: Point): Pair<ByteArray, Mat> {
        val board = Mat()
        Utils.bitmapToMat(boardBitmap(squarePx), board)
        Imgproc.cvtColor(board, board, Imgproc.COLOR_RGBA2GRAY)
        val w = board.cols().toDouble()
        val h = board.rows().toDouble()
        val toFrame = Imgproc.getPerspectiveTransform(MatOfPoint2f(Point(0.0, 0.0), Point(w, 0.0), Point(w, h), Point(0.0, h)), MatOfPoint2f(*quad))
        val frame = Mat()
        Imgproc.warpPerspective(board, frame, toFrame, Size(width.toDouble(), height.toDouble()), Imgproc.INTER_AREA, Core.BORDER_CONSTANT, Scalar(110.0))
        return ByteArray(width * height).also { frame.get(0, 0, it) } to toFrame
    }

    /** Where the frame shows the corners [ids], given how the printed board was put into it. */
    private fun expected(ids: IntArray, toFrame: Mat): FloatArray {
        // A corner lies between four pixels of the printed board; pixel coordinates count from a pixel's middle.
        fun printed(squares: Float) = margin + squares * squarePx - 0.5
        val printed = MatOfPoint2f(*Array(ids.size) { Point(printed(Board.x(ids[it])), printed(Board.y(ids[it]))) })
        val inFrame = MatOfPoint2f()
        Core.perspectiveTransform(printed, inFrame, toFrame)
        return FloatArray(2 * ids.size).also { inFrame.get(0, 0, it) }
    }

    private fun assertFoundWhereShown(view: View, toFrame: Mat, within: Float = 0.15f) {
        val shown = expected(view.ids, toFrame)
        for (i in view.ids.indices) {
            val off = hypot(view.points[2 * i] - shown[2 * i], view.points[2 * i + 1] - shown[2 * i + 1])
            assertTrue("corner ${view.ids[i]} is $off px off", off < within)
        }
    }

    @Test
    fun findsEveryCornerOfTheBoardItPrints() {
        val (gray, toFrame) = frame(Point(300.0, 90.0), Point(690.0, 130.0), Point(650.0, 690.0), Point(270.0, 640.0))
        val view = detector.detect(gray, width, height)!!
        assertEquals(Board.CORNERS, view.size)
        assertEquals((0 until Board.CORNERS).toList(), view.ids.sorted())
        assertFoundWhereShown(view, toFrame)
    }

    @Test
    fun findsTheBoardPartlyOutOfTheFrame() {
        val (gray, toFrame) = frame(Point(-180.0, 150.0), Point(240.0, 120.0), Point(260.0, 700.0), Point(-160.0, 730.0))
        val view = detector.detect(gray, width, height)!!
        assertTrue("found ${view.size} corners", view.size in ViewSelector.MIN_CORNERS until Board.CORNERS)
        assertFoundWhereShown(view, toFrame)
    }

    /** As a camera focused far away shows a board nearby: every point spread over a disc [diameter] pixels wide. */
    private fun blurred(gray: ByteArray, diameter: Int): ByteArray {
        val frame = Mat(height, width, CvType.CV_8UC1).apply { put(0, 0, gray) }
        val disc = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(diameter.toDouble(), diameter.toDouble()))
        val spread = Mat()
        disc.convertTo(spread, CvType.CV_32F, 1 / Core.sumElems(disc).`val`[0])
        Imgproc.filter2D(frame, frame, -1, spread)
        return ByteArray(width * height).also { frame.get(0, 0, it) }
    }

    @Test
    fun findsABlurredBoardAndNoCornerInTheWrongPlace() {
        val (gray, toFrame) = frame(Point(300.0, 90.0), Point(690.0, 130.0), Point(650.0, 690.0), Point(270.0, 640.0))
        for (diameter in listOf(5, 7, 9)) {
            val view = detector.detect(blurred(gray, diameter), width, height)
            assertTrue("blur $diameter px: found ${view?.size} corners", view != null && view.size >= ViewSelector.MIN_CORNERS)
            assertFoundWhereShown(view!!, toFrame, within = 1.5f)
        }
    }

    @Test
    fun findsNothingWithoutABoard() {
        val empty = ByteArray(width * height) { (it % 251).toByte() }
        assertNull(detector.detect(empty, width, height))
        // Nor once the board has left the picture.
        val (gray, _) = frame(Point(300.0, 90.0), Point(690.0, 130.0), Point(650.0, 690.0), Point(270.0, 640.0))
        assertEquals(Board.CORNERS, detector.detect(gray, width, height)!!.size)
        assertNull(detector.detect(empty, width, height))
    }
}
