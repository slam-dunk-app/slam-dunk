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
 * One run of calibrating: looks for the board in the camera's frames and collects still views of
 * it, then works out the calibration from them ([compute]). Detection takes longer than a frame
 * lasts, so it runs on a thread of its own and frames that come meanwhile are skipped.
 *
 * [onProgress] is called on that thread after every frame looked at.
 */
class CalibrationSession(
    private val width: Int,
    private val height: Int,
    private val onProgress: (views: Int, sight: BoardSight, coverage: Coverage) -> Unit,
) {
    /**
     * What was worked out: the camera's [parameters], their error on the views they were fitted
     * to ([errorPx]) and on the [testViews] kept out of the fit ([testErrorPx]), the number of
     * [views] in all, and the error of the phone's own values (on the views kept out, or on all if
     * none were).
     */
    class Computed(
        val parameters: RecordingInfo.CameraParameters,
        val errorPx: Double,
        val testErrorPx: Double?,
        val testViews: Int,
        val views: Int,
        val ownErrorPx: Double?,
    )

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "calibration") }
    private val busy = AtomicBoolean()
    private val detector by lazy { BoardDetector() }
    private val selector = ViewSelector(width)
    private var taken = FloatArray(0)

    /** Frames are looked at: not while the calibration is worked out, nor after. */
    @Volatile
    private var looking = true

    /** Takes over [frame] and releases it. */
    fun frame(frame: CapturedFrame) {
        if (!looking || !busy.compareAndSet(false, true)) return frame.release()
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
            busy.set(false)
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
     * Works out the calibration from the views, which ends looking for more; [done] gets it, or
     * null if the views allow none, on the run's thread. [own] are the phone's own values, to
     * compare with.
     */
    fun compute(own: RecordingInfo.CameraParameters?, done: (Computed?) -> Unit) {
        worker.execute {
            looking = false
            val views = selector.views
            val fit = runCatching { Calibrator.calibrate(views, width, height) }.getOrNull()
            done(
                fit?.let {
                    Computed(
                        it.parameters,
                        it.errorPx,
                        it.testErrorPx,
                        it.testViews,
                        views.size,
                        own?.let { values -> Calibrator.error(Calibrator.split(views).second.ifEmpty { views }, values) },
                    )
                },
            )
        }
    }

    /** Ends the run and drops what it collected. */
    fun close() {
        looking = false
        worker.shutdown()
    }
}
