package io.github.slam_dunk_app.calibration

import io.github.slam_dunk_app.dataset.ImuSample
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Where the camera was when it took a frame, as the board tells: [rotation] turns directions in
 * the camera's frame into the board's, [position] is the camera in the board's frame, in squares.
 * [timeNs] is when the frame saw the board, on the camera's clock.
 */
class CameraPose(val timeNs: Long, val rotation: DoubleArray, val position: DoubleArray)

/**
 * Works out how the camera sits to the IMU, from frames of the board taken while the phone moved
 * and the IMU's samples from the same time. A quick fit: the app starts [SplineCalibration] from
 * its rotation and time offset, and takes from it why a run can't tell; its distance isn't used.
 *
 * The board gives the camera's path. In two steps, each a least-squares fit that makes little of
 * what doesn't fit (a board seen wrongly):
 *
 * 1. **Rotation and time offset**, from turning: the gyroscope's rates, summed up from the start
 *    and seen in the camera's frame, must turn the camera as the board saw it turned in every
 *    frame. Which shift in time makes them agree best is the offset between the two clocks; the
 *    same fit finds the gyroscope's bias. The board tells a frame's turning about the line of
 *    sight far better than its tilt, and each frame counts accordingly.
 * 2. **Distance**, from accelerating: the accelerometer, summed up twice between frames, must
 *    give the path of a point at a fixed place beside the camera. That place is the IMU. The
 *    same fit finds gravity's direction, the accelerometer's bias and how large the board's
 *    squares are, so the board needn't be measured: the accelerometer knows what a metre is.
 *
 * The second step needs brisk motion and a board seen sharply, and its result is only kept if
 * the fit explains the path well, pins the place down to a centimetre and finds gravity as strong
 * as it is.
 */
object ImuAlignment {
    class Fit(
        /** 4 × 4, rows: p_imu = T_imu_camera · p_camera. Without a measured distance its translation is zero. */
        val tImuCamera: List<List<Double>>,
        /** t_imu = t_camera + this, in seconds. */
        val timeOffsetS: Double,
        /** How far the camera's and the gyroscope's turning rates stay apart, in rad/s (RMS). */
        val gyroResidual: Double,
        val distanceMeasured: Boolean,
        /** With a measured distance: the size of the board's squares as the accelerometer told it, in metres. */
        val squareM: Double?,
    )

    /** Why the frames and samples didn't show how the camera sits to the IMU. */
    enum class Problem {
        /** The board was seen in too few frames. */
        FEW_FRAMES,

        /** The phone turned too little about some axis. */
        LITTLE_TURNING,

        /** The camera's turning and the gyroscope's don't agree. */
        NO_MATCH,
    }

    /** What [align] comes to: a [fit], or the [problem] that stood in its way. */
    class Outcome private constructor(val fit: Fit?, val problem: Problem?) {
        constructor(fit: Fit) : this(fit, null)

        constructor(problem: Problem) : this(null, problem)
    }

