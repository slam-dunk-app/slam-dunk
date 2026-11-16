package ch.vamr.recorder.calibration

import ch.vamr.calibration.BoardDetector
import ch.vamr.calibration.Calibrator
import ch.vamr.calibration.ImuAlignment
import ch.vamr.calibration.View
import ch.vamr.calibration.ViewSelector
import ch.vamr.core.BoardSight
import ch.vamr.dataset.ImuSample
import ch.vamr.dataset.RecordingInfo
import ch.vamr.recorder.capture.CapturedFrame
import java.io.File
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
 * it; then, from [startMoving], keeps every frame that shows the board, and the IMU's samples
 * with them; then works out the calibration from all that ([compute]). The moving can be done
 * again, with the views as they are. Detection takes longer than a frame lasts, so it runs on a
 * thread of its own and frames that come meanwhile are skipped.
 *
 * [onProgress] is called on that thread after every frame looked at. With [log] (debug builds),
 * what the moving about gave is written there each time the calibration is worked out, to look
 * into one that went wrong.
 */
class CalibrationSession(
    private val width: Int,
    private val height: Int,
    private val log: File?,
    private val onProgress: (views: Int, sight: BoardSight, coverage: Coverage) -> Unit,
) {
    /**
     * What was worked out: the camera's [parameters] (with the IMU's, if [imu] was found), their
     * error on the views they were fitted to ([errorPx]) and on the [testViews] kept out of the
     * fit ([testErrorPx]), the number of [views] in all, the error of the phone's own values (on
     * the views kept out, or on all if none were), whether the phone was moved about for the IMU
     * and, if that told nothing, why.
     */
    class Computed(
        val parameters: RecordingInfo.CameraParameters,
        val errorPx: Double,
        val testErrorPx: Double?,
        val testViews: Int,
        val views: Int,
        val ownErrorPx: Double?,
        val imu: ImuAlignment.Fit?,
        val moved: Boolean,
        val imuProblem: ImuAlignment.Problem?,
    )

    /** A frame taken while the phone moved: the board in it, and when the frame saw it. */
    private class Moving(val view: View, val timeNs: Long, val frame: CapturedFrame)

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "calibration") }
    private val busy = AtomicBoolean()
    private val detector by lazy { BoardDetector() }
    private val selector = ViewSelector(width)
    private var taken = FloatArray(0)

    /** Frames are looked at: not while the calibration is worked out, nor after. */
    @Volatile
    private var looking = true

    @Volatile
    private var moving = false
    private var moved = false
    private val movingFrames = ArrayList<Moving>()
    private val samples = ArrayList<ImuSample>()

    /** The views are in: from now on the phone is moved about. Again, it starts over. */
    fun startMoving() {
        worker.execute {
            movingFrames.clear()
            synchronized(samples) { samples.clear() }
            moved = true
            moving = true
            looking = true
        }
    }

    /** Takes an IMU sample, from any thread. Kept only while the phone is moved about. */
    fun imu(sample: ImuSample) {
        if (moving) synchronized(samples) { samples += sample }
    }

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
        val sight = if (moving) {
            val enough = seen?.takeIf { it.size >= ViewSelector.MIN_CORNERS }
            if (enough != null) movingFrames += Moving(enough, sawBoardAt(frame, enough), frame)
            if (enough == null) BoardSight.NONE else BoardSight.SEEN
        } else when (selector.offer(seen, frame.timeNs)) {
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
     * When [frame] saw the board: the middle of its exposure in the rows the board is in. The
     * sensor reads its rows out one after another, so the lower in the frame, the later.
     */
    private fun sawBoardAt(frame: CapturedFrame, view: View): Long {
        val row = (0 until view.size).sumOf { view.points[2 * it + 1].toDouble() } / view.size
        val exposure = frame.exposureTimeS.takeIf { it.isFinite() } ?: 0.0
        val readout = frame.rollingShutterReadoutS.takeIf { it.isFinite() } ?: 0.0
        return frame.timeNs + ((exposure / 2 + readout * row / frame.height) * 1e9).toLong()
    }

    /**
     * Works out the calibration from what was collected, which ends here; [done] gets it, or null
     * if the views allow none, on the run's thread. [own] are the phone's own values, to compare with.
     */
    fun compute(own: RecordingInfo.CameraParameters?, done: (Computed?) -> Unit) {
        worker.execute {
            looking = false
            moving = false
            val views = selector.views
            val fit = runCatching { Calibrator.calibrate(views, width, height) }.getOrNull()
            done(
                fit?.let {
                    // The camera's path from the board, now that the camera is known, against the IMU.
                    val poses = movingFrames.mapNotNull { frame -> Calibrator.pose(frame.view, frame.timeNs, it.parameters) }
                    val imu = if (moved) ImuAlignment.align(poses, synchronized(samples) { samples.toList() }) else null
                    if (moved) log?.let { dir -> runCatching { writeLog(dir, it, imu) } }
                    Computed(
                        it.parameters.copy(tImuCamera = imu?.fit?.tImuCamera, timeOffsetS = imu?.fit?.timeOffsetS),
                        it.errorPx,
                        it.testErrorPx,
                        it.testViews,
                        views.size,
                        own?.let { values -> Calibrator.error(Calibrator.split(views).second.ifEmpty { views }, values) },
                        imu?.fit,
                        moved,
                        imu?.problem,
                    )
                },
            )
        }
    }

    /**
     * Writes what the moving about gave into [dir]: the frames with the board (when each was
     * taken, its exposure and readout times, the board's mean row, and the camera's place by it),
     * the IMU's samples, and what came of it.
     */
    private fun writeLog(dir: File, fit: Calibrator.Fit, imu: ImuAlignment.Outcome?) {
        dir.mkdirs()
        File(dir, "frames.csv").writeText(
            "frame_ns,exposure_s,readout_s,mean_row,rows,corners,pose\n" + movingFrames.joinToString("\n") { m ->
                val row = (0 until m.view.size).sumOf { m.view.points[2 * it + 1].toDouble() } / m.view.size
                val pose = Calibrator.pose(m.view, m.timeNs, fit.parameters)?.let { (it.rotation + it.position).joinToString(" ") }.orEmpty()
                listOf(m.frame.timeNs, m.frame.exposureTimeS, m.frame.rollingShutterReadoutS, row, m.frame.height, m.view.size, pose).joinToString(",")
            },
        )
        File(dir, "imu.csv").writeText(
            "time_ns,gx,gy,gz,ax,ay,az\n" + synchronized(samples) { samples.toList() }.joinToString("\n") { s ->
                listOf(s.timeNs, s.gx, s.gy, s.gz, s.ax, s.ay, s.az).joinToString(",")
            },
        )
        File(dir, "result.txt").writeText(
            "intrinsics ${fit.parameters.intrinsics}\ndistortion ${fit.parameters.distortion}\nerror_px ${fit.errorPx}\n" +
                "problem ${imu?.problem}\nT_imu_camera ${imu?.fit?.tImuCamera}\ntime_offset_s ${imu?.fit?.timeOffsetS}\n" +
                "gyro_residual ${imu?.fit?.gyroResidual}\ndistance_measured ${imu?.fit?.distanceMeasured}\nsquare_m ${imu?.fit?.squareM}\n",
        )
    }

    /** Stops looking at frames, until the phone is moved about again. */
    fun pause() {
        looking = false
        moving = false
    }

    /** Ends the run and drops what it collected. */
    fun close() {
        looking = false
        worker.shutdown()
    }
}
