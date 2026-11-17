package ch.vamr.calibration

import ch.vamr.dataset.ImuSample
import ch.vamr.dataset.RecordingInfo.CameraParameters
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Camera–IMU calibration the way Kalibr does it, cut down to what a phone needs: one batch
 * least-squares fit of a continuous-time trajectory (B-splines, see [Trajectory]) to every board
 * corner the camera saw and every IMU sample, which yields the camera's rotation and position
 * relative to the IMU, the time offset between their clocks, the IMU's biases and gravity
 * (Furgale, Rehder, Siegwart 2013, "Unified temporal and spatial calibration for multi-sensor
 * systems"; rolling shutter as in Huai et al. 2022, "Continuous-time spatiotemporal calibration
 * of a rolling shutter camera-IMU system").
 *
 * Unlike [ImuAlignment], nothing is differentiated from per-frame poses: a corner is a
 * measurement of its own, with its own time (its image row, for the rolling shutter), and the
 * IMU's samples are compared with the trajectory's own derivatives. So a frame whose pose alone
 * is poorly determined (a small board seen nearly face-on) still adds what it does determine,
 * and a frame whose pose alone would be flipped is held in place by the gyroscope.
 *
 * What is left out compared with Kalibr: bias random walk (the biases are constant: fine for a
 * minute), IMU intrinsics (scale, misalignment), estimating intrinsics or the readout time,
 * multiple cameras. The camera's intrinsics and distortion are taken as known.
 *
 * The trajectory is the IMU's: world = the board's frame, the IMU's rotation and position in it.
 * The camera follows from T_imu_camera; the accelerometer measures the IMU's own acceleration.
 *
 * Pure Kotlin; no OpenCV, so it runs (and is tested) on the JVM.
 */
object SplineCalibration {
    /**
     * One camera frame. [timeNs] is on the camera's clock and refers to the middle of the exposure
     * of the image's first row (for Android's start-of-exposure timestamps: add half the exposure
     * time). Either the board's corners ([view]), or only a pose from them ([pose], as
     * [Calibrator.pose] gives; then [poseRow] is the image row the pose's time refers to), or both:
     * the pose then only starts the fit off.
     */
    class Frame(val timeNs: Long, val view: View? = null, val pose: CameraPose? = null, val poseRow: Double = 0.0)

    class Input(
        val frames: List<Frame>,
        val samples: List<ImuSample>,
        val camera: CameraParameters,
        /** Time from the first to the last image row, 0 for a global shutter. */
        val readoutS: Double,
        val rows: Int,
        /** Starting point: T_imu_camera's rotation (the phone's own value, or the one [ImuAlignment] found). */
        val imuFromCamera: Matrix,
        /** Starting point: the camera's position in the IMU's frame, in metres. */
        val cameraInImu: Vector = DoubleArray(3),
        /** Starting point: t_imu = t_camera + this. */
        val timeOffsetS: Double = 0.0,
        val gyroBias: Vector = DoubleArray(3),
        /** The side of the board's squares, in metres: known if printed to scale, else a guess that is estimated. */
        val squareM: Double,
        val estimateSquare: Boolean = false,
    )

    class Settings(
        val knotSpacingS: Double = 0.04,
        val order: Int = 4,
        /** IMU samples are averaged in groups of this many before the fit, to make it faster. */
        val imuDecimation: Int = 4,
        val cornerSigmaPx: Double = 1.0,
        /** Corners further off than this many sigmas count less (Huber). */
        val huber: Double = 3.0,
        val poseSigmaRad: Double = 0.01,
        val poseSigmaSquares: Double = 0.1,
        /** Continuous-time noise densities, inflated over the data sheet as Kalibr recommends. */
        val gyroNoiseDensity: Double = 0.002,
        val accelNoiseDensity: Double = 0.02,
        val maxIterations: Int = 30,
        /** Estimate the camera's position relative to the IMU; without, it stays where [Input.cameraInImu] puts it. */
        val estimateTranslation: Boolean = true,
        val estimateTimeOffset: Boolean = true,
        /**
         * Fit as the JzHuai0108/kalibr fork's kalibr_calibrate_imu_camera does (see [KalibrFit]);
         * then the settings below apply, and of those above only the noise densities,
         * [cornerSigmaPx], [maxIterations] and [estimateTimeOffset].
         */
        val faithful: Boolean = false,
        val poseKnotsPerSecond: Int = 100,
        val poseOrder: Int = 6,
        val biasKnotsPerSecond: Int = 50,
        val biasOrder: Int = 4,
        /** Bias random walks (rad/s²/√Hz, m/s³/√Hz) holding the bias splines; must be above 0. */
        val gyroRandomWalk: Double = 0.0002,
        val accelRandomWalk: Double = 0.003,
        val estimateLineDelay: Boolean = true,
        /** The spline extends this far beyond the frames at each end, twice over (the fork's --timeoffset-padding). */
        val timeOffsetPaddingS: Double = 0.03,
        /** Kalibr's gravity_in_target default: only its length counts. */
        val gravityMagnitude: Double = 9.81,
        /** Drop corners that miss their frame's PnP pose by more than mean + 2σ and 0.2 px, as Kalibr's GridDetector does. */
        val filterCorners: Boolean = true,
        // Beyond the fork, to look into what the fit might be missing:
        /** The fork's --estimate-intrinsics: fx, fy, cx, cy along with the rest. */
        val estimateIntrinsics: Boolean = false,
        /** The fork's --estimate-distortion (radtan k1, k2, p1, p2; and k3, which Kalibr's radtan lacks). */
        val estimateDistortion: Boolean = false,
        /** A bowed board: height bow · r² above its plane, r from its centre. */
        val estimateBoardBow: Boolean = false,
        /** A time offset of the accelerometer's samples against the gyroscope's (separate sensors on Android). */
        val estimateAccelDelay: Boolean = false,
        /** The accelerometer's scale and misalignment, a lower-triangular matrix (as the fork's scale-misalignment model). */
        val estimateAccelScale: Boolean = false,
    ) {
        companion object {
            /** As the fork's kalibr_calibrate_imu_camera runs by default, with --estimate-line-delay. */
            fun kalibr() = Settings(faithful = true, imuDecimation = 1, huber = 0.0)
        }
    }

    class Result(
        /** 4 × 4, rows: p_imu = T_imu_camera · p_camera. */
        val tImuCamera: List<List<Double>>,
        /** t_imu = t_camera + this, in seconds. */
        val timeOffsetS: Double,
        /** One standard deviation of T_imu_camera's rotation about each axis, in degrees. */
        val rotationStdDeg: DoubleArray,
        /** One standard deviation of the camera's position in the IMU's frame, per axis, in metres. */
        val translationStdM: DoubleArray,
        val timeOffsetStdS: Double,
        /** Whether the motion pinned the camera's position down to a centimetre on every axis. */
        val translationObservable: Boolean,
        val squareM: Double,
        val squareStdM: Double,
        val gyroBias: DoubleArray,
        val accelBias: DoubleArray,
        val gravity: DoubleArray,
        /** RMS corner reprojection error, in pixels (null if only poses were given). */
        val reprojectionRmsPx: Double?,
        val gyroRms: Double,
        val accelRms: Double,
        val frames: Int,
        val corners: Int,
        val iterations: Int,
        val seconds: Double,
        /** What else the fit estimated, by name (line delay, accelerometer delay and scale, intrinsics). */
        val extras: Map<String, Double> = emptyMap(),
    )

    fun calibrate(input: Input, settings: Settings = Settings()): Result? =
        if (settings.faithful) KalibrFit(input, settings).run() else Problem(input, settings).run()

    // Indices of the unknowns other than the spline's.
    internal const val ROT = 0
    internal const val TRANS = 3
    internal const val OFFSET = 6
    internal const val GYRO_BIAS = 7
    internal const val ACCEL_BIAS = 10
    internal const val GRAVITY_DIR = 13
    internal const val SQUARE = 15
    internal const val GLOBALS = 16
    internal const val GRAVITY = 9.80665
}

private class CornerFrame(
    /** Camera clock, seconds since the first IMU sample, at the mean row of the frame's corners. */
    val time: Double,
    val boardX: DoubleArray,
    val boardY: DoubleArray,
    val u: DoubleArray,
    val v: DoubleArray,
    /** Each corner's time relative to [time], from its row. */
    val delta: DoubleArray,
)

private class PoseFrame(val time: Double, val rotation: Matrix, val position: Vector)

private class ImuBlock(val time: Double, val rate: Vector, val acceleration: Vector)

private class State(
    val trajectory: Trajectory,
    val imuFromCamera: Matrix,
    val cameraInImu: Vector,
    val offset: Double,
    val gyroBias: Vector,
    val accelBias: Vector,
    /** Gravity's direction in the board's frame; its strength is fixed. */
    val down: Vector,
    val square: Double,
) {
    fun gravity(): Vector = down * SplineCalibration.GRAVITY

    /** Two directions across [down], along which it is updated. */
    fun downBasis(): Pair<Vector, Vector> {
        val axis = if (abs(down[0]) < 0.6) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 1.0, 0.0)
        val b1 = cross(down, axis).let { it * (1 / norm(it)) }
        return b1 to cross(down, b1)
    }

    fun updated(chain: DoubleArray, g: DoubleArray): State {
        val t = trajectory.copy()
        for (i in t.rotations.indices) {
            t.rotations[i] = multiply(t.rotations[i], rotation(doubleArrayOf(chain[6 * i], chain[6 * i + 1], chain[6 * i + 2])))
            for (c in 0 until 3) t.positions[i][c] += chain[6 * i + 3 + c]
        }
        val (b1, b2) = downBasis()
        val d = down + b1 * g[SplineCalibration.GRAVITY_DIR] + b2 * g[SplineCalibration.GRAVITY_DIR + 1]
        return State(
            t,
            multiply(imuFromCamera, rotation(g.sliceArray(SplineCalibration.ROT until SplineCalibration.ROT + 3))),
            cameraInImu + g.sliceArray(SplineCalibration.TRANS until SplineCalibration.TRANS + 3),
            offset + g[SplineCalibration.OFFSET],
            gyroBias + g.sliceArray(SplineCalibration.GYRO_BIAS until SplineCalibration.GYRO_BIAS + 3),
            accelBias + g.sliceArray(SplineCalibration.ACCEL_BIAS until SplineCalibration.ACCEL_BIAS + 3),
            d * (1 / norm(d)),
            square + g[SplineCalibration.SQUARE],
        )
    }
}

