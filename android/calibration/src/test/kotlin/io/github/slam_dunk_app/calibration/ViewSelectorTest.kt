package io.github.slam_dunk_app.calibration

import kotlin.test.Test
import io.github.slam_dunk_app.calibration.ViewSelector.Outcome
import kotlin.test.assertEquals

class ViewSelectorTest {
    private val frameNs = 33_000_000L

    /** The whole board, its squares [square] px wide, with its first corner at ([x], [y]). */
    private fun board(x: Float, y: Float, square: Float = 40f, corners: Int = Board.CORNERS) = View(
        IntArray(corners) { it },
        FloatArray(2 * corners) { i -> if (i % 2 == 0) x + Board.x(i / 2) * square else y + Board.y(i / 2) * square },
    )

    /** Offers [view] in two frames in a row, as a board held still is seen. */
    private fun ViewSelector.hold(view: View, atFrame: Long): Outcome {
        offer(view, atFrame * frameNs)
        return offer(view, (atFrame + 1) * frameNs)
    }

    @Test
    fun `takes a board that is held still`() {
        val selector = ViewSelector(1000)
        assertEquals(Outcome.MOVING, selector.offer(board(100f, 100f), 0), "the first frame says nothing about motion")
        assertEquals(Outcome.TAKEN, selector.offer(board(100.2f, 100f), frameNs))
        assertEquals(1, selector.views.size)
    }

    @Test
    fun `waits while the board moves`() {
        val selector = ViewSelector(1000)
        selector.offer(board(100f, 100f), 0)
        // 3 px in a frame is 90 px/s; still is below 20 px/s at this width.
        assertEquals(Outcome.MOVING, selector.offer(board(103f, 100f), frameNs))
        assertEquals(Outcome.TAKEN, selector.offer(board(103.3f, 100f), 2 * frameNs))
    }

    @Test
    fun `takes each place once`() {
        val selector = ViewSelector(1000)
        assertEquals(Outcome.TAKEN, selector.hold(board(100f, 100f), 0))
        assertEquals(Outcome.SEEN, selector.hold(board(130f, 100f), 10), "30 px away is the same view")
        assertEquals(Outcome.TAKEN, selector.hold(board(300f, 100f), 20))
        assertEquals(Outcome.TAKEN, selector.hold(board(100f, 100f, square = 70f), 30), "closer is a new view")
        assertEquals(3, selector.views.size)
    }

    @Test
    fun `needs enough of the board`() {
        assertEquals(Outcome.NO_BOARD, ViewSelector(1000).hold(board(100f, 100f, corners = ViewSelector.MIN_CORNERS - 1), 0))
        assertEquals(Outcome.TAKEN, ViewSelector(1000).hold(board(100f, 100f, corners = ViewSelector.MIN_CORNERS), 0))
    }

    @Test
    fun `forgets the last frame after a gap`() {
        val selector = ViewSelector(1000)
        selector.offer(board(100f, 100f), 0)
        assertEquals(Outcome.NO_BOARD, selector.offer(null, frameNs))
        assertEquals(Outcome.MOVING, selector.offer(board(100f, 100f), 2 * frameNs), "no board in the frame before")
        assertEquals(Outcome.MOVING, selector.offer(board(100f, 100f), 2 * frameNs + 2_000_000_000), "two seconds later")
    }

    @Test
    fun `compares views by the corners they share`() {
        val a = View(intArrayOf(0, 1, 2, 3, 4), floatArrayOf(0f, 0f, 10f, 0f, 20f, 0f, 30f, 0f, 40f, 0f))
        // Corners 1 to 4 again, in another order and 3 px right and 4 px down: 5 px away each.
        val b = View(intArrayOf(4, 3, 2, 1, 9), floatArrayOf(43f, 4f, 33f, 4f, 23f, 4f, 13f, 4f, 500f, 500f))
        assertEquals(5.0, ViewSelector.distance(a, b)!!, 1e-6)
        assertEquals(null, ViewSelector.distance(a, View(intArrayOf(0, 1, 2), FloatArray(6))))
    }

    @Test
    fun `measures the board's squares between neighbouring corners`() {
        assertEquals(40f, board(100f, 100f).smallestSquare())
        // Corners 0 and 1 are neighbours in a row, 0 and 4 in a column; 3 and 4 are at two ends of the board.
        assertEquals(30f, View(intArrayOf(0, 1, 4), floatArrayOf(0f, 0f, 50f, 0f, 0f, 30f)).smallestSquare())
        assertEquals(null, View(intArrayOf(3, 4), floatArrayOf(0f, 0f, 5f, 0f)).smallestSquare())
        assertEquals(null, View(intArrayOf(0, 5, 10), floatArrayOf(0f, 0f, 40f, 40f, 80f, 80f)).smallestSquare(), "diagonal corners only")
    }
}
