package ch.vamr.calibration

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The camera–IMU fit as the JzHuai0108/kalibr fork's `kalibr_calibrate_imu_camera` makes it
 * (commit 1a848d3), for checking the faster [SplineCalibration] against: what the fork models,
 * and how it starts, as closely as this code can follow it. Speed was no concern.
 *
 * Written from reading the fork's Python and C++ and from the papers (Furgale et al. 2013;
 * Huai et al. 2022; Oth et al. 2013 for the rolling-shutter error weighting); no code was taken
 * from it. As the fork does:
 *
 * - the IMU's pose as one B-spline of order 6, 100 knots/s, over translation and rotation vector
 *   (R = exp(φ)), started by a least-squares fit to the frames' PnP poses with a small penalty
 *   on the second derivative (λ = 1e-4), 2 × 30 ms of padding at each end;
 * - gyroscope and accelerometer biases as B-splines of order 4, 50 knots/s, held by their random
 *   walks: ∫ ‖ḃ‖² dt / σ_rw²;
 * - every IMU sample, each its own error term, weighted by the noise density × √rate;
 * - every corner (after Kalibr's per-frame outlier filter) at its own time,
 *   t = stamp + offset + (row − rows/2) · line delay, the stamp being the middle row's time, with
 *   the line delay estimated, and its error weighted by Oth et al.'s adaptive covariance: the
 *   row's noise moves the time, and with it the projection;
 * - gravity of fixed length (9.81), in the board's frame;
 * - no robust kernels;
 * - time-offset prior by cross-correlating the gyroscope's rate with the camera spline's, the
 *   rotation prior and gyroscope bias by fitting the rates, gravity from the mean specific force,
 *   the translation starting at zero;
 * - Levenberg–Marquardt with Nielsen's damping from λ = 10, stopping after 30 iterations or when
 *   the step is below 1e-5 or the cost changes by less than 1e-2.
 *
 * What differs is listed in the report "Kalibr on the phone".
 */
internal class KalibrFit(private val input: SplineCalibration.Input, private val settings: SplineCalibration.Settings) {
    private val startNs = input.samples.first().timeNs
    private fun seconds(ns: Long) = (ns - startNs) / 1e9

    private val imuTimes = DoubleArray(input.samples.size) { seconds(input.samples[it].timeNs) }
    private val rates = Array(input.samples.size) { doubleArrayOf(input.samples[it].gx, input.samples[it].gy, input.samples[it].gz) }
    private val accels = Array(input.samples.size) { doubleArrayOf(input.samples[it].ax, input.samples[it].ay, input.samples[it].az) }
    private val imuRate = (imuTimes.size - 1) / (imuTimes.last() - imuTimes.first())
    private val gyroSigma = settings.gyroNoiseDensity * sqrt(imuRate)
    private val accelSigma = settings.accelNoiseDensity * sqrt(imuRate)

    private val rows = input.rows
    private val nominalLineDelay = if (rows > 0) input.readoutS / rows else 0.0
    private val rollingShutter = nominalLineDelay > 0
    private val intrinsics0 = input.camera.intrinsics ?: error("intrinsics needed")

    private val distortionModel = input.camera.distortion?.model ?: ch.vamr.dataset.RecordingInfo.Distortion.Model.RADTAN
    private val distortionCount = if (distortionModel == ch.vamr.dataset.RecordingInfo.Distortion.Model.EQUIDISTANT) 4 else 5

    /** Distortion only: projects to normalised distorted coordinates, with [coefficients]. */
    private fun unitLens(coefficients: DoubleArray) =
        Lens(listOf(1.0, 1.0, 0.0, 0.0), ch.vamr.dataset.RecordingInfo.Distortion(distortionModel, coefficients.take(distortionCount)))
    private val pixelLens = Lens(intrinsics0, input.camera.distortion)

    /** A frame: its stamp (seconds, the middle row's time, as the fork takes it), its corners, its PnP pose. */
    private class Frame(val stamp: Double, val bx: DoubleArray, val by: DoubleArray, val u: DoubleArray, val v: DoubleArray, val pose: CameraPose)

    private val frames: List<Frame> = input.frames.mapNotNull { f ->
        val view = f.view ?: return@mapNotNull null
        val pose = f.pose ?: PlanarPose.estimate(view, f.timeNs, pixelLens) ?: return@mapNotNull null
        var keep = (0 until view.size).toList()
        if (settings.filterCorners) {
            val errors = keep.map { i -> reprojectionError(view, i, pose) }
            val mean = errors.average()
            val std = sqrt(errors.sumOf { (it - mean) * (it - mean) } / errors.size)
            keep = keep.filter { i -> !(errors[i] > mean + 2 * std && errors[i] > 0.2) }
        }
        if (keep.size < 4) return@mapNotNull null
        Frame(
            seconds(f.timeNs) + rows / 2.0 * nominalLineDelay,
            DoubleArray(keep.size) { Board.x(view.ids[keep[it]]) * input.squareM },
            DoubleArray(keep.size) { Board.y(view.ids[keep[it]]) * input.squareM },
            DoubleArray(keep.size) { view.points[2 * keep[it]].toDouble() },
            DoubleArray(keep.size) { view.points[2 * keep[it] + 1].toDouble() },
            pose,
        )
    }.sortedBy { it.stamp }

    private fun reprojectionError(view: View, i: Int, pose: CameraPose): Double {
        val board = doubleArrayOf(Board.x(view.ids[i]).toDouble(), Board.y(view.ids[i]).toDouble(), 0.0)
        val p = transformTransposed(pose.rotation, board - pose.position)
        val out = DoubleArray(2)
        if (!pixelLens.project(p[0], p[1], p[2], out)) return Double.MAX_VALUE
        return kotlin.math.hypot(out[0] - view.points[2 * i], out[1] - view.points[2 * i + 1])
    }

    /** A B-spline in R^dim on uniform knots: valid on [start, start + segments · spacing]. */
    private class Curve(val order: Int, val dim: Int, val start: Double, val spacing: Double, val segments: Int) {
        val basis = UniformBasis(order)
        val controls = Array(segments + order - 1) { DoubleArray(dim) }
        val end get() = start + segments * spacing

        fun segment(t: Double): Int = if (t < start || t > end) -1 else ((t - start) / spacing).toInt().coerceIn(0, segments - 1)

        /** Basis values of derivative [d] (per second^d) at [t] in [segment]. */
        fun basis(t: Double, segment: Int, d: Int): DoubleArray {
            val out = DoubleArray(order)
            basis.values((t - start) / spacing - segment, d, out, false)
            val scale = spacing.pow(d)
            for (i in out.indices) out[i] /= scale
            return out
        }

        fun eval(t: Double, d: Int): DoubleArray {
            val s = segment(t).takeIf { it >= 0 } ?: return DoubleArray(dim)
            val b = basis(t, s, d)
            return DoubleArray(dim) { c -> (0 until order).sumOf { b[it] * controls[s + it][c] } }
        }

        /** The time around which control point [m] counts most. */
        fun centre(m: Int): Double = start + (m - (order - 2) / 2.0) * spacing

        fun copy() = Curve(order, dim, start, spacing, segments).also { c -> for (i in controls.indices) controls[i].copyInto(c.controls[i]) }

        /**
         * ∫ B⁽ᵈ⁾ᵢ B⁽ᵈ⁾ⱼ dt over one segment (order × order), by 5-point Gauss–Legendre, exact for these
         * polynomials.
         */
        fun segmentIntegral(d: Int): Array<DoubleArray> {
            val q = Array(order) { DoubleArray(order) }
            val b = DoubleArray(order)
            for (g in GAUSS.indices) {
                basis.values(GAUSS[g], d, b, false)
                for (i in 0 until order) for (j in 0 until order) q[i][j] += GAUSS_WEIGHTS[g] * b[i] * b[j]
            }
            val scale = spacing.pow(1 - 2 * d)
            for (row in q) for (j in row.indices) row[j] *= scale
            return q
        }

        companion object {
            private val X = doubleArrayOf(0.0, -0.5384693101056831, 0.5384693101056831, -0.9061798459386640, 0.9061798459386640)
            private val W = doubleArrayOf(0.5688888888888889, 0.4786286704993665, 0.4786286704993665, 0.2369268850561891, 0.2369268850561891)
            val GAUSS = DoubleArray(5) { 0.5 + 0.5 * X[it] }
            val GAUSS_WEIGHTS = DoubleArray(5) { 0.5 * W[it] }
        }
    }

    /**
     * Fits a pose curve (translation, rotation vector) to poses at [times] as the fork's
     * initPoseSplineSparse: [segments] from the first to the last time, least squares plus
     * 1e-4 ∫ ‖c̈‖² dt, the rotation vectors first unwrapped to stay continuous.
     */
    private fun fitPoses(times: DoubleArray, rotations: List<Matrix>, positions: List<Vector>, knotsPerSecond: Int): Curve? {
        val seconds = times.last() - times.first()
        val segments = (seconds * knotsPerSecond).roundToInt().coerceAtLeast(1)
        val curve = Curve(settings.poseOrder, 6, times.first(), seconds / segments, segments)
        val values = ArrayList<DoubleArray>()
        var previous: Vector? = null
        for (i in times.indices) {
            var r = logRotation(rotations[i])
            previous?.let { prev ->
                val angle = norm(r)
                if (angle > 1e-9) {
                    val axis = r * (1 / angle)
                    r = (-3..3).map { s -> axis * (angle + 2 * PI * s) }.minBy { norm(it - prev) }
                }
            }
            previous = r
            values += doubleArrayOf(*positions[i], *r)
        }
        val k = curve.order
        val n = 6 * curve.controls.size
        val system = BandedSystem(n, 6 * k - 1, 0)
        val none = Array(1) { DoubleArray(0) }
        for (i in times.indices) {
            val s = curve.segment(times[i]).takeIf { it >= 0 } ?: continue
            val b = curve.basis(times[i], s, 0)
            for (c in 0 until 6) {
                val row = DoubleArray(6 * k)
                for (j in 0 until k) row[6 * j + c] = b[j]
                system.add(6 * s, arrayOf(row), none, doubleArrayOf(-values[i][c]), 1.0)
            }
        }
        val q = curve.segmentIntegral(2)
        for (s in 0 until curve.segments) {
            val indices = IntArray(6 * k) { 6 * s + it }
            val qq = Array(6 * k) { a -> DoubleArray(6 * k) { c -> if (a % 6 == c % 6) 1e-4 * q[a / 6][c / 6] else 0.0 } }
            system.addQuadratic(indices, qq, DoubleArray(6 * k))
        }
        val x = system.solve(0.0)?.chain ?: return null
        for (m in curve.controls.indices) for (c in 0 until 6) curve.controls[m][c] = x[6 * m + c]
        return curve
    }

    /** Rotation, body rate, position and its derivatives of a pose curve at [t]; null outside. */
    private class PoseAt(val segment: Int, val phi: Vector, val phiDot: Vector, val rotation: Matrix, val rate: Vector, val position: Vector, val velocity: Vector, val acceleration: Vector, val b0: DoubleArray, val b1: DoubleArray, val b2: DoubleArray)

    private fun poseAt(curve: Curve, t: Double): PoseAt? {
        val s = curve.segment(t).takeIf { it >= 0 } ?: return null
        val b0 = curve.basis(t, s, 0)
        val b1 = curve.basis(t, s, 1)
        val b2 = curve.basis(t, s, 2)
        fun sum(b: DoubleArray, from: Int) = DoubleArray(3) { c -> (0 until curve.order).sumOf { b[it] * curve.controls[s + it][from + c] } }
        val phi = sum(b0, 3)
        val phiDot = sum(b1, 3)
        return PoseAt(s, phi, phiDot, rotation(phi), transform(rightJacobian(phi), phiDot), sum(b0, 0), sum(b1, 0), sum(b2, 0), b0, b1, b2)
    }

    /** ∂ω/∂φ for ω = Jr(φ) φ̇, by differences. */
    private fun rateByPhi(phi: Vector, phiDot: Vector): Matrix {
        val w = transform(rightJacobian(phi), phiDot)
        val h = 1e-7
        val m = DoubleArray(9)
        for (c in 0 until 3) {
            val p = phi.copyOf().also { it[c] += h }
            val wp = transform(rightJacobian(p), phiDot)
            for (r in 0 until 3) m[3 * r + c] = (wp[r] - w[r]) / h
        }
        return m
    }

    // Indices of the unknowns besides the splines'.
    private companion object {
        const val ROT = 0
        const val TRANS = 3
        const val OFFSET = 6
        const val LINE_DELAY = 7
        const val GRAVITY_DIR = 8
        const val ACCEL_DELAY = 10
        const val ACCEL_SCALE = 11
        const val INTRINSICS = 17
        const val DISTORTION = 21
        const val BOW = 26
        const val GLOBALS = 27

        const val DISTORTION_STEP = 1e-6
        const val MAX_ACCEL_DELAY = 0.03

        /** The board's centre, in squares from its corner (the corner ids' origin, see [Board]). */
        const val BOARD_CENTRE_X = Board.SQUARES_X / 2.0
        const val BOARD_CENTRE_Y = Board.SQUARES_Y / 2.0

        /** The lower-triangular entries (row, column) of the accelerometer's scale matrix, in order. */
        val SCALE_ENTRIES = arrayOf(0 to 0, 1 to 0, 1 to 1, 2 to 0, 2 to 1, 2 to 2)
    }

    private class State(
        val pose: Curve,
        /** Per control point: gyroscope bias (3) and accelerometer bias (3). */
        val bias: Curve,
        val imuFromCamera: Matrix,
        val cameraInImu: Vector,
        val offset: Double,
        val lineDelay: Double,
        val down: Vector,
        val accelDelay: Double,
        /** Accelerometer scale: I + lower-triangular, row by row. */
        val accelScale: Matrix,
        val intrinsics: DoubleArray,
        /** Distortion coefficients (radtan k1, k2, p1, p2, k3, or equidistant k1..k4 and a 0). */
        val distortion: DoubleArray,
        /** The board's bow: its height above its plane is bow · (distance from its centre)², in 1/m. */
        val bow: Double,
    ) {
        fun downBasis(): Pair<Vector, Vector> {
            val axis = if (abs(down[0]) < 0.6) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 1.0, 0.0)
            val b1 = cross(down, axis).let { it * (1 / norm(it)) }
            return b1 to cross(down, b1)
        }
    }

    /** Where each control point's unknowns start in the chain: pose and bias control points in order of time. */
    private lateinit var poseIndex: IntArray
    private lateinit var biasIndex: IntArray
    private var width = 0

    private fun layout(pose: Curve, bias: Curve) {
        val blocks = (pose.controls.indices.map { Triple(pose.centre(it), 0, it) } + bias.controls.indices.map { Triple(bias.centre(it), 1, it) })
            .sortedWith(compareBy({ it.first }, { it.second }))
        poseIndex = IntArray(pose.controls.size)
        biasIndex = IntArray(bias.controls.size)
        blocks.forEachIndexed { i, (_, kind, m) -> if (kind == 0) poseIndex[m] = 6 * i else biasIndex[m] = 6 * i }
        var w = 0
        var t = pose.start
        while (t <= pose.end) {
            val bs = bias.segment(t)
            // With an accelerometer delay, a sample also touches the pose a little earlier or later.
            val reach = if (settings.estimateAccelDelay) MAX_ACCEL_DELAY else 0.0
            val ps = listOf(pose.segment(t), pose.segment(t - reach), pose.segment(t + reach)).filter { it >= 0 }
            if (ps.isNotEmpty() && bs >= 0) {
                val all = ps.flatMap { s -> (0 until pose.order).map { poseIndex[s + it] } } + (0 until bias.order).map { biasIndex[bs + it] }
                w = max(w, all.max() + 5 - all.min())
            }
            t += 0.0005
        }
        for (s in 0 until bias.segments) w = max(w, biasIndex[s + bias.order - 1] + 5 - biasIndex[s])
        width = w
    }

    fun run(): SplineCalibration.Result? {
        val begin = System.nanoTime()
        if (frames.size < 20 || imuTimes.size < 100) return null
        val camTimes = DoubleArray(frames.size) { frames[it].stamp }
        val camRotations = frames.map { it.pose.rotation }
        val camPositions = frames.map { it.pose.position * input.squareM }

        // 1. Time-offset prior: cross-correlate the rates' norms (the fork: findTimeshiftCameraImuPrior).
        val cameraCurve = fitPoses(camTimes, camRotations, camPositions, settings.poseKnotsPerSecond) ?: return null
        val shift = if (settings.estimateTimeOffset) timeShiftPrior(cameraCurve) else input.timeOffsetS

        // 2. Rotation prior, gyroscope bias, gravity (findOrientationPriorCameraToImu), on the spline shifted by it.
        val shifted = DoubleArray(camTimes.size) { camTimes[it] + shift }
        val cameraCurve2 = fitPoses(shifted, camRotations, camPositions, settings.poseKnotsPerSecond) ?: return null
        val (imuFromCamera, gyroBias) = orientationPrior(cameraCurve2)
        val down = gravityPrior(cameraCurve2, imuFromCamera) ?: return null

        // 3. The IMU's pose spline, padded, and the bias splines over it.
        val pad = 2 * settings.timeOffsetPaddingS
        val padded = doubleArrayOf(shifted.first() - pad, *shifted, shifted.last() + pad)
        val imuRotations = camRotations.map { multiply(it, transpose(imuFromCamera)) }
        val pose = fitPoses(padded, listOf(imuRotations.first()) + imuRotations + listOf(imuRotations.last()), listOf(camPositions.first()) + camPositions + listOf(camPositions.last()), settings.poseKnotsPerSecond)
            ?: return null
        val biasSegments = ((pose.end - pose.start) * settings.biasKnotsPerSecond).roundToInt().coerceAtLeast(1)
        val bias = Curve(settings.biasOrder, 6, pose.start, (pose.end - pose.start) / biasSegments, biasSegments)
        for (c in bias.controls) gyroBias.copyInto(c, 0)
        layout(pose, bias)

        var state = State(
            pose, bias, imuFromCamera, DoubleArray(3), shift, nominalLineDelay, down, 0.0,
            doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0), intrinsics0.toDoubleArray(),
            DoubleArray(5).also { d -> input.camera.distortion?.values?.forEachIndexed { i, v -> d[i] = v } }, 0.0,
        )
        val active = BooleanArray(GLOBALS).also {
            for (i in 0 until 6) it[ROT + i] = true
            it[OFFSET] = settings.estimateTimeOffset
            it[LINE_DELAY] = rollingShutter && settings.estimateLineDelay
            it[GRAVITY_DIR] = true
            it[GRAVITY_DIR + 1] = true
            it[ACCEL_DELAY] = settings.estimateAccelDelay
            for (i in 0 until 6) it[ACCEL_SCALE + i] = settings.estimateAccelScale
            for (i in 0 until 4) it[INTRINSICS + i] = settings.estimateIntrinsics
            for (i in 0 until distortionCount) it[DISTORTION + i] = settings.estimateDistortion
            it[BOW] = settings.estimateBoardBow
        }

        // 4. Levenberg–Marquardt as aslam_backend's Optimizer2 with its LM trust region policy.
        var current = linearise(state, active) ?: return null
        var lambda = 10.0
        var mu = 2.0
        var iterations = 0
        var deltaX = Double.MAX_VALUE
        var deltaJ = Double.MAX_VALUE
        while (iterations < settings.maxIterations && deltaX > 1e-5 && abs(deltaJ) > 1e-2) {
            iterations++
            val step = current.system.solve(lambda, absolute = true)
            if (step == null) {
                mu *= 2
                lambda *= mu
                continue
            }
            deltaX = sqrt(step.chain.sumOf { it * it } + step.extra.sumOf { it * it })
            val candidate = updated(state, step.chain, step.extra)
            val next = linearise(candidate, active)
            deltaJ = if (next == null) -1.0 else current.cost - next.cost
            if (next == null || deltaJ < 0) {
                mu *= 2
                lambda *= mu
            } else {
                val predicted = step.chain.indices.sumOf { step.chain[it] * (lambda * step.chain[it] + current.system.b[it]) } +
                    step.extra.indices.sumOf { step.extra[it] * (lambda * step.extra[it] + current.system.bExtra[it]) }
                val rho = if (predicted > 0) deltaJ / predicted else 0.0
                lambda *= max(1.0 / 3, 1 - (2 * rho - 1).pow(3))
                mu = 2.0
                state = candidate
                current = next
            }
        }

        val solution = current.system.solve(0.0, covariance = true) ?: return null
        val cov = solution.extraCovariance!!
        val unknowns = current.system.n + active.count { it }
        val scale = max(1.0, current.cost / max(1, current.residuals - unknowns))
        fun std(i: Int) = if (active[i]) sqrt(max(0.0, cov[i][i] * scale)) else 0.0
        val r = state.imuFromCamera
        val p = state.cameraInImu
        val translationStd = DoubleArray(3) { std(TRANS + it) }
        val gb = DoubleArray(3) { c -> state.bias.controls.map { it[c] }.average() }
        val ab = DoubleArray(3) { c -> state.bias.controls.map { it[3 + c] }.average() }
        val extras = linkedMapOf("line_delay_s" to state.lineDelay, "line_delay_std_s" to std(LINE_DELAY), "time_offset_prior_s" to shift)
        if (settings.estimateAccelDelay) {
            extras["accel_delay_s"] = state.accelDelay
            extras["accel_delay_std_s"] = std(ACCEL_DELAY)
        }
        if (settings.estimateAccelScale) for ((i, e) in SCALE_ENTRIES.withIndex()) extras["accel_M${e.first}${e.second}"] = state.accelScale[3 * e.first + e.second]
        if (settings.estimateIntrinsics) for ((i, name) in listOf("fx", "fy", "cx", "cy").withIndex()) extras[name] = state.intrinsics[i]
        if (settings.estimateDistortion) for (i in 0 until distortionCount) extras["distortion_$i"] = state.distortion[i]
        if (settings.estimateBoardBow) {
            extras["board_bow_per_m"] = state.bow
            // The bow's height at the board's outermost corner, in metres.
            extras["board_bow_at_corner_m"] = state.bow * (1.5 * 1.5 + 2.5 * 2.5) * input.squareM * input.squareM
        }
        return SplineCalibration.Result(
            tImuCamera = List(3) { row -> List(3) { r[3 * row + it] } + p[row] } + listOf(listOf(0.0, 0.0, 0.0, 1.0)),
            // The stamps were the middle row's; as the fast fit, the offset is to the first row's time plus rows/2 · nominal line delay.
            timeOffsetS = state.offset,
            rotationStdDeg = DoubleArray(3) { Math.toDegrees(std(ROT + it)) },
            translationStdM = translationStd,
            timeOffsetStdS = std(OFFSET),
            translationObservable = translationStd.all { it < 0.01 },
            squareM = input.squareM,
            squareStdM = 0.0,
            gyroBias = gb,
            accelBias = ab,
            gravity = state.down * settings.gravityMagnitude,
            reprojectionRmsPx = current.cornerRms,
            gyroRms = current.gyroRms,
            accelRms = current.accelRms,
            frames = frames.size,
            corners = frames.sumOf { it.u.size },
            iterations = iterations,
            seconds = (System.nanoTime() - begin) / 1e9,
            extras = extras,
        )
    }

    /** The fork's prior: the shift maximising the correlation of the two rates' norms, on the IMU's samples. */
    private fun timeShiftPrior(camera: Curve): Double {
        val inside = imuTimes.indices.filter { imuTimes[it] > camera.start && imuTimes[it] < camera.end }
        val predicted = inside.map { i -> poseAt(camera, imuTimes[i])?.let { norm(it.rate) } ?: 0.0 }
        val measured = inside.map { norm(rates[it]) }
        val n = inside.size
        // np.correlate(predicted, measured, "full") over lags within ±1 s (the fork takes all lags).
        val dt = (imuTimes.last() - imuTimes.first()) / (imuTimes.size - 1)
        val maxLag = minOf(n - 1, (1.0 / dt).toInt())
        var best = 0
        var bestValue = -Double.MAX_VALUE
        for (lag in -maxLag..maxLag) {
            var sum = 0.0
            for (j in 0 until n) {
                val i = j + lag
                if (i in 0 until n) sum += predicted[i] * measured[j]
            }
            if (sum > bestValue) {
                bestValue = sum
                best = lag
            }
        }
        return -best * dt
    }

    /**
     * The fork's rotation prior: R_i_c and a constant gyroscope bias such that R_i_c ω_camera + b
     * is the gyroscope's rate, by Gauss–Newton from the identity. If that ends worse than the
     * closed-form rotation (it can, from the identity, for a camera turned half round), that one.
     */
    private fun orientationPrior(camera: Curve): Pair<Matrix, Vector> {
        val pairs = imuTimes.indices.filter { imuTimes[it] > camera.start && imuTimes[it] < camera.end }.mapNotNull { i ->
            poseAt(camera, imuTimes[i])?.let { it.rate to rates[i] }
        }
        fun cost(r: Matrix, b: Vector) = pairs.sumOf { (wc, wi) -> norm(transform(r, wc) + b - wi).let { it * it } }
        fun refine(start: Matrix): Pair<Matrix, Vector> {
            var r = start
            var b = DoubleArray(3)
            repeat(50) {
                val h = Array(6) { DoubleArray(6) }
                val g = DoubleArray(6)
                for ((wc, wi) in pairs) {
                    val rw = transform(r, wc)
                    val e = rw + b - wi
                    // ∂(R exp(δ) ω)/∂δ = −R [ω]×.
                    val jr = multiply(r, skew(wc)) * -1.0
                    val j = Array(3) { row -> DoubleArray(6) { c -> if (c < 3) jr[3 * row + c] else if (c - 3 == row) 1.0 else 0.0 } }
                    for (a in 0 until 6) {
                        for (row in 0 until 3) g[a] -= j[row][a] * e[row]
                        for (c in 0 until 6) for (row in 0 until 3) h[a][c] += j[row][a] * j[row][c]
                    }
                }
                val d = solve(h, g) ?: return r to b
                r = multiply(r, rotation(d.sliceArray(0..2)))
                b = b + d.sliceArray(3..5)
                if (norm(d) < 1e-10) return r to b
            }
            return r to b
        }
        val fromIdentity = refine(IDENTITY)
        val m = DoubleArray(9)
        val meanC = pairs.fold(DoubleArray(3)) { s, p -> s + p.first } * (1.0 / pairs.size)
        val meanI = pairs.fold(DoubleArray(3)) { s, p -> s + p.second } * (1.0 / pairs.size)
        for ((wc, wi) in pairs) for (a in 0 until 9) m[a] += (wi[a / 3] - meanI[a / 3]) * (wc[a % 3] - meanC[a % 3])
        val closed = nearestRotation(m)?.let { refine(it) }
        return if (closed != null && cost(closed.first, closed.second) < cost(fromIdentity.first, fromIdentity.second) - 1e-9) closed else fromIdentity
    }

    /** The fork's gravity prior: the mean of the specific force turned into the board's frame, of fixed length. */
    private fun gravityPrior(camera: Curve, imuFromCamera: Matrix): Vector? {
        val sum = DoubleArray(3)
        for (i in imuTimes.indices) {
            if (imuTimes[i] <= camera.start || imuTimes[i] >= camera.end) continue
            val pose = poseAt(camera, imuTimes[i]) ?: continue
            val g = transform(multiply(pose.rotation, transpose(imuFromCamera)), accels[i] * -1.0)
            for (c in 0 until 3) sum[c] += g[c]
        }
        return if (norm(sum) < 1e-9) null else sum * (1 / norm(sum))
    }

    private fun updated(state: State, chain: DoubleArray, g: DoubleArray): State {
        val pose = state.pose.copy()
        val bias = state.bias.copy()
        for (m in pose.controls.indices) for (c in 0 until 6) pose.controls[m][c] += chain[poseIndex[m] + c]
        for (m in bias.controls.indices) for (c in 0 until 6) bias.controls[m][c] += chain[biasIndex[m] + c]
        val (b1, b2) = state.downBasis()
        val d = state.down + b1 * g[GRAVITY_DIR] + b2 * g[GRAVITY_DIR + 1]
        val scale = state.accelScale.copyOf()
        for ((i, e) in SCALE_ENTRIES.withIndex()) scale[3 * e.first + e.second] += g[ACCEL_SCALE + i]
        return State(
            pose, bias,
            multiply(state.imuFromCamera, rotation(g.sliceArray(ROT until ROT + 3))),
            state.cameraInImu + g.sliceArray(TRANS until TRANS + 3),
            state.offset + g[OFFSET],
            state.lineDelay + g[LINE_DELAY],
            d * (1 / norm(d)),
            (state.accelDelay + g[ACCEL_DELAY]).coerceIn(-MAX_ACCEL_DELAY, MAX_ACCEL_DELAY),
            scale,
            DoubleArray(4) { state.intrinsics[it] + g[INTRINSICS + it] },
            DoubleArray(5) { state.distortion[it] + g[DISTORTION + it] },
            state.bow + g[BOW],
        )
    }

    private class Linearisation(val system: BandedSystem, val cost: Double, val residuals: Int, val cornerRms: Double?, val gyroRms: Double, val accelRms: Double)

    private class Partial(val system: BandedSystem) {
        var cost = 0.0
        var residuals = 0
        var gyroSq = 0.0
        var accelSq = 0.0
        var imuCount = 0
        var cornerSq = 0.0
        var cornerCount = 0
    }

    private fun linearise(state: State, active: BooleanArray): Linearisation? {
        val n = 6 * (state.pose.controls.size + state.bias.controls.size)
        // Few shares: each holds a whole system, and the phone's memory is limited.
        val android = System.getProperty("java.vm.name")?.contains("Dalvik") == true
        val shares = maxOf(1, minOf(Runtime.getRuntime().availableProcessors(), if (android) 2 else 4))
        val partials = java.util.stream.IntStream.range(0, shares).parallel().mapToObj { share ->
            val partial = Partial(BandedSystem(n, width, GLOBALS))
            for (i in share until imuTimes.size step shares) imuTerm(state, i, partial)
            val lens = unitLens(state.distortion)
            val perturbed = if (settings.estimateDistortion) {
                List(distortionCount) { k -> unitLens(state.distortion.copyOf().also { it[k] += DISTORTION_STEP }) }
            } else {
                emptyList()
            }
            for (f in share until frames.size step shares) cornerTerms(state, frames[f], partial, lens, perturbed)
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
        if (total.imuCount < 50 || total.cornerCount < 50) return null
        total.cost += biasRandomWalk(state, total.system)
        total.system.fix(active)
        return Linearisation(
            total.system, total.cost, total.residuals,
            sqrt(total.cornerSq / total.cornerCount), sqrt(total.gyroSq / (3 * total.imuCount)), sqrt(total.accelSq / (3 * total.imuCount)),
        )
    }

    /** ∫ ‖ḃ‖² dt / σ² for both biases (the fork's BSplineEuclideanMotionError, order 1); returns its cost. */
    private fun biasRandomWalk(state: State, system: BandedSystem): Double {
        if (settings.gyroRandomWalk <= 0 || settings.accelRandomWalk <= 0) return 0.0
        val bias = state.bias
        val k = bias.order
        val q = bias.segmentIntegral(1)
        val wg = 1 / (settings.gyroRandomWalk * settings.gyroRandomWalk)
        val wa = 1 / (settings.accelRandomWalk * settings.accelRandomWalk)
        var cost = 0.0
        for (s in 0 until bias.segments) {
            val indices = IntArray(6 * k) { biasIndex[s + it / 6] + it % 6 }
            val qq = Array(6 * k) { a -> DoubleArray(6 * k) { c -> if (a % 6 == c % 6) q[a / 6][c / 6] * (if (a % 6 < 3) wg else wa) else 0.0 } }
            val x = DoubleArray(6 * k) { bias.controls[s + it / 6][it % 6] }
            cost += system.addQuadratic(indices, qq, x)
        }
        return cost
    }

    /** One IMU sample: gyroscope and accelerometer, as the fork's error terms (plus the optional accelerometer delay and scale). */
    private fun imuTerm(state: State, i: Int, partial: Partial) {
        val pose = state.pose
        val bias = state.bias
        val t = imuTimes[i]
        if (t <= pose.start || t >= pose.end) return
        val ta = t + state.accelDelay
        if (ta <= pose.start || ta >= pose.end) return
        val g = state.down * settings.gravityMagnitude
        val pg = poseAt(pose, t) ?: return
        val pa = if (state.accelDelay == 0.0) pg else poseAt(pose, ta) ?: return
        val bs = bias.segment(t).takeIf { it >= 0 } ?: return
        val bb = bias.basis(t, bs, 0)
        val bg = DoubleArray(3) { c -> (0 until bias.order).sumOf { bb[it] * bias.controls[bs + it][c] } }
        val ba = DoubleArray(3) { c -> (0 until bias.order).sumOf { bb[it] * bias.controls[bs + it][3 + c] } }
        val specific = transformTransposed(pa.rotation, pa.acceleration - g)
        val m = state.accelScale
        val predicted = transform(m, specific)
        val r = DoubleArray(6)
        for (c in 0 until 3) {
            r[c] = (pg.rate[c] + bg[c] - rates[i][c]) / gyroSigma
            r[3 + c] = (predicted[c] + ba[c] - accels[i][c]) / accelSigma
        }
        // Columns: the pose's control points at t, those at t + accelerometer delay (the same unless it is estimated), the bias's.
        val poseBlocks = ((0 until pose.order).map { pg.segment + it } + (0 until pose.order).map { pa.segment + it }).distinct().sorted()
        val blocks = poseBlocks.map { poseIndex[it] } + (0 until bias.order).map { biasIndex[bs + it] }
        val order = blocks.indices.sortedBy { blocks[it] }
        val indices = IntArray(6 * blocks.size) { blocks[order[it / 6]] + it % 6 }
        fun column(block: Int, c: Int) = 6 * order.indexOf(block) + c
        val chain = Array(6) { DoubleArray(indices.size) }
        val global = Array(6) { DoubleArray(GLOBALS) }
        // Gyroscope: ω = Jr(φ) φ̇.
        val jr = rightJacobian(pg.phi)
        val dw = rateByPhi(pg.phi, pg.phiDot)
        for (j in 0 until pose.order) {
            val col = poseBlocks.indexOf(pg.segment + j)
            for (row in 0 until 3) for (c in 0 until 3) {
                chain[row][column(col, 3 + c)] += (dw[3 * row + c] * pg.b0[j] + jr[3 * row + c] * pg.b1[j]) / gyroSigma
            }
        }
        // Accelerometer: M Rᵀ (p̈ − g); under R exp(θ), θ = Jr(φ) δφ: M [Rᵀ(p̈ − g)]× Jr(φ) δφ.
        val ja = multiply(m, multiply(skew(specific), rightJacobian(pa.phi)))
        val mrT = multiply(m, transpose(pa.rotation))
        for (j in 0 until pose.order) {
            val col = poseBlocks.indexOf(pa.segment + j)
            for (row in 0 until 3) for (c in 0 until 3) {
                chain[3 + row][column(col, 3 + c)] += ja[3 * row + c] * pa.b0[j] / accelSigma
                chain[3 + row][column(col, c)] += mrT[3 * row + c] * pa.b2[j] / accelSigma
            }
        }
        for (j in 0 until bias.order) {
            val col = poseBlocks.size + j
            for (c in 0 until 3) {
                chain[c][column(col, c)] += bb[j] / gyroSigma
                chain[3 + c][column(col, 3 + c)] += bb[j] / accelSigma
            }
        }
        val (b1, b2) = state.downBasis()
        val d1 = transform(mrT, b1 * settings.gravityMagnitude)
        val d2 = transform(mrT, b2 * settings.gravityMagnitude)
        for (c in 0 until 3) {
            global[3 + c][GRAVITY_DIR] = -d1[c] / accelSigma
            global[3 + c][GRAVITY_DIR + 1] = -d2[c] / accelSigma
        }
        if (settings.estimateAccelScale) {
            for ((k, e) in SCALE_ENTRIES.withIndex()) global[3 + e.first][ACCEL_SCALE + k] = specific[e.second] / accelSigma
        }
        if (settings.estimateAccelDelay) {
            val h = 1e-4
            val plus = poseAt(pose, ta + h)
            val minus = poseAt(pose, ta - h)
            if (plus != null && minus != null) {
                val sp = transform(m, transformTransposed(plus.rotation, plus.acceleration - g))
                val sm = transform(m, transformTransposed(minus.rotation, minus.acceleration - g))
                for (c in 0 until 3) global[3 + c][ACCEL_DELAY] = (sp[c] - sm[c]) / (2 * h) / accelSigma
            }
        }
        partial.system.addIndexed(indices, chain, global, r, 1.0)
        for (c in 0 until 3) {
            partial.gyroSq += (r[c] * gyroSigma).let { it * it }
            partial.accelSq += (r[3 + c] * accelSigma).let { it * it }
        }
        partial.cost += r.sumOf { it * it }
        partial.imuCount++
        partial.residuals += 6
    }

    /**
     * One frame's corners, each at t = stamp + offset + (row − rows/2) · line delay, with the
     * fork's rolling-shutter weighting: the corner's row is uncertain by σ, which moves its time
     * by σ · line delay, and so its projection by that times the image's motion. The covariance
     * becomes A σ² Aᵀ, A = [[1, jᵤ], [0, 1 + jᵥ]], j = ∂(pixel)/∂t · line delay; it is held fixed in
     * each linearisation, as the fork does.
     */
    private fun cornerTerms(state: State, frame: Frame, partial: Partial, distortion: Lens, perturbed: List<Lens>) {
        val sigma = settings.cornerSigmaPx
        val ric = state.imuFromCamera
        val ricT = transpose(ric)
        val (fx, fy, cx, cy) = state.intrinsics.toList()
        val nd = DoubleArray(2)
        val jd = DoubleArray(6)
        for (j in frame.u.indices) {
            val rowOffset = frame.v[j] - rows / 2.0
            val t = frame.stamp + state.offset + rowOffset * state.lineDelay
            val p = poseAt(state.pose, t) ?: continue
            val bx = frame.bx[j] - BOARD_CENTRE_X * input.squareM
            val by = frame.by[j] - BOARD_CENTRE_Y * input.squareM
            val bowShape = bx * bx + by * by
            val y = transformTransposed(p.rotation, doubleArrayOf(frame.bx[j], frame.by[j], state.bow * bowShape) - p.position)
            val xc = transform(ricT, y - state.cameraInImu)
            if (!distortion.project(xc[0], xc[1], xc[2], nd)) continue
            val u = fx * nd[0] + cx
            val v = fy * nd[1] + cy
            distortion.jacobian(xc, jd)
            // Pixel Jacobian with respect to the point in the camera's frame.
            val jp = doubleArrayOf(fx * jd[0], fx * jd[1], fx * jd[2], fy * jd[3], fy * jd[4], fy * jd[5])
            fun pixel(d: Vector) = doubleArrayOf(jp[0] * d[0] + jp[1] * d[1] + jp[2] * d[2], jp[3] * d[0] + jp[4] * d[1] + jp[5] * d[2])
            fun pixelM(m: Matrix) = Array(2) { row -> DoubleArray(3) { c -> (0 until 3).sumOf { jp[3 * row + it] * m[3 * it + c] } } }
            // ∂x_c/∂t: the IMU turning by ω and moving by ṗ.
            val dxdt = transform(ricT, transform(skew(y), p.rate) - transformTransposed(p.rotation, p.velocity))
            val pixelRate = pixel(dxdt)
            // Whitening of the adaptive covariance A Aᵀ σ²: L⁻¹ with L its Cholesky factor.
            val ju = if (rollingShutter) pixelRate[0] * state.lineDelay else 0.0
            val jv = if (rollingShutter) pixelRate[1] * state.lineDelay else 0.0
            val c00 = 1 + ju * ju
            val c01 = ju * (1 + jv)
            val c11 = (1 + jv) * (1 + jv)
            val l00 = sqrt(c00)
            val l10 = c01 / l00
            val l11 = sqrt(max(1e-12, c11 - l10 * l10))
            fun whiten(a: Double, b: Double): Pair<Double, Double> {
                val w0 = a / l00
                return w0 / sigma to (b - l10 * w0) / l11 / sigma
            }
            val (r0, r1) = whiten(u - frame.u[j], v - frame.v[j])
            val r = doubleArrayOf(r0, r1)
            val blocks = (0 until state.pose.order).map { poseIndex[p.segment + it] }
            val indices = IntArray(6 * blocks.size) { blocks[it / 6] + it % 6 }
            val chain = Array(2) { DoubleArray(indices.size) }
            val global = Array(2) { DoubleArray(GLOBALS) }
            val dRot = pixelM(multiply(multiply(ricT, skew(y)), rightJacobian(p.phi)))
            val dPos = pixelM(multiply(ricT, transpose(p.rotation)) * -1.0)
            for (k in 0 until state.pose.order) {
                for (c in 0 until 3) {
                    val (a0, a1) = whiten(dPos[0][c] * p.b0[k], dPos[1][c] * p.b0[k])
                    chain[0][6 * k + c] = a0
                    chain[1][6 * k + c] = a1
                    val (b0, b1) = whiten(dRot[0][c] * p.b0[k], dRot[1][c] * p.b0[k])
                    chain[0][6 * k + 3 + c] = b0
                    chain[1][6 * k + 3 + c] = b1
                }
            }
            val dExt = pixelM(skew(xc))
            val dTrans = pixelM(ricT * -1.0)
            for (c in 0 until 3) {
                whiten(dExt[0][c], dExt[1][c]).let { (a, b) -> global[0][ROT + c] = a; global[1][ROT + c] = b }
                whiten(dTrans[0][c], dTrans[1][c]).let { (a, b) -> global[0][TRANS + c] = a; global[1][TRANS + c] = b }
            }
            whiten(pixelRate[0], pixelRate[1]).let { (a, b) -> global[0][OFFSET] = a; global[1][OFFSET] = b }
            whiten(pixelRate[0] * rowOffset, pixelRate[1] * rowOffset).let { (a, b) -> global[0][LINE_DELAY] = a; global[1][LINE_DELAY] = b }
            whiten(nd[0], 0.0).let { (a, b) -> global[0][INTRINSICS] = a; global[1][INTRINSICS] = b }
            whiten(0.0, nd[1]).let { (a, b) -> global[0][INTRINSICS + 1] = a; global[1][INTRINSICS + 1] = b }
            whiten(1.0, 0.0).let { (a, b) -> global[0][INTRINSICS + 2] = a; global[1][INTRINSICS + 2] = b }
            whiten(0.0, 1.0).let { (a, b) -> global[0][INTRINSICS + 3] = a; global[1][INTRINSICS + 3] = b }
            for ((k, lens) in perturbed.withIndex()) {
                val q = DoubleArray(2)
                if (!lens.project(xc[0], xc[1], xc[2], q)) continue
                whiten(fx * (q[0] - nd[0]) / DISTORTION_STEP, fy * (q[1] - nd[1]) / DISTORTION_STEP).let { (a, b) -> global[0][DISTORTION + k] = a; global[1][DISTORTION + k] = b }
            }
            val dBow = pixel(transform(multiply(ricT, transpose(p.rotation)), doubleArrayOf(0.0, 0.0, bowShape)))
            whiten(dBow[0], dBow[1]).let { (a, b) -> global[0][BOW] = a; global[1][BOW] = b }
            partial.system.addIndexed(indices, chain, global, r, 1.0)
            partial.cost += r0 * r0 + r1 * r1
            partial.cornerSq += (u - frame.u[j]).let { it * it } + (v - frame.v[j]).let { it * it }
            partial.cornerCount++
            partial.residuals += 2
        }
    }
}