private class Problem(val input: SplineCalibration.Input, val settings: SplineCalibration.Settings) {
    private val lens = Lens(input.camera.intrinsics ?: error("intrinsics needed"), input.camera.distortion)
    private val startNs = input.samples.first().timeNs
    private val lineDelay = if (input.rows > 0) input.readoutS / input.rows else 0.0
    private val k = settings.order
    private val local = 6 * k

    private fun seconds(ns: Long) = (ns - startNs) / 1e9

    private val imuTimes = DoubleArray(input.samples.size) { seconds(input.samples[it].timeNs) }

    private val cornerFrames: List<CornerFrame> = input.frames.mapNotNull { f ->
        val view = f.view ?: return@mapNotNull null
        if (view.size < 4) return@mapNotNull null
        val v = DoubleArray(view.size) { view.points[2 * it + 1].toDouble() }
        val meanRow = v.average()
        CornerFrame(
            seconds(f.timeNs) + meanRow * lineDelay,
            DoubleArray(view.size) { Board.x(view.ids[it]).toDouble() },
            DoubleArray(view.size) { Board.y(view.ids[it]).toDouble() },
            DoubleArray(view.size) { view.points[2 * it].toDouble() },
            v,
            DoubleArray(view.size) { (v[it] - meanRow) * lineDelay },
        )
    }

