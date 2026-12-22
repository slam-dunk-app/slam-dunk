package io.github.slam_dunk_app.dataset

/**
 * Pairs gyroscope and accelerometer samples, which Android delivers separately and at their own
 * times, into IMU samples at the gyroscope's timestamps (the format wants both in one message).
 * The accelerometer is linearly interpolated between its two samples around each gyroscope sample.
 *
 * A gyroscope sample waits until an accelerometer sample at or after its time has arrived. Gyroscope
 * samples before the first accelerometer sample are dropped. Not thread-safe.
 */
class ImuInterpolator(private val emit: (ImuSample) -> Unit) {
    private val accelT = LongArray(HISTORY)
    private val accel = Array(HISTORY) { DoubleArray(3) }
    private var accelCount = 0L // total received; index = count % HISTORY
    private val gyroT = LongArray(HISTORY)
    private val gyro = Array(HISTORY) { DoubleArray(3) }
    private var gyroHead = 0L
    private var gyroTail = 0L
    private var lastGyroT = Long.MIN_VALUE

    /** Gyroscope samples dropped for lack of a matching accelerometer sample. */
    var dropped = 0L
        private set

    private val lastAccelT: Long
        get() = if (accelCount == 0L) Long.MIN_VALUE else accelT[((accelCount - 1) % HISTORY).toInt()]

    fun gyro(timeNs: Long, x: Double, y: Double, z: Double) {
        if (timeNs <= lastGyroT) return
        lastGyroT = timeNs
        if (gyroTail - gyroHead == HISTORY.toLong()) {
            gyroHead++
            dropped++
        }
        val i = (gyroTail % HISTORY).toInt()
        gyroT[i] = timeNs
        gyro[i][0] = x
        gyro[i][1] = y
        gyro[i][2] = z
        gyroTail++
        drain()
    }

    fun accel(timeNs: Long, x: Double, y: Double, z: Double) {
        if (timeNs <= lastAccelT) return
        val i = (accelCount % HISTORY).toInt()
        accelT[i] = timeNs
        accel[i][0] = x
        accel[i][1] = y
        accel[i][2] = z
        accelCount++
        drain()
    }

    private fun drain() {
        while (gyroHead < gyroTail) {
            val gi = (gyroHead % HISTORY).toInt()
            val t = gyroT[gi]
            if (t > lastAccelT) return // wait for a later accelerometer sample
            gyroHead++
            // Newest accelerometer sample at or before t, searching back through the history.
            val oldest = maxOf(0L, accelCount - HISTORY)
            var k = accelCount - 1
            while (k >= oldest && accelT[(k % HISTORY).toInt()] > t) k--
            if (k < oldest) {
                dropped++
                continue
            }
            val a = (k % HISTORY).toInt()
            val (ax, ay, az) = if (accelT[a] == t || k == accelCount - 1) {
                Triple(accel[a][0], accel[a][1], accel[a][2])
            } else {
                val b = ((k + 1) % HISTORY).toInt()
                val f = (t - accelT[a]).toDouble() / (accelT[b] - accelT[a])
                Triple(
                    accel[a][0] + f * (accel[b][0] - accel[a][0]),
                    accel[a][1] + f * (accel[b][1] - accel[a][1]),
                    accel[a][2] + f * (accel[b][2] - accel[a][2]),
                )
            }
            emit(ImuSample(t, gyro[gi][0], gyro[gi][1], gyro[gi][2], ax, ay, az))
        }
    }

    private companion object {
        const val HISTORY = 512
    }
}