    fun align(poses: List<CameraPose>, samples: List<ImuSample>): Outcome {
        if (samples.size < 2) return Outcome(Problem.FEW_FRAMES)
        val imu = Imu(samples)
        val turns = poses.indices.mapNotNull { i ->
            // Frames a while apart: between neighbours the camera turns too little to tell from how well a frame places it.
            val j = (i + 1 until poses.size).firstOrNull { poses[it].timeNs - poses[i].timeNs >= TURN_SPAN_S * 1e9 } ?: return@mapNotNull null
            val seconds = (poses[j].timeNs - poses[i].timeNs) / 1e9
            // Further apart, the camera may have turned more than its rotation between two frames tells.
            if (seconds > MAX_TURN_S) return@mapNotNull null
            val turned = rotationVector(multiply(transpose(poses[i].rotation), poses[j].rotation))
            Turn(imu.seconds(poses[i].timeNs), imu.seconds(poses[j].timeNs), turned * (1 / seconds))
        }

        // The offset, roughly, from how fast both turn, whatever the axis, every two milliseconds...
        val coarse = (-COARSE_STEPS..COARSE_STEPS).map { it * COARSE_STEP_S }.minByOrNull { offset ->
            val differences = turns.mapNotNull { t -> imu.meanRate(t.from + offset, t.to + offset)?.let { norm(t.rate) - norm(it) } }
            if (differences.size < MIN_TURNS) Double.MAX_VALUE else differences.sumOf { it * it } / differences.size
        }!!
        // ...and the rotation roughly, from the turning rates there...
        val rough = rotationFit(turns, imu, coarse).let { it.fit ?: return Outcome(it.problem!!) }
        // ...then both exactly, with the gyroscope's bias, from how the camera is turned in every frame.
        // The same frames throughout, so that the fit's cost stays comparable as the offset changes.
        val frames = frames(poses, imu).filter { imu.covers(it.time + coarse - RUN_MARGIN_S) && imu.covers(it.time + coarse + RUN_MARGIN_S) }
        if (frames.size < MIN_TURNS) return Outcome(Problem.FEW_FRAMES)
        val run = runFit(frames, imu, coarse, rough) ?: return Outcome(Problem.LITTLE_TURNING)
        val offset = run.offset
        val rotation = rateMiss(turns, imu, run)
        if (run.miss > MAX_RUN_MISS * run.turned) return Outcome(Problem.NO_MATCH)
        if (run.uncertainty > MAX_ROTATION_UNCERTAINTY) return Outcome(Problem.LITTLE_TURNING)

        val imuFromCamera = transpose(rotation.cameraFromImu)
        val place = imuPlace(poses, imu, offset, rotation)
        val translation = place?.let { transform(imuFromCamera, it.position) * -1.0 } ?: DoubleArray(3)
        return Outcome(
            Fit(
            tImuCamera = (0 until 3).map { row -> (0 until 3).map { round(imuFromCamera[3 * row + it], 6) } + round(translation[row], 4) } +
                listOf(listOf(0.0, 0.0, 0.0, 1.0)),
            timeOffsetS = round(offset, 4),
            gyroResidual = round(rotation.rms, 4),
            distanceMeasured = place != null,
            squareM = place?.let { round(it.squareM, 4) },
            ),
        )
    }

    /** How fast the camera turned between two frames, in its own frame, in rad/s; times in the IMU's seconds. */
    private class Turn(val from: Double, val to: Double, val rate: Vector)

    /** The rotation and gyroscope bias that turn the gyroscope's rates into the camera's, and how far those stay apart: [rms] of the [residuals], in rad/s. */
    private class RotationFit(val cameraFromImu: Matrix, val bias: Vector, val residuals: List<Double>, val rms: Double)

    private class RotationOutcome(val fit: RotationFit?, val problem: Problem?)

    /**
     * The rotation and gyroscope bias that make the gyroscope's rates, [offset] later, the camera's:
     * rate_camera = R (rate_imu − bias). Only a start for [runFit]: a frame tells the board's tilt
     * so roughly that the tilting rates between frames are mostly noise. A problem instead with too
     * few turns, or with rates that no rotation turns into the camera's.
     */
    private fun rotationFit(turns: List<Turn>, imu: Imu, offset: Double): RotationOutcome {
        val pairs = turns.mapNotNull { t -> imu.meanRate(t.from + offset, t.to + offset)?.let { t.rate to it } }
        if (pairs.size < MIN_TURNS) return RotationOutcome(null, Problem.FEW_FRAMES)
        val n = pairs.size.toDouble()
        val cameraMean = pairs.fold(DoubleArray(3)) { sum, p -> sum + p.first } * (1 / n)
        val imuMean = pairs.fold(DoubleArray(3)) { sum, p -> sum + p.second } * (1 / n)
        val cross = DoubleArray(9)
        val spread = DoubleArray(9)
        for ((camera, gyro) in pairs) {
            val c = camera - cameraMean
            val g = gyro - imuMean
            for (i in 0 until 9) {
                cross[i] += c[i / 3] * g[i % 3] / n
                spread[i] += g[i / 3] * g[i % 3] / n
            }
        }
        // No rotation near: either the rates don't vary about some axis (their least variance is the smallest eigenvalue), or they don't match.
        val r = nearestRotation(cross) ?: return RotationOutcome(null, if (smallestEigenvalue(spread) < MIN_RATE * MIN_RATE) Problem.LITTLE_TURNING else Problem.NO_MATCH)
        val bias = imuMean - transform(transpose(r), cameraMean)
        return RotationOutcome(rateMiss(pairs, r, bias), null)
    }