    /** Poses to start from (and to fit to, if there are no corners). */
    private val poseFrames: List<PoseFrame> = input.frames.mapNotNull { f ->
        if (f.pose != null) {
            PoseFrame(seconds(f.timeNs) + f.poseRow * lineDelay, f.pose.rotation, f.pose.position)
        } else {
            val view = f.view ?: return@mapNotNull null
            val pose = PlanarPose.estimate(view, f.timeNs, lens) ?: return@mapNotNull null
            val meanRow = (0 until view.size).sumOf { view.points[2 * it + 1].toDouble() } / view.size
            PoseFrame(seconds(f.timeNs) + meanRow * lineDelay, pose.rotation, pose.position)
        }
    }.sortedBy { it.time }

    private val imuBlocks: List<ImuBlock> = input.samples.chunked(settings.imuDecimation).map { group ->
        val n = group.size.toDouble()
        ImuBlock(
            group.sumOf { seconds(it.timeNs) } / n,
            doubleArrayOf(group.sumOf { it.gx } / n, group.sumOf { it.gy } / n, group.sumOf { it.gz } / n),
            doubleArrayOf(group.sumOf { it.ax } / n, group.sumOf { it.ay } / n, group.sumOf { it.az } / n),
        )
    }

    private val imuRate = (input.samples.size - 1) / (imuTimes.last() - imuTimes.first())
    private val gyroSigma = settings.gyroNoiseDensity * sqrt(imuRate / settings.imuDecimation)
    private val accelSigma = settings.accelNoiseDensity * sqrt(imuRate / settings.imuDecimation)

