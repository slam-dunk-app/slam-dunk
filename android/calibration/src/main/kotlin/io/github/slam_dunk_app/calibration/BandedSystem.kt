package io.github.slam_dunk_app.calibration

import kotlin.math.sqrt

/**
 * The normal equations H x = b of a least-squares problem whose unknowns are a long chain (the
 * spline's control points, each coupled only to its neighbours: H is banded there, half-width
 * [width]) plus a few that every term may touch ([extra]: calibration, biases, gravity).
 *
 * Solved by eliminating the chain (banded Cholesky, O(n·width²)) and then the extra unknowns
 * on their own (the Schur complement), whose inverse is also their covariance.
 */
internal class BandedSystem(val n: Int, val width: Int, val extra: Int) {
    /** band[i][d] = H[i][i + d]. */
    val band = Array(n) { DoubleArray(width + 1) }

    /** border[i][c] = H[i][n + c]. */
    val border = Array(n) { DoubleArray(extra) }
    val corner = Array(extra) { DoubleArray(extra) }
    val b = DoubleArray(n)
    val bExtra = DoubleArray(extra)

    /**
     * Adds a term's rows: [rows] residuals r with Jacobian [chain] on the chain's unknowns from
     * [first] on (rows × chainWidth) and [global] on the extra ones, weighted by [weight].
     */
    fun add(first: Int, chain: Array<DoubleArray>, global: Array<DoubleArray>, r: DoubleArray, weight: Double) {
        val rows = r.size
        val m = if (chain.isEmpty()) 0 else chain[0].size
        for (row in 0 until rows) {
            val jc = chain[row]
            val jg = global[row]
            val wr = weight * r[row]
            for (a in 0 until m) {
                val va = jc[a]
                if (va == 0.0) continue
                val wa = weight * va
                val ia = first + a
                val bandRow = band[ia]
                for (c in a until m) bandRow[c - a] += wa * jc[c]
                val borderRow = border[ia]
                for (g in 0 until extra) borderRow[g] += wa * jg[g]
                b[ia] -= va * wr
            }
            for (g in 0 until extra) {
                val vg = jg[g]
                if (vg == 0.0) continue
                val wg = weight * vg
                for (h in g until extra) corner[g][h] += wg * jg[h]
                bExtra[g] -= vg * wr
            }
        }
    }

    /**
     * Like [add], for a term whose chain unknowns are not one contiguous run: column a of [chain]
     * belongs to unknown [indices][a] (ascending, all within [width] of each other).
     */
    fun addIndexed(indices: IntArray, chain: Array<DoubleArray>, global: Array<DoubleArray>, r: DoubleArray, weight: Double) {
        val m = indices.size
        for (row in r.indices) {
            val jc = chain[row]
            val jg = global[row]
            val wr = weight * r[row]
            for (a in 0 until m) {
                val va = jc[a]
                if (va == 0.0) continue
                val wa = weight * va
                val ia = indices[a]
                val bandRow = band[ia]
                for (c in a until m) {
                    val vc = jc[c]
                    if (vc != 0.0) bandRow[indices[c] - ia] += wa * vc
                }
                val borderRow = border[ia]
                for (g in 0 until extra) borderRow[g] += wa * jg[g]
                b[ia] -= va * wr
            }
            for (g in 0 until extra) {
                val vg = jg[g]
                if (vg == 0.0) continue
                val wg = weight * vg
                for (h in g until extra) corner[g][h] += wg * jg[h]
                bExtra[g] -= vg * wr
            }
        }
    }

    /**
     * Adds the quadratic cost xᵀ Q x in the chain unknowns [indices] (ascending), at their current
     * values [x]: Q to H and −Q x to b. Returns the cost.
     */
    fun addQuadratic(indices: IntArray, q: Array<DoubleArray>, x: DoubleArray): Double {
        var cost = 0.0
        for (a in indices.indices) {
            var qx = 0.0
            for (c in indices.indices) qx += q[a][c] * x[c]
            cost += x[a] * qx
            b[indices[a]] -= qx
            for (c in a until indices.size) band[indices[a]][indices[c] - indices[a]] += q[a][c]
        }
        return cost
    }

