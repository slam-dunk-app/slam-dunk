package io.github.slam_dunk_app.calibration

import io.github.slam_dunk_app.dataset.ImuSample
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The alignment against a phone whose camera and IMU sit in a known way: the phone is moved
 * along a made-up path, the board's view of it and the IMU's samples are worked out from the
 * path, and the alignment must find how the two sit again.
 */
class ImuAlignmentTest {
    private val cameraFromImu = rotation(doubleArrayOf(2.0, -1.0, 0.5))
    private val imuPlace = doubleArrayOf(0.02, -0.045, 0.01)
    private val squareM = 0.035
    private val gravity = doubleArrayOf(0.2, 0.9, 0.3).let { it * (9.80665 / norm(it)) }
    private val gyroBias = doubleArrayOf(0.01, -0.02, 0.005)
    private val accelBias = doubleArrayOf(0.05, -0.03, 0.08)
    private val offsetS = 0.008
    private val seconds = 20.0
    private val startNs = 5_000_000_000_000L

    /** The path: how the camera is turned against the board and where it is (in squares), [t] seconds in; [brisk] scales the motion. */
    private class Path(val brisk: Double, val axes: DoubleArray = doubleArrayOf(1.0, 1.0, 1.0)) {
        fun rotation(t: Double) = multiply(
            rotation(doubleArrayOf(3.0, 0.2, 0.1)),
            rotation(doubleArrayOf(axes[0] * 0.5 * sin(2.1 * brisk * t), axes[1] * 0.4 * sin(1.7 * brisk * t + 1), axes[2] * 0.6 * sin(2.6 * brisk * t + 2))),
        )

        fun position(t: Double) = doubleArrayOf(3 + 2 * sin(1.9 * brisk * t), 4 + 1.5 * sin(2.3 * brisk * t + 0.5), -10 + 2 * sin(1.5 * brisk * t + 1))
    }

    /** The IMU's samples along [path], 400 a second, each off by [noise] of its kind at most. */
    private fun samples(path: Path, noise: Random? = null): List<ImuSample> {
        fun imuAt(t: Double) = path.position(t) * squareM + transform(path.rotation(t), imuPlace)
        fun jitter(scale: Double) = noise?.let { (2 * it.nextDouble() - 1) * scale } ?: 0.0
        return List((seconds * 400).toInt()) { i ->
            val t = i / 400.0
            val turning = rotationVector(multiply(transpose(path.rotation(t - 1e-5)), path.rotation(t + 1e-5))) * (1 / 2e-5)
            val rate = transform(transpose(cameraFromImu), turning) + gyroBias
            val accelerating = (imuAt(t + 1e-3) - imuAt(t) * 2.0 + imuAt(t - 1e-3)) * 1e6
            val imuFromBoard = transpose(multiply(path.rotation(t), cameraFromImu))
            val measured = transform(imuFromBoard, accelerating - gravity) + accelBias
            ImuSample(
                startNs + (t * 1e9).toLong(),
                rate[0] + jitter(0.004), rate[1] + jitter(0.004), rate[2] + jitter(0.004),
                measured[0] + jitter(0.05), measured[1] + jitter(0.05), measured[2] + jitter(0.05),
            )
        }
    }

    /**
     * The camera's poses along [path], 30 a second, on the camera's clock; with [noise], each a
     * little off as from a picture, its position [blur] times more.
     */
    private fun poses(path: Path, noise: Random? = null, blur: Double = 1.0): List<CameraPose> = (15 until (seconds * 30).toInt() - 15).map { i ->
        val t = i / 30.0
        fun jitter(scale: Double) = noise?.let { (2 * it.nextDouble() - 1) * scale } ?: 0.0
        val off = rotation(doubleArrayOf(jitter(0.001), jitter(0.001), jitter(0.001)))
        val position = path.position(t) + doubleArrayOf(jitter(0.01), jitter(0.01), jitter(0.03)) * blur
        CameraPose(startNs + ((t - offsetS) * 1e9).toLong(), multiply(path.rotation(t), off), position)
    }

    private fun assertRotationFound(fit: ImuAlignment.Fit, withinRad: Double) {
        val found = DoubleArray(9) { fit.tImuCamera[it / 3][it % 3] }
        val apart = norm(rotationVector(multiply(found, cameraFromImu)))
        assertTrue(apart < withinRad, "the rotation is $apart rad off")
    }