    fun run(): SplineCalibration.Result? {
        val begin = System.nanoTime()
        if (poseFrames.size < 20 || input.samples.size < 100) return null
        var state = initialState() ?: return null
        var iterations = 0

        // First the trajectory alone, to the starting poses and the IMU, calibration held.
        val first = BooleanArray(SplineCalibration.GLOBALS).also {
            for (i in 0 until 3) {
                it[SplineCalibration.GYRO_BIAS + i] = true
                it[SplineCalibration.ACCEL_BIAS + i] = true
            }
            it[SplineCalibration.GRAVITY_DIR] = true
            it[SplineCalibration.GRAVITY_DIR + 1] = true
        }
        state = optimise(state, first, usePoses = true, maxIterations = 10).let { iterations += it.second; it.first }

        // Then everything, to the corners if there are any.
        val all = first.copyOf().also {
            for (i in 0 until 3) it[SplineCalibration.ROT + i] = true
            if (settings.estimateTranslation) for (i in 0 until 3) it[SplineCalibration.TRANS + i] = true
            it[SplineCalibration.OFFSET] = settings.estimateTimeOffset
            it[SplineCalibration.SQUARE] = input.estimateSquare
        }
        val usePoses = cornerFrames.isEmpty()
        state = optimise(state, all, usePoses, settings.maxIterations).let { iterations += it.second; it.first }

        val final = linearise(state, all, usePoses) ?: return null
        val solution = final.system.solve(0.0, covariance = true) ?: return null
        val cov = solution.extraCovariance!!
        // Scaled by how well the noise model fits, if it fits worse than assumed.
        val scale = maxOf(1.0, final.cost / maxOf(1, final.residuals - 6 * state.trajectory.rotations.size - all.count { it }))
        fun std(i: Int) = sqrt(maxOf(0.0, cov[i][i] * scale))
        val r = state.imuFromCamera
        val p = state.cameraInImu
        val translationStd = DoubleArray(3) { if (settings.estimateTranslation) std(SplineCalibration.TRANS + it) else 0.0 }
        return SplineCalibration.Result(
            tImuCamera = List(3) { row -> List(3) { r[3 * row + it] } + p[row] } + listOf(listOf(0.0, 0.0, 0.0, 1.0)),
            timeOffsetS = state.offset,
            // The rotation is perturbed on the camera's side: R exp(δ); its spread in degrees per axis.
            rotationStdDeg = DoubleArray(3) { Math.toDegrees(std(SplineCalibration.ROT + it)) },
            translationStdM = translationStd,
            timeOffsetStdS = if (settings.estimateTimeOffset) std(SplineCalibration.OFFSET) else 0.0,
            translationObservable = settings.estimateTranslation && translationStd.all { it < 0.01 },
            squareM = state.square,
            squareStdM = if (input.estimateSquare) std(SplineCalibration.SQUARE) else 0.0,
            gyroBias = state.gyroBias,
            accelBias = state.accelBias,
            gravity = state.gravity(),
            reprojectionRmsPx = final.cornerRms,
            gyroRms = final.gyroRms,
            accelRms = final.accelRms,
            frames = if (usePoses) poseFrames.size else cornerFrames.size,
            corners = cornerFrames.sumOf { it.u.size },
            iterations = iterations,
            seconds = (System.nanoTime() - begin) / 1e9,
        )
    }

    /** Levenberg–Marquardt; the state reached and the iterations it took. */
    private fun optimise(start: State, active: BooleanArray, usePoses: Boolean, maxIterations: Int): Pair<State, Int> {
        var state = start
        var current = linearise(state, active, usePoses) ?: return state to 0
        var lambda = 1e-4
        var iterations = 0
        while (iterations < maxIterations) {
            iterations++
            val step = current.system.solve(lambda)
            if (step == null) {
                lambda *= 10
                if (lambda > 1e8) break
                continue
            }
            val candidate = state.updated(step.chain, step.extra)
            val next = linearise(candidate, active, usePoses)
            if (next != null && next.cost < current.cost) {
                val gain = (current.cost - next.cost) / current.cost
                state = candidate
                current = next
                lambda = maxOf(lambda / 3, 1e-8)
                if (gain < 1e-6) break
            } else {
                lambda *= 10
                if (lambda > 1e8) break
            }
        }
        return state to iterations
    }

    private class Linearisation(
        val system: BandedSystem,
        val cost: Double,
        val residuals: Int,
        val cornerRms: Double?,
        val gyroRms: Double,
        val accelRms: Double,
    )

    /** The frame's motion and its derivatives with respect to the spline's local control points and to time. */
    private class FrameState(
        val segment: Int,
        val rotation: Matrix,
        val rate: Vector,
        val position: Vector,
        val velocity: Vector,
        /** 12 × local: rows ε_R (right perturbation), ε_p, ε_ω, ε_v. */
        val jacobian: Array<DoubleArray>,
        /** 12: the same with respect to the frame's time. */
        val timeDerivative: DoubleArray,
    )

