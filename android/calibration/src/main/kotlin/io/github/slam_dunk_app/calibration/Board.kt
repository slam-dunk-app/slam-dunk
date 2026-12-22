package io.github.slam_dunk_app.calibration

import kotlin.math.hypot

/**
 * The calibration target: a ChArUco board, a chessboard with an ArUco marker in each white square.
 * The markers tell which part of the board is in view, so it needn't be seen whole (it rarely is
 * near the edges of a wide lens); the chessboard's inner corners are the points that are measured.
 *
 * Lengths are in squares. The calibration finds the camera's intrinsics and distortion, which
 * don't depend on how large the board is printed, only on its squares being square.
 */
object Board {
    const val SQUARES_X = 5
    const val SQUARES_Y = 7

    /** A marker's side, as a part of its square's. */
    const val MARKER_RATIO = 0.75f

    /** The inner corners, numbered row by row from the top left (as OpenCV numbers them). */
    const val CORNERS = (SQUARES_X - 1) * (SQUARES_Y - 1)

    fun x(corner: Int): Float = (corner % (SQUARES_X - 1) + 1).toFloat()

    fun y(corner: Int): Float = (corner / (SQUARES_X - 1) + 1).toFloat()
}

/**
 * The board's corners found in one image: corner [ids] (see [Board]) and where each lies, as
 * x, y pairs in [points], in pixels.
 */
class View(val ids: IntArray, val points: FloatArray) {
    init {
        require(points.size == 2 * ids.size) { "one x, y pair per corner" }
    }

    val size: Int
        get() = ids.size

    /**
     * The side of the board's squares where they appear smallest, in pixels: the least distance
     * between two corners that are neighbours on the board. Null if no two of the corners are.
     */
    fun smallestSquare(): Float? {
        val columns = Board.SQUARES_X - 1
        var smallest: Float? = null
        for (i in ids.indices) {
            for (j in ids.indices) {
                // The corner to the right, or the one below.
                val beside = ids[j] == ids[i] + 1 && ids[i] % columns != columns - 1
                if (beside || ids[j] == ids[i] + columns) {
                    val side = hypot(points[2 * i] - points[2 * j], points[2 * i + 1] - points[2 * j + 1])
                    if (smallest == null || side < smallest) smallest = side
                }
            }
        }
        return smallest
    }
}