    private fun assertPlaceFound(fit: ImuAlignment.Fit, withinM: Double) {
        assertTrue(fit.distanceMeasured)
        val expected = transform(transpose(cameraFromImu), imuPlace) * -1.0
        val apart = norm(DoubleArray(3) { fit.tImuCamera[it][3] } - expected)
        assertTrue(apart < withinM, "the camera's place is $apart m off")
    }

    @Test
    fun `finds how the camera sits to the IMU from an exact path`() {
        val path = Path(brisk = 1.0)
        val fit = assertNotNull(ImuAlignment.align(poses(path), samples(path)).fit)
        assertRotationFound(fit, 0.002)
        assertEquals(offsetS, fit.timeOffsetS, 0.0005)
        assertPlaceFound(fit, 0.002)
        assertEquals(squareM, fit.squareM!!, 0.0005)
        assertEquals(listOf(0.0, 0.0, 0.0, 1.0), fit.tImuCamera[3])
    }

    @Test
    fun `finds it from brisk motion as real pictures and sensors give it`() {
        val path = Path(brisk = 2.0)
        val noise = Random(1)
        val fit = assertNotNull(ImuAlignment.align(poses(path, noise), samples(path, noise)).fit)
        assertRotationFound(fit, 0.01)
        assertEquals(offsetS, fit.timeOffsetS, 0.002)
        assertPlaceFound(fit, 0.01)
    }

    @Test
    fun `leaves the distance out when the pictures place the camera too roughly to tell it`() {
        val path = Path(brisk = 1.0)
        val noise = Random(2)
        val fit = assertNotNull(ImuAlignment.align(poses(path, noise, blur = 20.0), samples(path, noise)).fit)
        assertRotationFound(fit, 0.01)
        assertFalse(fit.distanceMeasured)
        assertNull(fit.squareM)
        assertEquals(listOf(0.0, 0.0, 0.0), fit.tImuCamera.take(3).map { it[3] })
    }

    @Test
    fun `drops frames in which the board was seen wrongly`() {
        val path = Path(brisk = 2.0)
        val noise = Random(3)
        val poses = poses(path, noise).mapIndexed { i, pose ->
            // Every twentieth frame sees the board flipped over, as a flat board can be misread.
            if (i % 20 == 7) CameraPose(pose.timeNs, multiply(pose.rotation, rotation(doubleArrayOf(0.5, 0.0, 0.0))), pose.position + doubleArrayOf(0.0, 2.0, 0.0)) else pose
        }
        val fit = assertNotNull(ImuAlignment.align(poses, samples(path, noise)).fit)
        assertRotationFound(fit, 0.01)
        assertEquals(offsetS, fit.timeOffsetS, 0.002)
    }

    @Test
    fun `says so without turning about every axis`() {
        val path = Path(brisk = 1.0, axes = doubleArrayOf(1.0, 0.0, 0.0))
        assertEquals(ImuAlignment.Problem.LITTLE_TURNING, ImuAlignment.align(poses(path), samples(path)).problem)
    }

    @Test
    fun `takes turning that is mostly about one axis`() {
        // As a hand moves a phone: swinging it widely one way, tilting and twisting it a little.
        val path = Path(brisk = 1.0, axes = doubleArrayOf(3.0, 0.3, 0.3))
        val noise = Random(4)
        val fit = assertNotNull(ImuAlignment.align(poses(path, noise), samples(path, noise)).fit)
        assertRotationFound(fit, 0.01)
    }

    @Test
    fun `says so with too few frames`() {
        val path = Path(brisk = 1.0)
        assertEquals(ImuAlignment.Problem.FEW_FRAMES, ImuAlignment.align(poses(path).take(50), samples(path)).problem)
        assertEquals(ImuAlignment.Problem.FEW_FRAMES, ImuAlignment.align(poses(path), emptyList()).problem)
    }

    @Test
    fun `says so when the camera and the gyroscope don't agree`() {
        val path = Path(brisk = 1.0)
        // The IMU of another motion altogether.
        assertEquals(ImuAlignment.Problem.NO_MATCH, ImuAlignment.align(poses(path), samples(Path(brisk = 1.37))).problem)
    }
}