    private fun frameState(state: State, ev: TrajectoryEvaluator, t: Double): FrameState? {
        val traj = state.trajectory
        val s = traj.segment(t)
        if (s < 0) return null
        ev.at(t, s)
        val controls = Array(k) { traj.rotations[s + it] }
        val r = DoubleArray(9)
        val w = DoubleArray(3)
        val p = DoubleArray(3)
        val v = DoubleArray(3)
        val a = DoubleArray(3)
        ev.position(s, p, v, a)
        val jac = Array(12) { DoubleArray(local) }
        val jr = Array(3) { DoubleArray(3 * k) }
        val jw = Array(3) { DoubleArray(3 * k) }
        ev.rotationWithJacobian(controls, r, w, jr, jw)
        for (i in 0 until k) {
            for (axis in 0 until 3) {
                for (c in 0 until 3) {
                    jac[c][6 * i + axis] = jr[c][3 * i + axis]
                    jac[6 + c][6 * i + axis] = jw[c][3 * i + axis]
                }
            }
            for (c in 0 until 3) {
                jac[3 + c][6 * i + 3 + c] = ev.value[i]
                jac[9 + c][6 * i + 3 + c] = ev.first[i]
            }
        }
        // ω̇ by differences in time.
        val ht = 1e-4
        val wPlus = TrajectoryEvaluator(traj).motion(minOf(t + ht, traj.end - 1e-9))?.rate ?: w
        val wMinus = TrajectoryEvaluator(traj).motion(maxOf(t - ht, traj.start))?.rate ?: w
        val td = DoubleArray(12)
        for (c in 0 until 3) {
            td[c] = w[c]
            td[3 + c] = v[c]
            td[6 + c] = (wPlus[c] - wMinus[c]) / (2 * ht)
            td[9 + c] = a[c]
        }
        return FrameState(s, r, w, p, v, jac, td)
    }

    /** What one share of the terms adds up to. */
    private class Partial(val system: BandedSystem) {
        var cost = 0.0
        var residuals = 0
        var gyroSq = 0.0
        var accelSq = 0.0
        var imuCount = 0
        var cornerSq = 0.0
        var cornerCount = 0
    }

    /**
     * The normal equations at [state], and its cost. The terms are split into shares, each
     * linearised on its own thread into its own system, and the systems then added up.
     */
    private fun linearise(state: State, active: BooleanArray, usePoses: Boolean): Linearisation? {
        val n = 6 * state.trajectory.rotations.size
        val frames = if (usePoses) poseFrames.size else cornerFrames.size
        val shares = maxOf(1, minOf(Runtime.getRuntime().availableProcessors(), 8))
        val partials = java.util.stream.IntStream.range(0, shares).parallel().mapToObj { share ->
            val partial = Partial(BandedSystem(n, local - 1, SplineCalibration.GLOBALS))
            val ev = TrajectoryEvaluator(state.trajectory)
            for (i in share until imuBlocks.size step shares) imuTerm(state, ev, imuBlocks[i], partial)
            for (i in share until frames step shares) {
                if (usePoses) {
                    val frame = poseFrames[i]
                    val fs = frameState(state, ev, frame.time + state.offset) ?: continue
                    partial.cost += poseTerm(state, fs, frame, partial.system)
                    partial.residuals += 6
                } else {
                    val frame = cornerFrames[i]
                    val fs = frameState(state, ev, frame.time + state.offset) ?: continue
                    cornerTerms(state, fs, frame, partial)
                }
            }
            partial
        }.collect(java.util.stream.Collectors.toList())
        val total = partials[0]
        for (other in partials.drop(1)) {
            total.system.addAll(other.system)
            total.cost += other.cost
            total.residuals += other.residuals
            total.gyroSq += other.gyroSq
            total.accelSq += other.accelSq
            total.imuCount += other.imuCount
            total.cornerSq += other.cornerSq
            total.cornerCount += other.cornerCount
        }
        if (total.imuCount < 50) return null
        total.system.fix(active)
        return Linearisation(
            total.system,
            total.cost,
            total.residuals,
            if (total.cornerCount > 0) sqrt(total.cornerSq / total.cornerCount) else null,
            sqrt(total.gyroSq / (3 * total.imuCount)),
            sqrt(total.accelSq / (3 * total.imuCount)),
        )
    }

