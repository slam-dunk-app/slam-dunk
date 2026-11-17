package ch.vamr.calibration

import kotlin.math.atan2
import kotlin.math.sqrt

/*
 * Continuous-time trajectories as uniform B-splines, the representation Kalibr uses (Furgale,
 * Rehder, Siegwart 2013). Rotation and position are separate splines on the same knots, as in
 * Basalt (Sommer et al. 2020, "Efficient derivative computation for cumulative B-splines on Lie
 * groups"): the position is an ordinary spline in R³, the rotation a cumulative spline on SO(3).
 * Written from the papers' equations; no code was taken from either project.
 */

/**
 * The basis functions of a uniform B-spline of [order] (4: cubic), as polynomials in the
 * position u ∈ [0, 1) within a segment. Matrix form of Qin (2000), "General matrix
 * representations for B-splines".
 */
internal class UniformBasis(val order: Int) {
    /** blend[i][j]: coefficient of u^j in the basis function of the i-th control point of a segment. */
    private val blend = Array(order) { i ->
        DoubleArray(order) { j ->
            val k = order
            var sum = 0.0
            for (s in i until k) sum += (if ((s - i) % 2 == 0) 1.0 else -1.0) * choose(k, s - i) * power(k - 1 - s, k - 1 - j)
            choose(k - 1, j) * sum / factorial(k - 1)
        }
    }

    /** cumulative[i][j]: the same for the cumulative basis, the sum of the basis functions from i on. */
    private val cumulative = Array(order) { i -> DoubleArray(order) { j -> (i until order).sumOf { blend[it][j] } } }

    /** The basis functions' [derivative] at [u] (in units of segments), one per control point, into [out]. */
    fun values(u: Double, derivative: Int, out: DoubleArray, cumulativeForm: Boolean) {
        val m = if (cumulativeForm) cumulative else blend
        for (i in 0 until order) {
            var value = 0.0
            var p = 1.0
            for (j in derivative until order) {
                value += m[i][j] * falling(j, derivative) * p
                p *= u
            }
            out[i] = value
        }
    }

    private companion object {
        fun factorial(n: Int): Double = (1..n).fold(1.0) { a, b -> a * b }

        fun choose(n: Int, k: Int): Double = factorial(n) / (factorial(k) * factorial(n - k))

        fun power(base: Int, exponent: Int): Double = if (exponent == 0) 1.0 else Math.pow(base.toDouble(), exponent.toDouble())

        /** j (j - 1) ... (j - d + 1). */
        fun falling(j: Int, d: Int): Double = (0 until d).fold(1.0) { a, i -> a * (j - i) }
    }
}

/**
 * A trajectory: the IMU's rotation (IMU to world) and position in the world, as splines on knots
 * [spacing] seconds apart from [start]. Segment s, [start] + s·[spacing] up to the next knot,
 * depends on control points s .. s + order − 1.
 */
internal class Trajectory(
    val start: Double,
    val spacing: Double,
    val basis: UniformBasis,
    val rotations: Array<Matrix>,
    val positions: Array<Vector>,
) {
    val order get() = basis.order
    val segments get() = rotations.size - order + 1
    val end get() = start + segments * spacing

    /** The segment [t] lies in, or −1 outside the spline. */
    fun segment(t: Double): Int {
        if (t < start || t >= end) return -1
        return ((t - start) / spacing).toInt().coerceIn(0, segments - 1)
    }

    fun u(t: Double, segment: Int): Double = (t - start) / spacing - segment

    /** The time around which control point [index] has the most weight. */
    fun centre(index: Int): Double = start + (index - (order - 2) / 2.0) * spacing

    fun copy() = Trajectory(start, spacing, basis, Array(rotations.size) { rotations[it].copyOf() }, Array(positions.size) { positions[it].copyOf() })
}

/** Rotation, angular velocity in the body frame, position and its first two derivatives at one time. */
internal class Motion(val rotation: Matrix, val rate: Vector, val position: Vector, val velocity: Vector, val acceleration: Vector)

/** Scratch space and evaluation of a [Trajectory] at one time. Not for several threads. */
internal class TrajectoryEvaluator(private val trajectory: Trajectory) {
    private val k = trajectory.order
    val value = DoubleArray(k)
    val first = DoubleArray(k)
    val second = DoubleArray(k)
    private val cumulative = DoubleArray(k)
    private val cumulativeFirst = DoubleArray(k)

