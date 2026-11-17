package ch.vamr.calibration

import ch.vamr.dataset.ImuSample
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Where the camera was when it took a frame, as the board tells: [rotation] turns directions in
 * the camera's frame into the board's, [position] is the camera in the board's frame, in squares.
 * [timeNs] is when the frame saw the board, on the camera's clock.
 */
class CameraPose(val timeNs: Long, val rotation: DoubleArray, val position: DoubleArray)

/**
 * Works out how the camera sits to the IMU, from frames of the board taken while the phone moved
 * and the IMU's samples from the same time.
 *
 * The board gives the camera's path. In two steps, each a least-squares fit that drops what
 * doesn't fit (a board seen wrongly) and fits again:
 *
 * 1. **Rotation and time offset**, from turning: how far the camera turns between two frames a
 *    tenth of a second apart must be what the gyroscope's rates add up to meanwhile, seen in the
 *    camera's frame. Which shift in time makes them agree best is the offset between the two
 *    clocks; the rotation between the two frames then follows directly, and the gyroscope's bias
 *    with it.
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

        // The offset, first from how fast both turn, whatever the axis, every two milliseconds...
        val coarse = (-COARSE_STEPS..COARSE_STEPS).map { it * COARSE_STEP_S }.minByOrNull { offset ->
            val differences = turns.mapNotNull { t -> imu.meanRate(t.from + offset, t.to + offset)?.let { norm(t.rate) - norm(it) } }
            if (differences.size < MIN_TURNS) Double.MAX_VALUE else differences.sumOf { it * it } / differences.size
        }!!
        // ...then from the full fit, every half millisecond around that, and between those by a parabola.
        val residuals = (-FINE_STEPS..FINE_STEPS).map { offset ->
            rotationFit(turns, imu, coarse + offset * FINE_STEP_S).let { it.fit?.rms ?: return Outcome(it.problem!!) }
        }
        val best = residuals.indices.minBy { residuals[it] }.coerceIn(1, residuals.size - 2)
        val (before, at, after) = residuals.subList(best - 1, best + 2)
        val curvature = before - 2 * at + after
        val offset = coarse + (best - FINE_STEPS + if (curvature > 0) (before - after) / (2 * curvature) else 0.0) * FINE_STEP_S

        val covered = turns.filter { imu.meanRate(it.from + offset, it.to + offset) != null }
        val first = rotationFit(covered, imu, offset).let { it.fit ?: return Outcome(it.problem!!) }
        val limit = OUTLIER * median(first.residuals)
        val rotation = rotationFit(covered.filterIndexed { i, _ -> first.residuals[i] <= limit }, imu, offset).let { it.fit ?: return Outcome(it.problem!!) }
        if (rotation.rms > MAX_GYRO_MISS * rotation.turning) return Outcome(Problem.NO_MATCH)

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

    /** [rms] of the [residuals], against how much the camera's rate varies at all ([turning]), all in rad/s. */
    private class RotationFit(val cameraFromImu: Matrix, val bias: Vector, val residuals: List<Double>, val rms: Double, val turning: Double)

    private class RotationOutcome(val fit: RotationFit?, val problem: Problem?)

    /**
     * The rotation and gyroscope bias that make the gyroscope's rates, [offset] later, the camera's:
     * rate_camera = R (rate_imu − bias). A problem instead with too few turns, or with too little
     * turning about some axis to tell the rotation.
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
        // The gyroscope's rates must vary about every axis: their least variance is the smallest eigenvalue.
        if (smallestEigenvalue(spread) < MIN_RATE * MIN_RATE) return RotationOutcome(null, Problem.LITTLE_TURNING)
        val r = nearestRotation(cross) ?: return RotationOutcome(null, Problem.NO_MATCH)
        val bias = imuMean - transform(transpose(r), cameraMean)
        val residuals = pairs.map { (camera, gyro) -> norm(camera - transform(r, gyro - bias)) }
        val turning = sqrt(pairs.sumOf { (camera, _) -> norm(camera - cameraMean).let { it * it } } / n)
        return RotationOutcome(RotationFit(r, bias, residuals, sqrt(residuals.sumOf { it * it } / n), turning), null)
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
    private const val FINE_STEP_S = 0.0005
    private const val FINE_STEPS = 8

    /** Fewer pairs of frames than this tell too little. */
    private const val MIN_TURNS = 60

    /** The turning rate must vary by at least this about every axis, in rad/s. */
    private const val MIN_RATE = 0.1

    /** What misses the fit by more than this many times the median miss is left out. */
    private const val OUTLIER = 4.0

    /** A fit that leaves the two turning rates further apart than this part of the turning itself has found nothing. */
    private const val MAX_GYRO_MISS = 0.3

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