    /**
     * One averaged IMU sample: the gyroscope must read the trajectory's rate plus its bias, the
     * accelerometer the trajectory's acceleration less gravity, in the IMU's frame, plus its bias.
     */
    private fun imuTerm(state: State, ev: TrajectoryEvaluator, block: ImuBlock, partial: Partial) {
        val traj = state.trajectory
        val s = traj.segment(block.time)
        if (s < 0) return
        ev.at(block.time, s)
        val controls = Array(k) { traj.rotations[s + it] }
        val rr = DoubleArray(9)
        val ww = DoubleArray(3)
        val p = DoubleArray(3)
        val v = DoubleArray(3)
        val a = DoubleArray(3)
        val jr = Array(3) { DoubleArray(3 * k) }
        val jw = Array(3) { DoubleArray(3 * k) }
        ev.rotationWithJacobian(controls, rr, ww, jr, jw)
        ev.position(s, p, v, a)
        val specific = a - state.gravity()
        val predictedAccel = transformTransposed(rr, specific)
        val r6 = DoubleArray(6)
        for (c in 0 until 3) {
            r6[c] = (ww[c] + state.gyroBias[c] - block.rate[c]) / gyroSigma
            r6[3 + c] = (predictedAccel[c] + state.accelBias[c] - block.acceleration[c]) / accelSigma
        }
        val chain = Array(6) { DoubleArray(local) }
        val global = Array(6) { DoubleArray(SplineCalibration.GLOBALS) }
        // The accelerometer's prediction Rᵀ s, under R exp(φ): Rᵀ s + [Rᵀ s]× φ.
        val sk = skew(predictedAccel)
        for (i in 0 until k) {
            for (axis in 0 until 3) {
                val col = 6 * i + axis
                val src = 3 * i + axis
                for (c in 0 until 3) {
                    chain[c][col] = jw[c][src] / gyroSigma
                    chain[3 + c][col] = (sk[3 * c] * jr[0][src] + sk[3 * c + 1] * jr[1][src] + sk[3 * c + 2] * jr[2][src]) / accelSigma
                }
            }
            // Accelerometer against the position's control points: Rᵀ B̈ᵢ.
            for (row in 0 until 3) for (c in 0 until 3) chain[3 + row][6 * i + 3 + c] = rr[3 * c + row] * ev.second[i] / accelSigma
        }
        for (c in 0 until 3) {
            global[c][SplineCalibration.GYRO_BIAS + c] = 1 / gyroSigma
            global[3 + c][SplineCalibration.ACCEL_BIAS + c] = 1 / accelSigma
        }
        val (b1, b2) = state.downBasis()
        val d1 = transformTransposed(rr, b1 * SplineCalibration.GRAVITY)
        val d2 = transformTransposed(rr, b2 * SplineCalibration.GRAVITY)
        for (c in 0 until 3) {
            global[3 + c][SplineCalibration.GRAVITY_DIR] = -d1[c] / accelSigma
            global[3 + c][SplineCalibration.GRAVITY_DIR + 1] = -d2[c] / accelSigma
        }
        partial.system.add(6 * s, chain, global, r6, 1.0)
        for (c in 0 until 3) {
            partial.gyroSq += (r6[c] * gyroSigma).let { it * it }
            partial.accelSq += (r6[3 + c] * accelSigma).let { it * it }
            partial.cost += r6[c] * r6[c] + r6[3 + c] * r6[3 + c]
        }
        partial.imuCount++
        partial.residuals += 6
    }

    /** Huber: the weight of a residual of whitened size [r], and its cost. */
    private fun huber(r: Double): Pair<Double, Double> {
        val t = settings.huber
        return if (r <= t) 1.0 to r * r else t / r to 2 * t * r - t * t
    }