    /** How far the camera's turning rates and the gyroscope's, turned by [run], stay apart, leaving out what misses by far. */
    private fun rateMiss(turns: List<Turn>, imu: Imu, run: RunFit): RotationFit {
        val pairs = turns.mapNotNull { t -> imu.meanRate(t.from + run.offset, t.to + run.offset)?.let { t.rate to it } }
        val all = rateMiss(pairs, transpose(run.imuFromCamera), run.bias)
        val limit = OUTLIER * median(all.residuals)
        return rateMiss(pairs.filterIndexed { i, _ -> all.residuals[i] <= limit }, all.cameraFromImu, all.bias)
    }

    private fun rateMiss(pairs: List<Pair<Vector, Vector>>, cameraFromImu: Matrix, bias: Vector): RotationFit {
        val residuals = pairs.map { (camera, gyro) -> norm(camera - transform(cameraFromImu, gyro - bias)) }
        return RotationFit(cameraFromImu, bias, residuals, sqrt(residuals.sumOf { it * it } / pairs.size))
    }

    /**
     * A frame as the whole-run fit takes it: when it was taken (in the IMU's seconds, before the
     * offset), how the camera was turned, and how well the board tells that about each axis
     * (see [weight]).
     */
    private class Frame(val time: Double, val rotation: Matrix, val weight: Matrix)

    private fun frames(poses: List<CameraPose>, imu: Imu): List<Frame> = poses.map { Frame(imu.seconds(it.timeNs), it.rotation, weight(it)) }

    /**
     * How well a frame of the whole board tells the camera's rotation about each axis, in the
     * camera's frame: the information on the rotation with the position left free, from how the
     * corners move in the image as the camera turns (θ) or moves (δ) a little. Scaled so that
     * the best-told axis has one.
     *
     * A flat board seen face on tells the turning about the line of sight far better than its
     * tilt, by tens of times on the real phone: the tilt it only tells from how the board is
     * foreshortened, and a little tilt is much like a little sideways move.
     */
    private fun weight(pose: CameraPose): Matrix {
        val information = Array(6) { DoubleArray(6) }
        val corners = (0 until Board.CORNERS).map { id ->
            transform(transpose(pose.rotation), doubleArrayOf(Board.x(id) - pose.position[0], Board.y(id) - pose.position[1], -pose.position[2]))
        }.filter { it[2] > 0 }
        // A board not in front of the camera can't have been seen: nothing to tell the axes apart by.
        if (corners.size < MIN_CORNERS) return IDENTITY
        for (p in corners) {
            val u = p[0] / p[2]
            val v = p[1] / p[2]
            // How the corner's image (u, v) moves with θ and δ.
            val rows = arrayOf(
                doubleArrayOf(u * v, -(1 + u * u), v, -1 / p[2], 0.0, u / p[2]),
                doubleArrayOf(1 + v * v, -u * v, -u, 0.0, -1 / p[2], v / p[2]),
            )
            for (row in rows) {
                for (i in 0 until 6) {
                    for (j in 0 until 6) {
                        information[i][j] += row[i] * row[j]
                    }
                }
            }
        }
        // The rotation's information with the position free: the Schur complement of the position's block.
        fun block(row: Int, column: Int) = DoubleArray(9) { information[row + it / 3][column + it % 3] }
        val across = block(0, 3)
        val schur = block(0, 0) - multiply(multiply(across, inverse(block(3, 3))), transpose(across))
        val weight = (schur + transpose(schur)) * 0.5
        val largest = largestEigenvalue(weight)
        if (!(largest > 0) || !largest.isFinite()) return IDENTITY
        // A little about every axis, so that no frame is taken as telling nothing at all about one.
        return weight * (1 / largest) + IDENTITY * MIN_WEIGHT
    }