    /** Prepares the basis values for time [t] in [segment]. */
    fun at(t: Double, segment: Int) {
        val u = trajectory.u(t, segment)
        val h = trajectory.spacing
        trajectory.basis.values(u, 0, value, false)
        trajectory.basis.values(u, 1, first, false)
        trajectory.basis.values(u, 2, second, false)
        trajectory.basis.values(u, 0, cumulative, true)
        trajectory.basis.values(u, 1, cumulativeFirst, true)
        for (i in 0 until k) {
            first[i] /= h
            second[i] /= h * h
            cumulativeFirst[i] /= h
        }
    }

    /**
     * The rotation and body rate from the control rotations [controls] (k of them, from the
     * segment's first), for the time last passed to [at]. R = R₀ Π exp(λⱼ dⱼ), dⱼ = log(Rⱼ₋₁ᵀ Rⱼ);
     * the rate follows from ω ← Aⱼᵀ ω + λ̇ⱼ dⱼ (Sommer et al. 2020).
     */
    fun rotation(controls: Array<Matrix>, rotationOut: Matrix, rateOut: Vector) {
        var r = controls[0]
        var w0 = 0.0
        var w1 = 0.0
        var w2 = 0.0
        for (j in 1 until k) {
            val d = logRotation(multiply(transpose(controls[j - 1]), controls[j]))
            val lambda = cumulative[j]
            val a = rotation(d * lambda)
            r = multiply(r, a)
            // ω ← Aᵀ ω + λ̇ d
            val n0 = a[0] * w0 + a[3] * w1 + a[6] * w2
            val n1 = a[1] * w0 + a[4] * w1 + a[7] * w2
            val n2 = a[2] * w0 + a[5] * w1 + a[8] * w2
            w0 = n0 + cumulativeFirst[j] * d[0]
            w1 = n1 + cumulativeFirst[j] * d[1]
            w2 = n2 + cumulativeFirst[j] * d[2]
        }
        r.copyInto(rotationOut)
        rateOut[0] = w0
        rateOut[1] = w1
        rateOut[2] = w2
    }

    /**
     * [rotation], and also the derivatives of the rotation and the rate with respect to each
     * control rotation, perturbed on the right (Rₘ exp(δ)): [rotationJacobian] and
     * [rateJacobian] are 3 × 3k, row by row, the rotation's perturbation again on the right.
     *
     * With Pⱼ = Aⱼ₊₁ ⋯ Aₖ₋₁, Mⱼ = Pⱼᵀ λⱼ Jr(λⱼ dⱼ) and Nⱼ = Pⱼᵀ ([Aⱼᵀ ωⱼ]× λⱼ Jr(λⱼ dⱼ) + λ̇ⱼ I), and dⱼ
     * moving by Jr⁻¹(dⱼ) δ when Rⱼ moves and by −Jl⁻¹(dⱼ) δ when Rⱼ₋₁ does:
     * ∂R/∂δₘ = [m = 0] P₀ᵀ + Mₘ Jr⁻¹(dₘ) − Mₘ₊₁ Jl⁻¹(dₘ₊₁), ∂ω/∂δₘ likewise with N.
     */
    fun rotationWithJacobian(
        controls: Array<Matrix>,
        rotationOut: Matrix,
        rateOut: Vector,
        rotationJacobian: Array<DoubleArray>,
        rateJacobian: Array<DoubleArray>,
    ) {
        val kk = k - 1
        val d = arrayOfNulls<Vector>(k)
        val a = arrayOfNulls<Matrix>(k)
        val rateBefore = arrayOfNulls<Vector>(k)
        var w = DoubleArray(3)
        for (j in 1..kk) {
            val dj = logRotation(multiply(transpose(controls[j - 1]), controls[j]))
            val aj = rotation(dj * cumulative[j])
            d[j] = dj
            a[j] = aj
            rateBefore[j] = w
            w = transformTransposed(aj, w) + dj * cumulativeFirst[j]
        }
        // after[j] = Aⱼ₊₁ ⋯ Aₖ₋₁.
        val after = arrayOfNulls<Matrix>(k)
        after[kk] = IDENTITY
        for (j in kk downTo 1) after[j - 1] = multiply(a[j]!!, after[j]!!)
        multiply(controls[0], after[0]!!).copyInto(rotationOut)
        w.copyInto(rateOut)
        val m = arrayOfNulls<Matrix>(k + 1)
        val n = arrayOfNulls<Matrix>(k + 1)
        for (j in 1..kk) {
            val lambda = cumulative[j]
            val jr = rightJacobian(d[j]!! * lambda)
            val pT = transpose(after[j]!!)
            m[j] = multiply(pT, jr) * lambda
            val inner = multiply(skew(transformTransposed(a[j]!!, rateBefore[j]!!)), jr) * lambda
            for (i in 0 until 3) inner[4 * i] += cumulativeFirst[j]
            n[j] = multiply(pT, inner)
        }
        for (c in 0..kk) {
            val jrot = if (c == 0) transpose(after[0]!!) else DoubleArray(9)
            val jw = DoubleArray(9)
            if (c >= 1) {
                val inv = rightJacobianInverse(d[c]!!)
                val mr = multiply(m[c]!!, inv)
                val nr = multiply(n[c]!!, inv)
                for (i in 0 until 9) {
                    jrot[i] += mr[i]
                    jw[i] += nr[i]
                }
            }
            if (c < kk) {
                val inv = rightJacobianInverse(d[c + 1]!! * -1.0)
                val mr = multiply(m[c + 1]!!, inv)
                val nr = multiply(n[c + 1]!!, inv)
                for (i in 0 until 9) {
                    jrot[i] -= mr[i]
                    jw[i] -= nr[i]
                }
            }
            for (row in 0 until 3) for (col in 0 until 3) {
                rotationJacobian[row][3 * c + col] = jrot[3 * row + col]
                rateJacobian[row][3 * c + col] = jw[3 * row + col]
            }
        }
    }