    /**
     * The corners of one frame: each must appear where the camera, at the time its row was read
     * out, sees the board's corner. The camera's motion over the readout is taken as steady.
     */
    private fun cornerTerms(state: State, fs: FrameState, frame: CornerFrame, partial: Partial) {
        val system = partial.system
        val sigma = settings.cornerSigmaPx
        val ric = state.imuFromCamera
        val ricT = transpose(ric)
        val chain = Array(2) { DoubleArray(local) }
        val global = Array(2) { DoubleArray(SplineCalibration.GLOBALS) }
        val r2 = DoubleArray(2)
        val proj = DoubleArray(2)
        val jp = DoubleArray(6)
        var cost = 0.0
        var sq = 0.0
        var count = 0
        for (j in frame.u.indices) {
            val delta = frame.delta[j]
            val e = rotation(fs.rate * delta)
            val ri = multiply(fs.rotation, e)
            val riT = transpose(ri)
            val pi = fs.position + fs.velocity * delta
            val board = doubleArrayOf(frame.boardX[j] * state.square, frame.boardY[j] * state.square, 0.0)
            val y = transform(riT, board - pi)
            val xc = transform(ricT, y - state.cameraInImu)
            if (!lens.project(xc[0], xc[1], xc[2], proj)) continue
            r2[0] = (proj[0] - frame.u[j]) / sigma
            r2[1] = (proj[1] - frame.v[j]) / sigma
            val (weight, c) = huber(sqrt(r2[0] * r2[0] + r2[1] * r2[1]))
            cost += c
            sq += (r2[0] * r2[0] + r2[1] * r2[1]) * sigma * sigma
            count++
            lens.jacobian(xc, jp)
            // d x_c / d (state perturbation e: ε_R, ε_p, ε_ω, ε_v), 3 × 12.
            val ricTY = multiply(ricT, skew(y))
            val dR = multiply(ricTY, transpose(e))
            val dP = multiply(ricT, riT) * -1.0
            val de = Array(3) { DoubleArray(12) }
            for (row in 0 until 3) for (col in 0 until 3) {
                de[row][col] = dR[3 * row + col]
                de[row][3 + col] = dP[3 * row + col]
                de[row][6 + col] = ricTY[3 * row + col] * delta
                de[row][9 + col] = dP[3 * row + col] * delta
            }
            // Pixel Jacobian with respect to e (2 × 12), then the chain and the time offset.
            val je = Array(2) { row -> DoubleArray(12) { col -> (0 until 3).sumOf { jp[3 * row + it] * de[it][col] } / sigma } }
            for (row in 0 until 2) {
                val out = chain[row]
                for (col in 0 until local) out[col] = (0 until 12).sumOf { je[row][it] * fs.jacobian[it][col] }
                global[row].fill(0.0)
                global[row][SplineCalibration.OFFSET] = (0 until 12).sumOf { je[row][it] * fs.timeDerivative[it] }
            }
            val sx = skew(xc)
            val boardDir = transform(multiply(ricT, riT), doubleArrayOf(frame.boardX[j], frame.boardY[j], 0.0))
            for (row in 0 until 2) {
                for (col in 0 until 3) {
                    global[row][SplineCalibration.ROT + col] = (0 until 3).sumOf { jp[3 * row + it] * sx[3 * it + col] } / sigma
                    global[row][SplineCalibration.TRANS + col] = -(0 until 3).sumOf { jp[3 * row + it] * ricT[3 * it + col] } / sigma
                }
                global[row][SplineCalibration.SQUARE] = (0 until 3).sumOf { jp[3 * row + it] * boardDir[it] } / sigma
            }
            system.add(6 * fs.segment, chain, global, r2, weight)
        }
        partial.cost += cost
        partial.cornerSq += sq
        partial.cornerCount += count
        partial.residuals += 2 * count
    }

    /** A pose of the camera as a measurement; returns its cost. */
    private fun poseTerm(state: State, fs: FrameState, frame: PoseFrame, system: BandedSystem): Double {
        val ric = state.imuFromCamera
        val ricT = transpose(ric)
        val rwc = multiply(fs.rotation, ric)
        val pwc = fs.position + transform(fs.rotation, state.cameraInImu)
        val s = state.square
        val rr = logRotation(multiply(transpose(frame.rotation), rwc))
        val rp = pwc * (1 / s) - frame.position
        val sr = settings.poseSigmaRad
        val sp = settings.poseSigmaSquares
        val r = DoubleArray(6) { if (it < 3) rr[it] / sr else rp[it - 3] / sp }
        val (weight, cost) = huber(norm(r))
        val de = Array(6) { DoubleArray(12) }
        val dPR = multiply(fs.rotation, skew(state.cameraInImu)) * (-1.0 / s)
        for (row in 0 until 3) for (col in 0 until 3) {
            de[row][col] = ricT[3 * row + col] / sr
            de[3 + row][col] = dPR[3 * row + col] / sp
            de[3 + row][3 + col] = (if (row == col) 1.0 / s else 0.0) / sp
        }
        val chain = Array(6) { row -> DoubleArray(local) { col -> (0 until 12).sumOf { de[row][it] * fs.jacobian[it][col] } } }
        val global = Array(6) { DoubleArray(SplineCalibration.GLOBALS) }
        for (row in 0 until 6) global[row][SplineCalibration.OFFSET] = (0 until 12).sumOf { de[row][it] * fs.timeDerivative[it] }
        for (row in 0 until 3) {
            global[row][SplineCalibration.ROT + row] = 1 / sr
            for (col in 0 until 3) global[3 + row][SplineCalibration.TRANS + col] = fs.rotation[3 * row + col] / (s * sp)
            global[3 + row][SplineCalibration.SQUARE] = -pwc[row] / (s * s * sp)
        }
        system.add(6 * fs.segment, chain, global, r, weight)
        return cost
    }