    /**
     * The rotation (as imu_from_camera), offset and gyroscope bias that [runFit] found, and how
     * uncertain the rotation is; how far a frame's rotation typically stays from the fit's
     * ([miss]) and from the camera's mean rotation ([turned]); all in radians.
     */
    private class RunFit(val imuFromCamera: Matrix, val offset: Double, val bias: Vector, val uncertainty: Double, val miss: Double, val turned: Double)

    /** What [runFit] varies; [board] is how the IMU's start lies to the board. */
    private class RunState(val imuFromCamera: Matrix, val board: Matrix, val bias: Vector, val offset: Double) {
        fun step(by: DoubleArray) = RunState(
            multiply(imuFromCamera, rotation(by.sliceArray(0..2))),
            multiply(rotation(by.sliceArray(3..5)), board),
            bias + by.sliceArray(6..8),
            offset + by[9],
        )
    }

    /** How far each frame's rotation is from what [RunState] makes it ([misses], in the camera's frame), and how that changes with each unknown. */
    private class RunMisses(val misses: List<Vector>, val jacobians: List<Array<DoubleArray>>, val errors: List<Double>)

    /**
     * The rotation, the time offset and the gyroscope's bias that make the camera's rotation in
     * every frame what the gyroscope's rates add up to since the start:
     *
     *     R_board_camera(t) = A · R_imu(t + offset) · R_imu_camera,
     *
     * with A, how the IMU's start lies to the board, unknown too. Turning over the whole run
     * tells the rotation far better than the rates between frames a tenth of a second apart, from
     * which a frame's rough tilt is differentiated: the turning grows, a frame's error doesn't.
     *
     * Each frame counts by how well it tells its rotation about each axis, and what misses by far
     * counts less and less (Cauchy's loss): a board seen nearly face on can be read tilted wrongly,
     * often for several frames in a row. The fit is damped (Levenberg–Marquardt) so that with
     * little turning it doesn't jump to an offset far away. Null if the frames don't tell the
     * rotation at all.
     */
    private fun runFit(frames: List<Frame>, imu: Imu, startOffset: Double, start: RotationFit): RunFit? {
        val imuFromCamera = transpose(start.cameraFromImu)
        val turning = imu.Turning(start.bias)
        // How the IMU's start lies to the board, as the rough rotation has it.
        val board = nearestRotation(frames.fold(DoubleArray(9)) { sum, f -> sum + multiply(multiply(f.rotation, transpose(imuFromCamera)), transpose(turning.orientation(f.time + startOffset))) }) ?: return null
        var state = RunState(imuFromCamera, board, start.bias, startOffset)
        var current = runMisses(frames, imu, state)
        var scale = 0.0
        var normal = Array(RUN_UNKNOWNS) { DoubleArray(RUN_UNKNOWNS) }
        var damping = 1e-4
        for (iteration in 0 until MAX_ITERATIONS) {
            // The scale of a typical miss, from the first fits, then kept so that the fit settles.
            if (iteration < 3) scale = maxOf(ROBUST_MEDIAN * median(current.errors), MIN_RUN_MISS)
            fun cost(errors: List<Double>) = errors.sumOf { ln(1 + (it / (CAUCHY * scale)).let { u -> u * u }) }
            normal = Array(RUN_UNKNOWNS) { DoubleArray(RUN_UNKNOWNS) }
            val gradient = DoubleArray(RUN_UNKNOWNS)
            for ((i, frame) in frames.withIndex()) {
                val loss = 1 / (1 + (current.errors[i] / (CAUCHY * scale)).let { it * it })
                val jacobian = current.jacobians[i]
                val weighted = Array(3) { row -> DoubleArray(RUN_UNKNOWNS) { k -> (0 until 3).sumOf { frame.weight[3 * row + it] * jacobian[it][k] } } }
                val weightedMiss = transform(frame.weight, current.misses[i])
                for (j in 0 until RUN_UNKNOWNS) {
                    for (row in 0 until 3) {
                        gradient[j] += loss * jacobian[row][j] * weightedMiss[row]
                        for (k in 0 until RUN_UNKNOWNS) normal[j][k] += loss * jacobian[row][j] * weighted[row][k]
                    }
                }
            }
            val cost = cost(current.errors)
            var step: DoubleArray? = null
            while (step == null && damping < MAX_DAMPING) {
                val damped = Array(RUN_UNKNOWNS) { j -> normal[j].copyOf().also { it[j] *= 1 + damping } }
                val tried = solve(damped, gradient * -1.0) ?: return null
                val next = state.step(tried)
                val misses = runMisses(frames, imu, next)
                if (cost(misses.errors) <= cost) {
                    step = tried
                    state = next
                    current = misses
                    damping = maxOf(damping / 3, 1e-9)
                } else {
                    damping *= 4
                }
            }
            if (step == null || (iteration >= 3 && norm(step.sliceArray(0..2)) < 1e-9 && abs(step[9]) < 1e-8)) break
        }
        // How uncertain the rotation is about its worst-told axis: the rotation's information with all else free.
        val rest = RUN_UNKNOWNS - 3
        val information = DoubleArray(9) { normal[it / 3][it % 3] }
        for (c in 0 until 3) {
            val solved = solve(Array(rest) { normal[3 + it].sliceArray(3 until RUN_UNKNOWNS) }, DoubleArray(rest) { normal[3 + it][c] }) ?: return null
            for (r in 0 until 3) information[3 * r + c] -= (0 until rest).sumOf { normal[3 + it][r] * solved[it] }
        }
        val least = smallestEigenvalue(information)
        val uncertainty = if (least > 0) scale / sqrt(least) else Double.POSITIVE_INFINITY
        val mean = nearestRotation(frames.fold(DoubleArray(9)) { sum, f -> sum + f.rotation }) ?: return null
        val turned = median(frames.map { norm(rotationVector(multiply(transpose(mean), it.rotation))) })
        return RunFit(state.imuFromCamera, state.offset, state.bias, uncertainty, median(current.misses.map(::norm)), turned)
    }

