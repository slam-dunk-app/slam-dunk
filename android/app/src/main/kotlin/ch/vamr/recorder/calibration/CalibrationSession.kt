package ch.vamr.recorder.calibration

import ch.vamr.calibration.Board
import ch.vamr.calibration.BoardDetector
import ch.vamr.calibration.CameraPose
import ch.vamr.calibration.Calibrator
import ch.vamr.calibration.ImuAlignment
import ch.vamr.calibration.SplineCalibration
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
import kotlin.math.abs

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
 * all that went into the calibration and what came of it is written into a new folder in it each
 * time it is worked out, so that one that went wrong can be worked out again on a computer.
 */
class CalibrationSession(
    private val width: Int,
    private val height: Int,
    private val log: File?,
    private val onProgress: (views: Int, sight: BoardSight, coverage: Coverage) -> Unit,
) {
    /**
     * What was worked out: the camera's [parameters], with how it sits to the IMU if that was found
     * ([distanceMeasured]: with the distance, else the translation is zero), their error on the
     * views they were fitted to ([errorPx]) and on the [testViews] kept out of the fit
     * ([testErrorPx]), the number of [views] in all, the error of the phone's own values (on the
     * views kept out, or on all if none were), whether the phone was moved about for the IMU and,
     * if that told nothing, why. [squareM] is the board's square as measured, if the IMU was found.
     *
     * How the camera sits to the IMU comes from the Kalibr-faithful fit ([kalibr]); only if that
     * found nothing, from the pose fit ([imu]). [spline] is the fast fit, shown beside the others
     * while the methods are compared.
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
        val squareM: Double?,
        val spline: SplineCalibration.Result?,
        val kalibr: SplineCalibration.Result?,
        val distanceMeasured: Boolean,
    )

    /**
     * A frame taken while the phone moved: the board in it, and what tells when the frame saw it
     * (see [sawBoardAt]). Only the numbers are kept: the frame's buffer goes back for reuse.
     */
    private class Moving(val view: View, val frameNs: Long, val exposureS: Double, val readoutS: Double, val rows: Int) {
        /** The board's mean row, in pixels. */
        val row: Double
            get() = (0 until view.size).sumOf { view.points[2 * it + 1].toDouble() } / view.size

        /**
         * When the frame saw the board: the middle of its exposure in the rows the board is in.
         * The sensor reads its rows out one after another, so the lower in the frame, the later.
         */
        val sawBoardAt: Long
            get() {
                val exposure = exposureS.takeIf { it.isFinite() } ?: 0.0
                val readout = readoutS.takeIf { it.isFinite() } ?: 0.0
                return frameNs + ((exposure / 2 + readout * row / rows) * 1e9).toLong()
            }
    }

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
            if (enough != null) movingFrames += Moving(enough, frame.timeNs, frame.exposureTimeS, frame.rollingShutterReadoutS, frame.height)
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
     * Works out the calibration from what was collected, which ends here; [done] gets it, or null
     * if the views allow none, on the run's thread. [own] are the phone's own values, to compare
     * with; [squareM] is the board's square as measured, for the IMU.
     */
    fun compute(own: RecordingInfo.CameraParameters?, squareM: Double, done: (Computed?) -> Unit) {
        worker.execute {
            looking = false
            moving = false
            val views = selector.views
            val fit = runCatching { Calibrator.calibrate(views, width, height) }.getOrNull()
            // The camera's path from the board, now that the camera is known, against the IMU.
            val poses = fit?.let { movingFrames.map { frame -> Calibrator.pose(frame.view, frame.sawBoardAt, it.parameters) } }.orEmpty()
            val imu = if (fit != null && moved) ImuAlignment.align(poses.filterNotNull(), synchronized(samples) { samples.toList() }) else null
            val spline = if (fit != null && moved) runCatching { spline(fit.parameters, poses, own, imu?.fit, squareM, SplineCalibration.Settings()) }.getOrNull() else null
            val kalibr = if (fit != null && moved) runCatching { spline(fit.parameters, poses, own, imu?.fit, squareM, SplineCalibration.Settings.kalibr()) }.getOrNull() else null
            // A folder of its own each time: Android doesn't let a reinstalled app overwrite what an earlier install wrote.
            log?.let { runs -> runCatching { writeLog(File(runs, RUN_NAME.format(java.time.LocalDateTime.now())), views, fit, poses, imu, spline, kalibr, own, squareM) } }
            // The Kalibr-faithful fit is what is kept; its distance only where it pins it down.
            val main = kalibr?.let { k -> if (k.translationObservable) k.tImuCamera else k.tImuCamera.mapIndexed { r, row -> if (r < 3) row.take(3) + 0.0 else row } }
            done(
                fit?.let {
                    Computed(
                        it.parameters.copy(tImuCamera = main ?: imu?.fit?.tImuCamera, timeOffsetS = kalibr?.timeOffsetS ?: imu?.fit?.timeOffsetS),
                        it.errorPx,
                        it.testErrorPx,
                        it.testViews,
                        views.size,
                        own?.let { values -> Calibrator.error(Calibrator.split(views).second.ifEmpty { views }, values) },
                        imu?.fit,
                        moved,
                        imu?.problem.takeIf { kalibr == null },
                        squareM.takeIf { kalibr != null || imu?.fit != null },
                        spline,
                        kalibr,
                        kalibr?.translationObservable ?: (imu?.fit?.distanceMeasured == true),
                    )
                },
            )
        }
    }

    /**
     * The Kalibr-style fit of the same run: every corner and every IMU sample at once. It starts
     * from the camera's axes along the IMU's as the phone reports them, or else as the frame-pair
     * fit found them, rounded to a plain exchange of axes either way, so that what it finds is its own.
     */
    private fun spline(
        camera: RecordingInfo.CameraParameters,
        poses: List<CameraPose?>,
        own: RecordingInfo.CameraParameters?,
        imu: ImuAlignment.Fit?,
        squareM: Double,
        settings: SplineCalibration.Settings,
    ): SplineCalibration.Result? {
        val start = (own?.tImuCamera ?: imu?.tImuCamera)?.let(::axisSwap) ?: return null
        val frames = movingFrames.withIndex().map { (i, m) ->
            val exposure = m.exposureS.takeIf { it.isFinite() } ?: 0.0
            SplineCalibration.Frame(m.frameNs + (exposure / 2 * 1e9).toLong(), m.view, poses.getOrNull(i), m.row)
        }
        val first = movingFrames.firstOrNull() ?: return null
        val input = SplineCalibration.Input(
            frames, synchronized(samples) { samples.toList() }, camera,
            readoutS = first.readoutS.takeIf { it.isFinite() } ?: 0.0, rows = first.rows,
            imuFromCamera = start, timeOffsetS = imu?.timeOffsetS ?: 0.0, squareM = squareM,
        )
        return SplineCalibration.calibrate(input, settings)
    }

    /** The exchange of axes nearest to T_imu_camera's rotation: each camera axis along the IMU axis it is closest to. */
    private fun axisSwap(t: List<List<Double>>): DoubleArray = DoubleArray(9).also { r ->
        for (c in 0 until 3) {
            val along = (0 until 3).maxBy { abs(t[it][c]) }
            r[3 * along + c] = if (t[along][c] < 0) -1.0 else 1.0
        }
    }

    /**
     * Writes all that went into the calibration into [dir], and what came of it, so that it can
     * be worked out again elsewhere: the still [views] (views.csv: each one's corner ids and
     * their x y in pixels; every [Calibrator.TEST_EVERY]th is a test view); the frames with the
     * board while the phone moved (frames.csv: what tells when each saw it, its corners, and the
     * camera's place by it, [poses], as the 3 × 3 rotation by rows and the position in squares);
     * the IMU's samples (imu.csv); and the camera, the phone's own camera–IMU values and what the
     * IMU's fit came to (result.txt).
     */
    private fun writeLog(
        dir: File,
        views: List<View>,
        fit: Calibrator.Fit?,
        poses: List<CameraPose?>,
        imu: ImuAlignment.Outcome?,
        spline: SplineCalibration.Result?,
        kalibr: SplineCalibration.Result?,
        own: RecordingInfo.CameraParameters?,
        squareM: Double,
    ) {
        dir.mkdirs()
        fun View.columns() = listOf(ids.joinToString(" "), points.joinToString(" "))
        File(dir, "views.csv").writeText(
            "view,ids,points\n" + views.withIndex().joinToString("\n") { (i, v) -> (listOf(i) + v.columns()).joinToString(",") },
        )
        File(dir, "frames.csv").writeText(
            "frame_ns,exposure_s,readout_s,rows,mean_row,time_ns,corners,ids,points,pose\n" + movingFrames.withIndex().joinToString("\n") { (i, m) ->
                val pose = poses.getOrNull(i)?.let { (it.rotation + it.position).joinToString(" ") }.orEmpty()
                (listOf(m.frameNs, m.exposureS, m.readoutS, m.rows, m.row, m.sawBoardAt, m.view.size) + m.view.columns() + pose).joinToString(",")
            },
        )
        File(dir, "imu.csv").writeText(
            "time_ns,gx,gy,gz,ax,ay,az\n" + synchronized(samples) { samples.toList() }.joinToString("\n") { s ->
                listOf(s.timeNs, s.gx, s.gy, s.gz, s.ax, s.ay, s.az).joinToString(",")
            },
        )
        val outcome = when {
            !moved -> "not moved"
            imu == null -> "no camera calibration"
            imu.fit != null -> "fit"
            else -> "problem ${imu.problem}"
        }
        File(dir, "result.txt").writeText(
            "image_size $width $height\nboard ${Board.SQUARES_X} x ${Board.SQUARES_Y} squares, marker ratio ${Board.MARKER_RATIO}\n" +
                "intrinsics ${fit?.parameters?.intrinsics}\ndistortion ${fit?.parameters?.distortion}\n" +
                "error_px ${fit?.errorPx}\ntest_error_px ${fit?.testErrorPx}\ntest_views ${fit?.testViews}\n" +
                "phone_T_imu_camera ${own?.tImuCamera}\nphone_time_offset_s ${own?.timeOffsetS}\nsquare_m $squareM\n" +
                "imu_outcome $outcome\nT_imu_camera ${imu?.fit?.tImuCamera}\ntime_offset_s ${imu?.fit?.timeOffsetS}\n" +
                "gyro_residual ${imu?.fit?.gyroResidual}\ndistance_measured ${imu?.fit?.distanceMeasured}\n" +
                "spline_T_imu_camera ${spline?.tImuCamera}\nspline_time_offset_s ${spline?.timeOffsetS} ± ${spline?.timeOffsetStdS}\n" +
                "spline_rotation_std_deg ${spline?.rotationStdDeg?.toList()}\nspline_translation_std_m ${spline?.translationStdM?.toList()}\n" +
                "spline_translation_observable ${spline?.translationObservable}\nspline_reprojection_rms_px ${spline?.reprojectionRmsPx}\n" +
                "spline_gyro_rms ${spline?.gyroRms}\nspline_accel_rms ${spline?.accelRms}\nspline_frames ${spline?.frames}\n" +
                "spline_corners ${spline?.corners}\nspline_iterations ${spline?.iterations}\nspline_seconds ${spline?.seconds}\n" +
                "kalibr_T_imu_camera ${kalibr?.tImuCamera}\nkalibr_time_offset_s ${kalibr?.timeOffsetS} ± ${kalibr?.timeOffsetStdS}\n" +
                "kalibr_rotation_std_deg ${kalibr?.rotationStdDeg?.toList()}\nkalibr_translation_std_m ${kalibr?.translationStdM?.toList()}\n" +
                "kalibr_translation_observable ${kalibr?.translationObservable}\nkalibr_reprojection_rms_px ${kalibr?.reprojectionRmsPx}\n" +
                "kalibr_gyro_rms ${kalibr?.gyroRms}\nkalibr_accel_rms ${kalibr?.accelRms}\nkalibr_frames ${kalibr?.frames}\n" +
                "kalibr_corners ${kalibr?.corners}\nkalibr_iterations ${kalibr?.iterations}\nkalibr_seconds ${kalibr?.seconds}\n" +
                "kalibr_extras ${kalibr?.extras}\n",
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

    private companion object {
        val RUN_NAME: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")
    }
}