    /**
     * The trajectory to start from: the gyroscope's rotation, turned to agree with the frames'
     * rotations nearby (robustly, so that a flipped frame doesn't matter), and positions from the
     * frames. Gravity from the accelerometer's mean.
     */
    private fun initialState(): State? {
        val ric = input.imuFromCamera
        val offset = input.timeOffsetS
        val times = poseFrames.map { it.time + offset }
        val imuRotations = poseFrames.map { multiply(it.rotation, transpose(ric)) }
        val imuPositions = poseFrames.mapIndexed { i, f -> f.position * input.squareM - transform(imuRotations[i], input.cameraInImu) }
        val pad = 0.1
        val begin = maxOf(imuTimes.first(), times.first() - pad)
        val end = minOf(imuTimes.last(), times.last() + pad)
        if (end - begin < 2.0) return null
        val segments = ceil((end - begin) / settings.knotSpacingS).toInt()
        val basis = UniformBasis(k)
        val count = segments + k - 1

        val gyro = GyroIntegral(imuTimes, input.samples, input.gyroBias)
        val rotations = Array(count) { IDENTITY }
        val positions = Array(count) { DoubleArray(3) }
        val traj = Trajectory(begin, settings.knotSpacingS, basis, rotations, positions)
        for (m in 0 until count) {
            val tc = traj.centre(m).coerceIn(imuTimes.first(), imuTimes.last())
            var near = times.indices.filter { abs(times[it] - tc) < 0.5 }
            if (near.size < 3) near = times.indices.sortedBy { abs(times[it] - tc) }.take(3)
            val alignments = near.map { multiply(imuRotations[it], transpose(gyro.at(times[it]))) }
            rotations[m] = multiply(averageRotation(alignments), gyro.at(tc))
            var close = times.indices.filter { abs(times[it] - tc) < 0.15 }
            if (close.isEmpty()) close = listOf(times.indices.minBy { abs(times[it] - tc) })
            positions[m] = DoubleArray(3) { c -> close.map { imuPositions[it][c] }.sorted()[close.size / 2] }
        }
        val ev = TrajectoryEvaluator(traj)
        val sum = DoubleArray(3)
        for (b in imuBlocks) {
            val motion = ev.motion(b.time) ?: continue
            val f = transform(motion.rotation, b.acceleration)
            for (c in 0 until 3) sum[c] -= f[c]
        }
        if (norm(sum) < 1e-9) return null
        return State(traj, ric, input.cameraInImu.copyOf(), offset, input.gyroBias.copyOf(), DoubleArray(3), sum * (1 / norm(sum)), input.squareM)
    }

    /**
     * The average of rotations that mostly agree: the one closest to the others, then the mean
     * of those within 5° of it.
     */
    private fun averageRotation(rs: List<Matrix>): Matrix {
        if (rs.size == 1) return rs[0]
        val medoid = rs.minBy { a -> rs.sumOf { b -> norm(logRotation(multiply(transpose(a), b))) } }
        val inliers = rs.filter { norm(logRotation(multiply(transpose(medoid), it))) < Math.toRadians(5.0) }
        val sum = DoubleArray(9)
        for (r in inliers) for (i in 0 until 9) sum[i] += r[i]
        return nearestRotation(sum) ?: medoid
    }
}

/** The gyroscope's rates, less a bias, summed up into a rotation since the first sample. */
private class GyroIntegral(private val times: DoubleArray, samples: List<ImuSample>, bias: Vector) {
    private val rates = Array(samples.size) { doubleArrayOf(samples[it].gx - bias[0], samples[it].gy - bias[1], samples[it].gz - bias[2]) }
    private val turned = Array(samples.size) { IDENTITY }.also {
        for (i in 1 until it.size) it[i] = multiply(it[i - 1], rotation((rates[i - 1] + rates[i]) * ((times[i] - times[i - 1]) / 2)))
    }

    fun at(t: Double): Matrix {
        var low = 0
        var high = times.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (times[mid] <= t) low = mid else high = mid - 1
        }
        return multiply(turned[low], rotation(rates[low] * (t - times[low])))
    }
}

/** The matrix of the cross product with [v]: skew(v) x = v × x. */
internal fun skew(v: Vector): Matrix = doubleArrayOf(0.0, -v[2], v[1], v[2], 0.0, -v[0], -v[1], v[0], 0.0)
