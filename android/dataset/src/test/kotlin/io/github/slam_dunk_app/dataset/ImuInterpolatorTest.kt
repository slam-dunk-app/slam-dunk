package io.github.slam_dunk_app.dataset

import kotlin.test.Test
import kotlin.test.assertEquals

class ImuInterpolatorTest {
    private val out = mutableListOf<ImuSample>()
    private val imu = ImuInterpolator { out += it }

    @Test
    fun `accelerometer is interpolated onto gyroscope times`() {
        imu.accel(100, 0.0, 0.0, 10.0)
        imu.gyro(110, 1.0, 2.0, 3.0)
        imu.gyro(150, 4.0, 5.0, 6.0)
        assertEquals(0, out.size, "waits for a later accelerometer sample")
        imu.accel(200, 0.0, 0.0, 20.0)
        assertEquals(listOf(110L, 150L), out.map { it.timeNs })
        assertEquals(11.0, out[0].az, 1e-9)
        assertEquals(15.0, out[1].az, 1e-9)
        assertEquals(4.0, out[1].gx)
    }

    @Test
    fun `gyroscope before the first accelerometer sample is dropped`() {
        imu.gyro(50, 1.0, 1.0, 1.0)
        imu.accel(100, 0.0, 0.0, 9.8)
        assertEquals(0, out.size)
        assertEquals(1, imu.dropped)
    }

    @Test
    fun `late gyroscope samples still find their accelerometer pair`() {
        for (t in 0L..1000L step 10) imu.accel(t, t.toDouble(), 0.0, 0.0)
        imu.gyro(505, 0.0, 0.0, 0.0)
        assertEquals(505.0, out.single().ax, 1e-9)
    }

    @Test
    fun `exact matches and repeated timestamps`() {
        imu.accel(100, 1.0, 0.0, 0.0)
        imu.accel(100, 9.0, 0.0, 0.0) // ignored
        imu.accel(200, 2.0, 0.0, 0.0)
        imu.gyro(100, 0.0, 0.0, 0.0)
        imu.gyro(100, 0.0, 0.0, 0.0) // ignored
        imu.gyro(200, 0.0, 0.0, 0.0)
        assertEquals(listOf(1.0, 2.0), out.map { it.ax })
    }
}