    private fun runMisses(frames: List<Frame>, imu: Imu, state: RunState): RunMisses {
        val turning = imu.Turning(state.bias)
        val cameraFromImu = transpose(state.imuFromCamera)
        val misses = ArrayList<Vector>(frames.size)
        val jacobians = ArrayList<Array<DoubleArray>>(frames.size)
        for (frame in frames) {
            val time = frame.time + state.offset
            val predicted = multiply(multiply(state.board, turning.orientation(time)), state.imuFromCamera)
            misses += rotationVector(multiply(transpose(predicted), frame.rotation))
            val rate = transform(cameraFromImu, turning.rate(time))
            val biasEffect = multiply(cameraFromImu, turning.biasEffect(time))
            val back = transpose(predicted)
            jacobians += Array(3) { row ->
                DoubleArray(RUN_UNKNOWNS).also {
                    it[row] = -1.0
                    for (c in 0 until 3) {
                        it[3 + c] = -back[3 * row + c]
                        it[6 + c] = biasEffect[3 * row + c]
                    }
                    it[9] = -rate[row]
                }
            }
        }
        return RunMisses(misses, jacobians, frames.indices.map { sqrt(dot(misses[it], transform(frames[it].weight, misses[it]))) })
    }

    /**
     * Where the IMU is, in the camera's frame; null if the motion doesn't tell to a centimetre.
     *
     * For three frames i, j, k a while apart, the IMU's place P = s·p + R·x (p and R the camera's
     * position and rotation from the board, s the size of a square, x the IMU's place) obeys
     *
     *     P_j − P_i = v_i·D1 + ½·g·D1² + A1 − B1·b
     *     P_k − P_j = v_j·D2 + ½·g·D2² + A2 − B2·b,    v_j = v_i + g·D1 + V1 − C1·b
     *
     * with the accelerometer summed up once (V) and twice (A) in the board's frame, likewise the
     * rotation alone (C, B) for the accelerometer's bias b, and gravity g. Without the unknown
     * speed v_i this is linear in the ten unknowns s, x, g and b.
     */
    private fun imuPlace(poses: List<CameraPose>, imu: Imu, offset: Double, rotation: RotationFit): Place? {
        val times = poses.map { imu.seconds(it.timeNs) + offset }
        fun after(index: Int): Int? = (index + 1 until poses.size).firstOrNull { times[it] >= times[index] + SPAN_S }?.takeIf { times[it] - times[index] < 2 * SPAN_S }
        val all = poses.indices.mapNotNull { i ->
            val j = after(i) ?: return@mapNotNull null
            val k = after(j) ?: return@mapNotNull null
            val d1 = times[j] - times[i]
            val d2 = times[k] - times[j]
            val ratio = d2 / d1
            val one = imu.sum(times[i], times[j], multiply(poses[i].rotation, rotation.cameraFromImu), rotation.bias) ?: return@mapNotNull null
            val two = imu.sum(times[j], times[k], multiply(poses[j].rotation, rotation.cameraFromImu), rotation.bias) ?: return@mapNotNull null
            val square = poses[k].position - poses[j].position - (poses[j].position - poses[i].position) * ratio
            val place = poses[k].rotation - poses[j].rotation - (poses[j].rotation - poses[i].rotation) * ratio
            val bias = one.twiceRotation * ratio - one.onceRotation * d2 - two.twiceRotation
            val known = one.twice * -ratio + one.once * d2 + two.twice
            List(3) { row ->
                val coefficients = DoubleArray(UNKNOWNS)
                coefficients[0] = square[row]
                for (c in 0 until 3) {
                    coefficients[1 + c] = place[3 * row + c]
                    coefficients[7 + c] = -bias[3 * row + c]
                }
                coefficients[4 + row] = -0.5 * d2 * (d1 + d2)
                Equation(coefficients, known[row])
            }
        }
        // Fitted twice: the second time without the frames that missed the first fit.
        if (all.size < MIN_TRIPLES) return null
        val rough = leastSquares(all.flatten()) ?: return null
        val misses = all.map { triple -> sqrt(triple.sumOf { e -> e.error(rough).let { it * it } }) }
        val limit = OUTLIER * median(misses)
        val equations = all.filterIndexed { i, _ -> misses[i] <= limit }.flatten()
        if (equations.size < 3 * MIN_TRIPLES) return null
        val x = leastSquares(equations) ?: return null
        val deviation = sqrt(equations.sumOf { e -> e.error(x).let { it * it } } / (equations.size - UNKNOWNS))
        // Rough positions make a path that doesn't bend as the accelerometer says, and pull the result
        // towards a smaller board and a wrong place. So the fit's misses must be small against the bend.
        val bend = sqrt(equations.sumOf { e -> (e.coefficients[0] * x[0]).let { it * it } } / equations.size)
        if (deviation > MAX_MISS * bend) return null
        val gravity = norm(x.sliceArray(4..6))
        if (x[0] <= 0 || abs(gravity - GRAVITY) > GRAVITY_TOLERANCE * GRAVITY) return null
        // How well the equations pin the place down: its standard deviation along each axis.
        val uncertain = (1..3).any { axis ->
            val unit = DoubleArray(UNKNOWNS).also { it[axis] = 1.0 }
            val variance = solve(normal(equations).first, unit)?.get(axis) ?: return null
            deviation * sqrt(variance) > MAX_PLACE_DEVIATION_M
        }
        return Place(x.sliceArray(1..3), x[0]).takeUnless { uncertain }
    }

