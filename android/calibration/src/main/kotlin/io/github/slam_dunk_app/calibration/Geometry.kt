package io.github.slam_dunk_app.calibration

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The little linear algebra the camera–IMU alignment needs. Vectors are DoubleArrays of three,
 * 3 × 3 matrices DoubleArrays of nine, row by row.
 */

internal typealias Vector = DoubleArray
internal typealias Matrix = DoubleArray

internal val IDENTITY: Matrix
    get() = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

internal operator fun Vector.plus(o: Vector): Vector = DoubleArray(size) { this[it] + o[it] }

internal operator fun Vector.minus(o: Vector): Vector = DoubleArray(size) { this[it] - o[it] }

internal operator fun Vector.times(k: Double): Vector = DoubleArray(size) { this[it] * k }

internal fun norm(v: Vector): Double = sqrt(v.sumOf { it * it })

internal fun dot(a: Vector, b: Vector): Double = a.indices.sumOf { a[it] * b[it] }

internal fun transpose(m: Matrix): Matrix = DoubleArray(9) { m[it % 3 * 3 + it / 3] }

internal fun multiply(a: Matrix, b: Matrix): Matrix = DoubleArray(9) { i -> (0 until 3).sumOf { a[i / 3 * 3 + it] * b[it * 3 + i % 3] } }

/** [m] applied to the vector [v]. */
internal fun transform(m: Matrix, v: Vector): Vector = DoubleArray(3) { i -> m[3 * i] * v[0] + m[3 * i + 1] * v[1] + m[3 * i + 2] * v[2] }

/** The rotation about the direction of [v] by its length, in radians (Rodrigues' formula). */
internal fun rotation(v: Vector): Matrix {
    val angle = norm(v)
    // For small angles the series: sin(a)/a and (1 - cos(a))/a².
    val s = if (angle < 1e-6) 1 - angle * angle / 6 else sin(angle) / angle
    val c = if (angle < 1e-6) 0.5 - angle * angle / 24 else (1 - cos(angle)) / (angle * angle)
    val (x, y, z) = v
    return doubleArrayOf(
        1 - c * (y * y + z * z), c * x * y - s * z, c * x * z + s * y,
        c * x * y + s * z, 1 - c * (x * x + z * z), c * y * z - s * x,
        c * x * z - s * y, c * y * z + s * x, 1 - c * (x * x + y * y),
    )
}

/** The inverse of [rotation], for rotations by less than half a turn. */
internal fun rotationVector(m: Matrix): Vector {
    val angle = acos(((m[0] + m[4] + m[8] - 1) / 2).coerceIn(-1.0, 1.0))
    val k = if (angle < 1e-6) 0.5 + angle * angle / 12 else angle / (2 * sin(angle))
    return doubleArrayOf((m[7] - m[5]) * k, (m[2] - m[6]) * k, (m[3] - m[1]) * k)
}

internal fun determinant(m: Matrix): Double =
    m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])

internal fun inverse(m: Matrix): Matrix {
    val d = determinant(m)
    return doubleArrayOf(
        (m[4] * m[8] - m[5] * m[7]) / d, (m[2] * m[7] - m[1] * m[8]) / d, (m[1] * m[5] - m[2] * m[4]) / d,
        (m[5] * m[6] - m[3] * m[8]) / d, (m[0] * m[8] - m[2] * m[6]) / d, (m[2] * m[3] - m[0] * m[5]) / d,
        (m[3] * m[7] - m[4] * m[6]) / d, (m[1] * m[6] - m[0] * m[7]) / d, (m[0] * m[4] - m[1] * m[3]) / d,
    )
}

/** The smallest eigenvalue of the symmetric matrix [m] (by the closed form for 3 × 3). */
internal fun smallestEigenvalue(m: Matrix): Double {
    val mean = (m[0] + m[4] + m[8]) / 3
    val off = m[1] * m[1] + m[2] * m[2] + m[5] * m[5]
    val spread = sqrt(((m[0] - mean) * (m[0] - mean) + (m[4] - mean) * (m[4] - mean) + (m[8] - mean) * (m[8] - mean) + 2 * off) / 6)
    if (spread < 1e-300) return mean
    val scaled = DoubleArray(9) { (m[it] - if (it % 4 == 0) mean else 0.0) / spread }
    val angle = acos((determinant(scaled) / 2).coerceIn(-1.0, 1.0)) / 3
    return mean + 2 * spread * cos(angle + 2 * Math.PI / 3)
}

/** The largest eigenvalue of the symmetric matrix [m]. */
internal fun largestEigenvalue(m: Matrix): Double = -smallestEigenvalue(m * -1.0)

/**
 * The rotation nearest to [m]: its orthogonal factor, by Newton's iteration for the polar
 * decomposition. Null if [m] is singular or flips space, so that no rotation is near it.
 */
internal fun nearestRotation(m: Matrix): Matrix? {
    if (determinant(m) <= 0) return null
    var x = m
    repeat(50) {
        val next = (x + transpose(inverse(x))) * 0.5
        val moved = (0 until 9).maxOf { abs(next[it] - x[it]) }
        x = next
        if (moved < 1e-14) return x
    }
    return x.takeIf { r -> r.all { it.isFinite() } }
}

/**
 * Solves the linear system [a] x = [b] by Gaussian elimination with partial pivoting; both are
 * overwritten. Null if [a] is singular.
 */
internal fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
    val n = b.size
    for (column in 0 until n) {
        val pivot = (column until n).maxBy { abs(a[it][column]) }
        if (abs(a[pivot][column]) < 1e-12) return null
        a[column] = a[pivot].also { a[pivot] = a[column] }
        b[column] = b[pivot].also { b[pivot] = b[column] }
        for (row in column + 1 until n) {
            val factor = a[row][column] / a[column][column]
            for (k in column until n) a[row][k] -= factor * a[column][k]
            b[row] -= factor * b[column]
        }
    }
    val x = DoubleArray(n)
    for (row in n - 1 downTo 0) {
        x[row] = (b[row] - (row + 1 until n).sumOf { a[row][it] * x[it] }) / a[row][row]
    }
    return x
}
