package io.github.slam_dunk_app.calibration

import kotlin.math.hypot

/**
 * Picks the views a calibration is computed from, out of the detections in the camera's frames.
 * A detection becomes a view if it
 *
 * - shows enough of the board,
 * - is still: its corners barely moved since the frame before. Phone cameras read a frame out row
 *   by row over tens of milliseconds, so a moving board comes out bent;
 * - is new: its corners lie somewhere else than in every view taken so far. Moving, turning or
 *   tilting the board, or changing its distance, all move them.
 *
 * Distances are measured against the image's width, so the same rules hold at every resolution.
 */
class ViewSelector(imageWidth: Int) {
    private val stillPxPerS = STILL_PER_S * imageWidth
    private val newPx = NEW * imageWidth
    private val taken = ArrayList<View>()
    private var previous: View? = null
    private var previousNs = 0L

    /** What became of a frame. */
    enum class Outcome {
        /** It shows too little of the board, or none. */
        NO_BOARD,

        /** The board moves, or was only just found. */
        MOVING,

        /** The board is still, but a view from here was taken already. */
        SEEN,

        /** It became a view. */
        TAKEN,
    }

    val views: List<View>
        get() = taken

    /** Offers the detection in the frame taken at [timeNs], null if the frame shows no board. */
    fun offer(detection: View?, timeNs: Long): Outcome {
        val before = previous
        val seconds = (timeNs - previousNs) / 1e9
        previous = detection
        previousNs = timeNs
        if (detection == null || detection.size < MIN_CORNERS) return Outcome.NO_BOARD
        if (before == null || seconds <= 0 || seconds > MAX_GAP_S) return Outcome.MOVING
        val moved = distance(detection, before) ?: return Outcome.MOVING
        if (moved / seconds > stillPxPerS) return Outcome.MOVING
        if (taken.any { view -> distance(detection, view)?.let { it < newPx } == true }) return Outcome.SEEN
        taken += detection
        return Outcome.TAKEN
    }

    companion object {
        /** Fewer corners say too little about where the board is. */
        const val MIN_CORNERS = 8

        /** Still: slower than this part of the image's width per second. */
        const val STILL_PER_S = 0.02

        /** New: further than this part of the image's width from every view taken. */
        const val NEW = 0.08

        /**
         * Frames further apart than this say nothing about how fast the board moves. Well above the
         * time a slow phone takes to look at one frame, or it would never see the board still.
         */
        const val MAX_GAP_S = 1.0

        /** Two views are compared by the corners they share; fewer than this compare nothing. */
        const val MIN_SHARED = 4

        /**
         * How far apart two views are: the mean distance between the corners both have, in pixels.
         * Null if they share fewer than [MIN_SHARED], which makes them different views.
         */
        fun distance(a: View, b: View): Double? {
            var sum = 0.0
            var shared = 0
            for (i in a.ids.indices) {
                val j = b.ids.indexOf(a.ids[i])
                if (j < 0) continue
                sum += hypot(a.points[2 * i] - b.points[2 * j], a.points[2 * i + 1] - b.points[2 * j + 1])
                shared++
            }
            return if (shared < MIN_SHARED) null else sum / shared
        }
    }
}
