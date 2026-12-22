package io.github.slam_dunk_app.calibration

import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SplineTest {
    @Test
    fun `basis functions sum to one and the cumulative basis starts at one`() {
        for (order in 2..6) {
            val basis = UniformBasis(order)
            val values = DoubleArray(order)
            val cumulative = DoubleArray(order)
            for (u in listOf(0.0, 0.3, 0.77, 0.999)) {
                basis.values(u, 0, values, false)
                basis.values(u, 0, cumulative, true)
                assertEquals(1.0, values.sum(), 1e-12)
                assertEquals(1.0, cumulative[0], 1e-12)
            }
        }
        // The cubic one, known in closed form: (1 − u)³ / 6 for the first control point.
        val values = DoubleArray(4)
        UniformBasis(4).values(0.4, 0, values, false)
        assertEquals(0.6 * 0.6 * 0.6 / 6, values[0], 1e-12)
    }

    private fun trajectory(order: Int): Trajectory {
        val random = Random(3)
        val n = 12
        return Trajectory(
            1.0, 0.05, UniformBasis(order),
            Array(n) { rotation(doubleArrayOf(0.3 * sin(0.4 * it), 0.2 * it, -0.1 * it) + DoubleArray(3) { 0.05 * random.nextDouble() }) },
            Array(n) { doubleArrayOf(0.01 * it, sin(0.3 * it), 0.2) },
        )
    }

    @Test
    fun `the rate is the derivative of the rotation`() {
        for (order in listOf(4, 5)) {
            val ev = TrajectoryEvaluator(trajectory(order))
            for (t in listOf(1.01, 1.123, 1.2)) {
                val h = 1e-6
                val before = ev.motion(t - h)!!.rotation
                val after = ev.motion(t + h)!!.rotation
                val numeric = logRotation(multiply(transpose(before), after)) * (1 / (2 * h))
                val rate = ev.motion(t)!!.rate
                for (c in 0 until 3) assertEquals(numeric[c], rate[c], 1e-5)
            }
        }
    }

    @Test
    fun `analytic Jacobians agree with differences`() {
        for (order in listOf(4, 6)) {
            val traj = trajectory(order)
            val ev = TrajectoryEvaluator(traj)
            val t = 1.137
            val s = traj.segment(t)
            ev.at(t, s)
            val controls = Array(order) { traj.rotations[s + it] }
            val r = DoubleArray(9)
            val w = DoubleArray(3)
            val jr = Array(3) { DoubleArray(3 * order) }
            val jw = Array(3) { DoubleArray(3 * order) }
            ev.rotationWithJacobian(controls, r, w, jr, jw)
            val rp = DoubleArray(9)
            val wp = DoubleArray(3)
            val rm = DoubleArray(9)
            val wm = DoubleArray(3)
            val h = 1e-6
            var worst = 0.0
            for (i in 0 until order) for (axis in 0 until 3) {
                val e = DoubleArray(3).also { it[axis] = h }
                val original = controls[i]
                controls[i] = multiply(original, rotation(e))
                ev.rotation(controls, rp, wp)
                controls[i] = multiply(original, rotation(e * -1.0))
                ev.rotation(controls, rm, wm)
                controls[i] = original
                val dr = logRotation(multiply(transpose(rm), rp)) * (1 / (2 * h))
                for (c in 0 until 3) {
                    worst = maxOf(worst, abs(dr[c] - jr[c][3 * i + axis]), abs((wp[c] - wm[c]) / (2 * h) - jw[c][3 * i + axis]))
                }
            }
            assertTrue(worst < 1e-6, "order $order: off by $worst")
        }
    }

    @Test
    fun `banded system solves like a dense one`() {
        val random = Random(5)
        val n = 30
        val width = 5
        val extra = 3
        val system = BandedSystem(n, width, extra)
        val dense = Array(n + extra) { DoubleArray(n + extra) }
        val rhs = DoubleArray(n + extra)
        repeat(200) {
            val first = random.nextInt(n - width)
            val chain = arrayOf(DoubleArray(width + 1) { random.nextDouble() - 0.5 })
            val global = arrayOf(DoubleArray(extra) { random.nextDouble() - 0.5 })
            val r = doubleArrayOf(random.nextDouble())
            system.add(first, chain, global, r, 2.0)
            val row = DoubleArray(n + extra)
            for (a in 0..width) row[first + a] = chain[0][a]
            for (g in 0 until extra) row[n + g] = global[0][g]
            for (i in 0 until n + extra) {
                rhs[i] -= 2.0 * row[i] * r[0]
                for (j in 0 until n + extra) dense[i][j] += 2.0 * row[i] * row[j]
            }
        }
        val expected = solve(Array(n + extra) { dense[it].copyOf() }, rhs.copyOf())!!
        val solution = system.solve(0.0)!!
        for (i in 0 until n) assertEquals(expected[i], solution.chain[i], 1e-6)
        for (g in 0 until extra) assertEquals(expected[n + g], solution.extra[g], 1e-6)
    }
}