    /** Where the IMU is in the camera's frame, in metres, and the size of the board's squares that came with it. */
    private class Place(val position: Vector, val squareM: Double)

    /** One line of the fit: [coefficients] · x = [value]. */
    private class Equation(val coefficients: DoubleArray, val value: Double) {
        fun error(x: DoubleArray): Double = coefficients.indices.sumOf { coefficients[it] * x[it] } - value
    }

    /** The normal equations of the least-squares fit: AᵀA and Aᵀb. */
    private fun normal(equations: List<Equation>): Pair<Array<DoubleArray>, DoubleArray> {
        val matrix = Array(UNKNOWNS) { DoubleArray(UNKNOWNS) }
        val vector = DoubleArray(UNKNOWNS)
        for (e in equations) {
            for (i in 0 until UNKNOWNS) {
                vector[i] += e.coefficients[i] * e.value
                for (j in 0 until UNKNOWNS) matrix[i][j] += e.coefficients[i] * e.coefficients[j]
            }
        }
        return matrix to vector
    }

    private fun leastSquares(equations: List<Equation>): DoubleArray? = normal(equations).let { (matrix, vector) -> solve(matrix, vector) }

    private fun median(values: List<Double>): Double = values.sorted()[values.size / 2]

    private fun round(value: Double, decimals: Int): Double = java.math.BigDecimal(value).setScale(decimals, java.math.RoundingMode.HALF_EVEN).toDouble()

