package io.github.slam_dunk_app.calibration

import io.github.slam_dunk_app.dataset.ImuSample
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The alignment on a run as a hand gives it: the phone held 30 cm in front of the A4 board and
 * turned about every axis by a few tens of degrees, its ultra-wide camera (focal length 357 px)
 * reading the image row by row over 26 ms, the board's corners found to half a pixel, the
 * board's pose fitted to them as if all were seen at once, and a gyroscope with bias and noise.
 * Most frames then tell the board's tilt to only about a degree.
 */
class ImuAlignmentHandHeldTest {
    private val cameraFromImu = transpose(doubleArrayOf(-0.003279, -0.999946, -0.009821, -0.999992, 0.003258, 0.002135, -0.002103, 0.009828, -0.999949)).let { nearestRotation(it)!! }
    private val offsetS = 0.004
    private val startNs = 7_000_000_000_000L

    /** Smooth, random motion: sums of slow sines, for the position (squares) and the turning (rad) away from looking at the board. */
    private class Motion(random: Random, private val turns: Double) {
        private val frequencies = DoubleArray(30) { random.nextDouble(0.05, 0.35) }
        private val phases = DoubleArray(30) { random.nextDouble(0.0, 2 * PI) }
        private val sizes = DoubleArray(30) { random.nextDouble(-1.0, 1.0) }

        /** The i-th of six sums of five sines, each between about -1 and 1. */
        private fun wave(i: Int, t: Double) = (0 until 5).sumOf { k -> (5 * i + k).let { sizes[it] * sin(2 * PI * frequencies[it] * t + phases[it]) } } / 2.2

        fun position(t: Double) = doubleArrayOf(2.5 + 2.5 * wave(0, t), 3.5 + 2.5 * wave(1, t), -DISTANCE + 2.5 * wave(2, t))

        /** The camera's axes in the board's frame: looking at the board's middle, then turned. */
        fun rotation(t: Double): Matrix {
            val p = position(t)
            val z = doubleArrayOf(2.5 - p[0], 3.5 - p[1], -p[2]).let { it * (1 / norm(it)) }
            val x = doubleArrayOf(z[2], 0.0, -z[0]).let { it * (-1 / norm(it)) }
            val y = doubleArrayOf(z[1] * x[2] - z[2] * x[1], z[2] * x[0] - z[0] * x[2], z[0] * x[1] - z[1] * x[0])
            val looking = doubleArrayOf(x[0], y[0], z[0], x[1], y[1], z[1], x[2], y[2], z[2])
            return multiply(looking, rotation(doubleArrayOf(0.4 * wave(3, t), 0.4 * wave(4, t), 0.6 * wave(5, t)) * turns))
        }
    }

    /** The board's corners as the rolling shutter sees them at frame [t] (the first row's time): normalised image points, each row a little later. */
    private fun seen(motion: Motion, t: Double, noise: Random): List<Pair<Int, DoubleArray>> = (0 until Board.CORNERS).mapNotNull { id ->
        val corner = doubleArrayOf(Board.x(id).toDouble(), Board.y(id).toDouble(), 0.0)
        var time = t + READOUT_S / 2
        var point = DoubleArray(3)
        repeat(3) {
            point = transform(transpose(motion.rotation(time)), corner - motion.position(time))
            time = t + READOUT_S * (FOCAL_PX * point[1] / point[2] + ROWS / 2) / ROWS
        }
        val u = point[0] / point[2] + noise.nextGaussian() * NOISE_PX / FOCAL_PX
        val v = point[1] / point[2] + noise.nextGaussian() * NOISE_PX / FOCAL_PX
        doubleArrayOf(u, v).takeIf { point[2] > 0 && abs(u) < 1.4 && abs(v) < 1.05 }?.let { id to it }
    }

