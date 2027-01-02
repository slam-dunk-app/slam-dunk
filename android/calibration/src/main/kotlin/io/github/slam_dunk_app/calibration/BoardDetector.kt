package io.github.slam_dunk_app.calibration

import android.graphics.Bitmap
import kotlin.math.hypot
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.core.TermCriteria
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.CharucoBoard
import org.opencv.objdetect.CharucoDetector
import org.opencv.objdetect.Objdetect

/**
 * Finds the [Board] in the camera's grayscale frames. For one thread at a time.
 *
 * OpenCV finds the markers and, between them, the corners; it then refines each corner in a window
 * large enough to take in the markers next to it, which pulls the corner up to half a pixel off.
 * So the corners are refined again here, in a window that stays between the markers.
 *
 * A camera focused far away shows a board nearby blurred. Then a marker's cells run into each other,
 * and into the space between the markers: see [charucoDetector] and [MAX_CORRECTION].
 */
class BoardDetector {
    private val detector = charucoDetector()
    private val image = Mat()
    private val corners = Mat()
    private val ids = Mat()

    /**
     * The board's corners in a [width] x [height] frame of 8-bit gray values. Null if it shows none,
     * or shows the board too small to place its corners well.
     */
    fun detect(gray: ByteArray, width: Int, height: Int): View? {
        if (image.cols() != width || image.rows() != height) image.create(height, width, CvType.CV_8UC1)
        image.put(0, 0, gray)
        // OpenCV leaves these as they are when it finds nothing: without this, the last board found would be found again.
        corners.release()
        ids.release()
        detector.detectBoard(image, corners, ids)
        val count = ids.total().toInt()
        if (count == 0) return null
        val view = View(IntArray(count), FloatArray(2 * count))
        ids.get(0, 0, view.ids)
        corners.get(0, 0, view.points)
        val window = window(view) ?: return null
        Imgproc.cornerSubPix(image, corners, Size(window.toDouble(), window.toDouble()), Size(-1.0, -1.0), PRECISION)
        val found = view.points.copyOf()
        corners.get(0, 0, view.points)
        return view.only { i -> hypot(view.points[2 * i] - found[2 * i], view.points[2 * i + 1] - found[2 * i + 1]) <= MAX_CORRECTION }
    }

    /**
     * Half the side of the window a corner is refined in, in pixels: what fits between the markers
     * around the corner where the board's squares appear smallest. Null if that is too little.
     */
    private fun window(view: View): Int? {
        val square = view.smallestSquare() ?: return null
        val betweenMarkers = square * (1 - Board.MARKER_RATIO) / 2
        return (betweenMarkers.toInt() - 1).takeIf { it >= MIN_WINDOW }
    }

    private companion object {
        /** In a smaller window a corner can't be placed to a fraction of a pixel. */
        const val MIN_WINDOW = 2

        /**
         * How far refining may move a corner, in pixels; one that moves further is dropped. OpenCV
         * places corners to about half a pixel, so such a corner has left its place: in a strongly
         * blurred picture it is drawn to the markers, whose edges then reach into the window.
         */
        const val MAX_CORRECTION = 1f
        val PRECISION = TermCriteria(TermCriteria.COUNT + TermCriteria.EPS, 100, 0.001)
    }
}

/** The board as an image to print: [squarePx] pixels per square, with a white margin around it. */
fun boardBitmap(squarePx: Int): Bitmap {
    val margin = squarePx / 2
    val size = Size((Board.SQUARES_X * squarePx + 2 * margin).toDouble(), (Board.SQUARES_Y * squarePx + 2 * margin).toDouble())
    val board = charucoBoard()
    val image = Mat()
    board.generateImage(size, image, margin)
    return Bitmap.createBitmap(image.cols(), image.rows(), Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(image, it) }
}

/** The view with only those of its corners, by their place in it, that [keep] holds for; null if none is left. */
private fun View.only(keep: (Int) -> Boolean): View? {
    val kept = ids.indices.filter(keep)
    if (kept.isEmpty()) return null
    return View(IntArray(kept.size) { ids[kept[it]] }, FloatArray(2 * kept.size) { points[2 * kept[it / 2] + it % 2] })
}

/**
 * OpenCV's detector, set to read blurred markers too. It reads a marker by counting the black and
 * white pixels in each of its cells. By default it counts whole cells; here only their middle half,
 * as blur mixes their edges with the cells beside them.
 */
private fun charucoDetector(): CharucoDetector =
    CharucoDetector(charucoBoard()).apply {
        detectorParameters = detectorParameters.apply { set_perspectiveRemoveIgnoredMarginPerCell(0.25) }
    }

internal fun charucoBoard(): CharucoBoard {
    OpenCv.load()
    val squares = Size(Board.SQUARES_X.toDouble(), Board.SQUARES_Y.toDouble())
    return CharucoBoard(squares, 1f, Board.MARKER_RATIO, Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50))
}

internal object OpenCv {
    private val loaded by lazy { OpenCVLoader.initLocal() }

    /** Loads OpenCV's native library on first use. */
    fun load() = check(loaded) { "OpenCV's native library didn't load" }
}