    /** The camera's turning is taken between frames this far apart, and no further apart than [MAX_TURN_S]. */
    private const val TURN_SPAN_S = 0.1
    private const val MAX_TURN_S = 0.3

    /** The time offset is looked for up to a tenth of a second either way. */
    private const val COARSE_STEP_S = 0.002
    private const val COARSE_STEPS = 50

    /** Fewer pairs of frames than this tell too little. */
    private const val MIN_TURNS = 60

    /** Turning rates that vary by less than this about some axis, in rad/s, can't tell a rotation by themselves. */
    private const val MIN_RATE = 0.02

    /** What misses the fit by more than this many times the median miss is left out. */
    private const val OUTLIER = 4.0

    /** A fit that leaves the frames' rotations further from it than this part of how far they turn has found nothing. */
    private const val MAX_RUN_MISS = 0.5

    /** The whole-run fit: the rotation, how the IMU's start lies to the board, the gyroscope's bias, the offset. */
    private const val RUN_UNKNOWNS = 10
    private const val MAX_ITERATIONS = 30
    private const val MAX_DAMPING = 1e8

    /** Frames this close to the IMU's first or last sample (at the rough offset) are left out, so that the offset can move. */
    private const val RUN_MARGIN_S = 0.2

    /** A typical miss is this many times the median miss, as for a normal distribution. */
    private const val ROBUST_MEDIAN = 1.4826

    /** A frame that misses by this many typical misses counts half. */
    private const val CAUCHY = 2.5

    /** A typical miss is taken as at least this, in radians, so that exact frames don't make a rotation seem certain that they don't tell. */
    private const val MIN_RUN_MISS = 0.002

    /**
     * The rotation must be told to this, in radians, about every axis. Taken from the fit's own
     * misses as if they were independent, which they aren't (a frame's error lasts while the board
     * is seen alike), and blind to what all frames get wrong alike, such as a principal point a
     * pixel off; so the rotation can be off by more. In simulation, runs that passed were off by
     * up to about this much (0.9°); on the real phone, ten seconds of little turning that just
     * failed were 1.5° from the phone's own value.
     */
    private const val MAX_ROTATION_UNCERTAINTY = 0.015

    /** Fewer corners than this in front of the camera can't place it. */
    private const val MIN_CORNERS = 4

    /** The least weight of a frame's rotation about any axis, against the best-told axis's. */
    private const val MIN_WEIGHT = 1e-3

    /** The three frames of an equation are about this far apart: long enough for the path to bend, short enough for the sums to hold. */
    private const val SPAN_S = 0.3
    private const val MIN_TRIPLES = 100

    /** s, the IMU's place, gravity, the accelerometer's bias. */
    private const val UNKNOWNS = 10
    private const val GRAVITY = 9.80665

    /** The fit must find gravity this close to its strength. */
    private const val GRAVITY_TOLERANCE = 0.05
    private const val MAX_PLACE_DEVIATION_M = 0.01

    /** The fit may miss by this part of how far the path bends between three frames (in simulation, good for half a centimetre). */
    private const val MAX_MISS = 0.4
}

/** The IMU's samples, with time in seconds since the first. */
private class Imu(samples: List<ImuSample>) {
    private val start = samples.first().timeNs
    private val times = DoubleArray(samples.size) { (samples[it].timeNs - start) / 1e9 }
    private val rates = Array(samples.size) { doubleArrayOf(samples[it].gx, samples[it].gy, samples[it].gz) }
    private val accelerations = Array(samples.size) { doubleArrayOf(samples[it].ax, samples[it].ay, samples[it].az) }

    /** How the gyroscope's rates have turned the IMU since the first sample, up to each sample. */
    private val turned = Array(samples.size) { IDENTITY }.also {
        for (i in 1 until it.size) it[i] = multiply(it[i - 1], rotation((rates[i - 1] + rates[i]) * ((times[i] - times[i - 1]) / 2)))
    }