    /** Adds another system of the same shape to this one. */
    fun addAll(other: BandedSystem) {
        for (i in 0 until n) {
            val a = band[i]
            val o = other.band[i]
            for (d in 0..width) a[d] += o[d]
            val ab = border[i]
            val ob = other.border[i]
            for (g in 0 until extra) ab[g] += ob[g]
            b[i] += other.b[i]
        }
        for (g in 0 until extra) {
            for (h in 0 until extra) corner[g][h] += other.corner[g][h]
            bExtra[g] += other.bExtra[g]
        }
    }

    /** Adds [value] to the diagonal of chain unknown [i]. */
    fun addDiagonal(i: Int, value: Double) {
        band[i][0] += value
    }

    /** Leaves out the extra unknowns not in [active]: they won't change. */
    fun fix(active: BooleanArray) {
        for (g in 0 until extra) {
            if (active[g]) continue
            for (i in 0 until n) border[i][g] = 0.0
            for (h in 0 until extra) {
                corner[g][h] = 0.0
                corner[h][g] = 0.0
            }
            corner[g][g] = 1.0
            bExtra[g] = 0.0
        }
    }

    class Solution(val chain: DoubleArray, val extra: DoubleArray, val extraCovariance: Array<DoubleArray>?)

    /** Solves with Levenberg–Marquardt damping [lambda] (relative to the diagonal); null if H isn't positive definite. */
    fun solve(lambda: Double, covariance: Boolean = false, absolute: Boolean = false): Solution? {
        // Upper Cholesky factor in band form: u[i][d] = U[i][i + d].
        val u = Array(n) { band[it].copyOf() }
        for (i in 0 until n) u[i][0] += (if (absolute) lambda else lambda * band[i][0]) + 1e-12
        for (i in 0 until n) {
            for (d in 0..width) {
                val j = i + d
                if (j >= n) break
                var s = u[i][d]
                val from = maxOf(0, j - width)
                for (k in from until i) s -= u[k][i - k] * u[k][j - k]
                if (d == 0) {
                    if (s <= 0 || !s.isFinite()) return null
                    u[i][0] = sqrt(s)
                } else {
                    u[i][d] = s / u[i][0]
                }
            }
        }

        fun chainSolve(rhs: DoubleArray): DoubleArray {
            val y = rhs.copyOf()
            for (i in 0 until n) {
                var s = y[i]
                for (k in maxOf(0, i - width) until i) s -= u[k][i - k] * y[k]
                y[i] = s / u[i][0]
            }
            for (i in n - 1 downTo 0) {
                var s = y[i]
                for (j in i + 1..minOf(n - 1, i + width)) s -= u[i][j - i] * y[j]
                y[i] = s / u[i][0]
            }
            return y
        }

        val y = chainSolve(b)
        val x = Array(extra) { g -> chainSolve(DoubleArray(n) { border[it][g] }) }
        // Schur complement S = C − Bᵀ H⁻¹ B, and its right-hand side.
        val s = Array(extra) { g -> DoubleArray(extra) { h -> if (h >= g) corner[g][h] else corner[h][g] } }
        val rhs = bExtra.copyOf()
        for (g in 0 until extra) {
            s[g][g] += if (absolute) lambda else lambda * corner[g][g]
            for (h in 0 until extra) {
                var sum = 0.0
                for (i in 0 until n) sum += border[i][g] * x[h][i]
                s[g][h] -= sum
            }
            var sum = 0.0
            for (i in 0 until n) sum += border[i][g] * y[i]
            rhs[g] -= sum
        }
        val dExtra = if (extra == 0) DoubleArray(0) else solve(Array(extra) { s[it].copyOf() }, rhs.copyOf()) ?: return null
        val dChain = DoubleArray(n) { i -> y[i] - (0 until extra).sumOf { x[it][i] * dExtra[it] } }
        val cov = if (covariance && extra > 0) {
            Array(extra) { g -> solve(Array(extra) { s[it].copyOf() }, DoubleArray(extra) { if (it == g) 1.0 else 0.0 }) ?: return null }
        } else {
            null
        }
        return Solution(dChain, dExtra, cov)
    }
}