    /** The pose that places the corners best, as solvePnP gives it: Gauss–Newton from [rotation] and [position]. */
    private fun pose(seen: List<Pair<Int, DoubleArray>>, rotation: Matrix, position: Vector): Pair<Matrix, Vector> {
        var r = rotation
        var p = position
        repeat(10) {
            val normal = Array(6) { DoubleArray(6) }
            val gradient = DoubleArray(6)
            for ((id, observed) in seen) {
                val c = transform(transpose(r), doubleArrayOf(Board.x(id) - p[0], Board.y(id) - p[1], -p[2]))
                val u = c[0] / c[2]
                val v = c[1] / c[2]
                val rows = arrayOf(
                    doubleArrayOf(u * v, -(1 + u * u), v, -1 / c[2], 0.0, u / c[2]),
                    doubleArrayOf(1 + v * v, -u * v, -u, 0.0, -1 / c[2], v / c[2]),
                )
                val misses = doubleArrayOf(u - observed[0], v - observed[1])
                for (k in 0 until 2) {
                    for (i in 0 until 6) {
                        gradient[i] -= rows[k][i] * misses[k]
                        for (j in 0 until 6) normal[i][j] += rows[k][i] * rows[k][j]
                    }
                }
            }
            val step = solve(normal, gradient)!!
            r = multiply(r, rotation(step.sliceArray(0..2)))
            p = p + transform(r, step.sliceArray(3..5))
        }
        return r to p
    }

    private fun run(seconds: Double, turns: Double, seed: Int): Pair<List<CameraPose>, List<ImuSample>> {
        val random = Random(seed.toLong())
        val motion = Motion(random, turns)
        val poses = (0 until (seconds * 30).toInt()).mapNotNull { i ->
            val t = i / 30.0
            val seen = seen(motion, t, random).takeIf { it.size >= 6 } ?: return@mapNotNull null
            val middle = t + READOUT_S * (seen.sumOf { FOCAL_PX * it.second[1] } / seen.size + ROWS / 2) / ROWS
            val (rotation, position) = pose(seen, motion.rotation(middle), motion.position(middle))
            CameraPose(startNs + ((middle - offsetS) * 1e9).toLong(), rotation, position)
        }
        val bias = doubleArrayOf(0.004, -0.006, 0.003)
        val samples = (0 until ((seconds + 0.2) * 400).toInt()).map { i ->
            val t = i / 400.0 - 0.1
            val turning = rotationVector(multiply(transpose(motion.rotation(t - 1e-4)), motion.rotation(t + 1e-4))) * (1 / 2e-4)
            val rate = transform(transpose(cameraFromImu), turning) + bias
            ImuSample(startNs + (t * 1e9).toLong(), rate[0] + 0.003 * random.nextGaussian(), rate[1] + 0.003 * random.nextGaussian(), rate[2] + 0.003 * random.nextGaussian(), 0.0, 9.81, 0.0)
        }
        return poses to samples
    }

    private fun apart(fit: ImuAlignment.Fit) = norm(rotationVector(multiply(DoubleArray(9) { fit.tImuCamera[it / 3][it % 3] }, cameraFromImu)))

    @Test
    fun `finds the rotation to half a degree from a minute of turning about every axis`() {
        val (poses, samples) = run(seconds = 60.0, turns = 1.0, seed = 1)
        val fit = assertNotNull(ImuAlignment.align(poses, samples).fit)
        assertTrue(apart(fit) < Math.toRadians(0.5), "the rotation is ${Math.toDegrees(apart(fit))}° off")
        assertEquals(offsetS, fit.timeOffsetS, 0.001)
    }

    @Test
    fun `finds it from twenty seconds of a little turning`() {
        // As in a run that the rates between frames alone took for too little turning.
        val (poses, samples) = run(seconds = 20.0, turns = 0.4, seed = 2)
        val fit = assertNotNull(ImuAlignment.align(poses, samples).fit)
        assertTrue(apart(fit) < Math.toRadians(1.0), "the rotation is ${Math.toDegrees(apart(fit))}° off")
        assertEquals(offsetS, fit.timeOffsetS, 0.002)
    }

    private companion object {
        const val DISTANCE = 8.5
        const val FOCAL_PX = 357.0
        const val ROWS = 768.0
        const val READOUT_S = 0.02584
        const val NOISE_PX = 0.5
    }
}