    fun seconds(timeNs: Long): Double = (timeNs - start) / 1e9

    /** Whether [time] lies between the first sample and the last. */
    fun covers(time: Double): Boolean = time >= times.first() && time <= times.last()

    /**
     * How the gyroscope's rates less [bias] turn the IMU from the first sample on, and how that
     * turn changes with the bias: by a little more bias b, the turn by time t is turned back by
     * [biasEffect] (t) · b, on the right.
     */
    inner class Turning(private val bias: Vector) {
        private val orientations = Array(times.size) { IDENTITY }
        private val biasEffects = Array(times.size) { DoubleArray(9) }

        init {
            for (i in 1 until times.size) {
                val dt = times[i] - times[i - 1]
                val step = rotation((rates[i - 1] + rates[i] - bias * 2.0) * (dt / 2))
                orientations[i] = multiply(orientations[i - 1], step)
                biasEffects[i] = multiply(transpose(step), biasEffects[i - 1]) + IDENTITY * dt
            }
        }

        fun orientation(time: Double): Matrix {
            val i = index(time)
            return multiply(orientations[i], rotation((at(rates, (times[i] + time) / 2) - bias) * (time - times[i])))
        }

        fun biasEffect(time: Double): Matrix = biasEffects[index(time)]

        fun rate(time: Double): Vector = at(rates, time) - bias
    }

    /**
     * The rate that turns the IMU, in one steady turn, as the gyroscope's rates turned it between
     * two times; null where there are no samples.
     */
    fun meanRate(from: Double, to: Double): Vector? =
        if (from < times.first() || to > times.last()) null else rotationVector(multiply(transpose(turnedBy(from)), turnedBy(to))) * (1 / (to - from))

    /** How the IMU has turned by [time]. */
    private fun turnedBy(time: Double): Matrix {
        val i = index(time)
        return multiply(turned[i], rotation(at(rates, (times[i] + time) / 2) * (time - times[i])))
    }

    /** What the accelerometer and the gyroscope add up to between two times. */
    class Sums(val once: Vector, val twice: Vector, val onceRotation: Matrix, val twiceRotation: Matrix)

    /**
     * Sums up between two times, starting with the IMU turned by [rotation] against the board and
     * turning on by the gyroscope's rates less [bias]: the acceleration measured, in the board's
     * frame, once and twice over time, and likewise the rotation alone. Null where there are no samples.
     */
    fun sum(from: Double, to: Double, rotation: Matrix, bias: Vector): Sums? {
        if (from < times.first() || to > times.last()) return null
        var r = rotation
        var once = DoubleArray(3)
        var twice = DoubleArray(3)
        var onceRotation = DoubleArray(9)
        var twiceRotation = DoubleArray(9)
        var t = from
        var next = index(from) + 1
        while (t < to) {
            val end = minOf(to, times[next])
            val dt = end - t
            val middle = (t + end) / 2
            val rate = at(rates, middle) - bias
            // The rotation halfway through the step, so that turning during it isn't lost.
            val halfway = multiply(r, rotation(rate * (dt / 2)))
            val acceleration = transform(halfway, at(accelerations, middle))
            twice = twice + once * dt + acceleration * (dt * dt / 2)
            once = once + acceleration * dt
            twiceRotation = twiceRotation + onceRotation * dt + halfway * (dt * dt / 2)
            onceRotation = onceRotation + halfway * dt
            r = multiply(r, rotation(rate * dt))
            t = end
            if (end == times[next] && next < times.lastIndex) next++
        }
        return Sums(once, twice, onceRotation, twiceRotation)
    }

    /** The last sample at or before [time]; not the very last, so that there is always one after it. */
    private fun index(time: Double): Int {
        var low = 0
        var high = times.lastIndex - 1
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (times[middle] <= time) low = middle else high = middle - 1
        }
        return low
    }

    /** [values] at [time], between the two samples around it. */
    private fun at(values: Array<DoubleArray>, time: Double): Vector {
        val i = index(time)
        val part = (time - times[i]) / (times[i + 1] - times[i])
        return values[i] + (values[i + 1] - values[i]) * part
    }
}
