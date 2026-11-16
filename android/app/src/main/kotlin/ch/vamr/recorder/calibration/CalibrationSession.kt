package ch.vamr.recorder.calibration

import ch.vamr.calibration.BoardDetector
import ch.vamr.calibration.Calibrator
import ch.vamr.calibration.ViewSelector
import ch.vamr.core.BoardSight
import ch.vamr.dataset.RecordingInfo
import ch.vamr.recorder.capture.CapturedFrame
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Where the board's corners lie in the camera's image: those of the views taken so far, and those
 * seen in the latest frame. Both as x, y pairs in pixels of a [width] x [height] image, in sensor
 * orientation.
 */
class Coverage(val width: Int, val height: Int, val taken: FloatArray, val seen: FloatArray)

/**
 * One run of calibrating: looks for the board in the camera's frames and collects views of it,
 * then works out the calibration from them. Detection takes longer than a frame lasts, so it
 * runs on a thread of its own and frames that come meanwhile are skipped.
 *
 * [onProgress] is called on that thread after every frame looked at.
 */
class CalibrationSession(
    private val width: Int,
    private val height: Int,
    private val onProgress: (views: Int, sight: BoardSight, coverage: Coverage) -> Unit,
) {
    /** What was worked out: the fit, the number of views behind it, and the error of the phone's own values on them. */
    class Computed(val fit: Calibrator.Fit, val views: Int, val ownErrorPx: Double?)

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "calibration") }
    private val busy = AtomicBoolean()
    private val detector by lazy { BoardDetector() }
    private val selector = ViewSelector(width)
    private var taken = FloatArray(0)

    /** Takes over [frame] and releases it. */
    fun frame(frame: CapturedFrame) {
        if (!busy.compareAndSet(false, true)) return frame.release()
        try {
            worker.execute {
                try {
                    look(frame)
                } finally {
                    frame.release()
                    busy.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            // A frame that was on its way when the run ended.
            frame.release()
        }
    }

    private fun look(frame: CapturedFrame) {
        val seen = detector.detect(frame.data, frame.width, frame.height)
        val sight = when (selector.offer(seen, frame.timeNs)) {
            ViewSelector.Outcome.NO_BOARD -> BoardSight.NONE
            ViewSelector.Outcome.MOVING -> BoardSight.MOVING
            ViewSelector.Outcome.SEEN -> BoardSight.SEEN
            ViewSelector.Outcome.TAKEN -> {
                taken += seen!!.points
                BoardSight.SEEN
            }
        }
        onProgress(selector.views.size, sight, Coverage(width, height, taken, seen?.points ?: FloatArray(0)))
    }

    /**
     * Ends the run and works out the calibration from its views; [done] gets it, or null if they
     * allow none, on the run's thread. [own] are the phone's own values, to compare with.
     */
    fun compute(own: RecordingInfo.CameraParameters?, done: (Computed?) -> Unit) {
        worker.execute {
            val views = selector.views
            val fit = runCatching { Calibrator.calibrate(views, width, height) }.getOrNull()
            done(fit?.let { Computed(it, views.size, own?.let { values -> Calibrator.error(views, values) }) })
        }
        worker.shutdown()
    }

    /** Ends the run and drops its views. */
    fun cancel() {
        worker.shutdown()
    }
}