    /** Position, velocity and acceleration from the segment starting at control point [segment]. */
    fun position(segment: Int, positionOut: Vector, velocityOut: Vector, accelerationOut: Vector) {
        for (c in 0 until 3) {
            var p = 0.0
            var v = 0.0
            var a = 0.0
            for (i in 0 until k) {
                val x = trajectory.positions[segment + i][c]
                p += value[i] * x
                v += first[i] * x
                a += second[i] * x
            }
            positionOut[c] = p
            velocityOut[c] = v
            accelerationOut[c] = a
        }
    }

    fun motion(t: Double): Motion? {
        val s = trajectory.segment(t)
        if (s < 0) return null
        at(t, s)
        val r = DoubleArray(9)
        val w = DoubleArray(3)
        rotation(Array(k) { trajectory.rotations[s + it] }, r, w)
        val p = DoubleArray(3)
        val v = DoubleArray(3)
        val a = DoubleArray(3)
        position(s, p, v, a)
        return Motion(r, w, p, v, a)
    }
}

/**
 * The logarithm of a rotation: the rotation vector, accurate for small angles too (unlike
 * [rotationVector], which loses digits there). Angles up to a half turn.
 */
internal fun logRotation(m: Matrix): Vector {
    val x = m[7] - m[5]
    val y = m[2] - m[6]
    val z = m[3] - m[1]
    val s = sqrt(x * x + y * y + z * z) / 2
    val c = (m[0] + m[4] + m[8] - 1) / 2
    val angle = atan2(s, c)
    if (s < 1e-5 && c < 0) return rotationVector(m)
    val k = if (s < 1e-12) 0.5 else angle / (2 * s)
    return doubleArrayOf(x * k, y * k, z * k)
}

internal fun cross(a: Vector, b: Vector): Vector = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

internal fun dot(a: Vector, b: Vector): Double = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

/** [a] · [b] for a rotation [a] given transposed: aᵀ b. */
internal fun transformTransposed(a: Matrix, v: Vector): Vector =
    DoubleArray(3) { i -> a[i] * v[0] + a[3 + i] * v[1] + a[6 + i] * v[2] }

/** The right Jacobian of SO(3): exp(φ + δ) ≈ exp(φ) exp(Jr(φ) δ). */
internal fun rightJacobian(phi: Vector): Matrix {
    val theta = norm(phi)
    val s = skew(phi)
    val s2 = multiply(s, s)
    val (a, b) = if (theta < 1e-4) {
        0.5 - theta * theta / 24 to 1.0 / 6 - theta * theta / 120
    } else {
        (1 - kotlin.math.cos(theta)) / (theta * theta) to (theta - kotlin.math.sin(theta)) / (theta * theta * theta)
    }
    return DoubleArray(9) { (if (it % 4 == 0) 1.0 else 0.0) - a * s[it] + b * s2[it] }
}

/** The inverse of [rightJacobian]; Jl⁻¹(φ) is Jr⁻¹(−φ). */
internal fun rightJacobianInverse(phi: Vector): Matrix {
    val theta = norm(phi)
    val s = skew(phi)
    val s2 = multiply(s, s)
    val c = if (theta < 1e-4) {
        1.0 / 12 + theta * theta / 720
    } else {
        1 / (theta * theta) - (1 + kotlin.math.cos(theta)) / (2 * theta * kotlin.math.sin(theta))
    }
    return DoubleArray(9) { (if (it % 4 == 0) 1.0 else 0.0) + 0.5 * s[it] + c * s2[it] }
}
