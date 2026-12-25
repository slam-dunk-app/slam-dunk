package io.github.slam_dunk_app.dataset

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class FrameTimeOffsetTest {
    // As measured on a Pixel 9 Pro: the clocks' offset, the readout time, an exposure of one flicker period.
    private val clocks = 0.001456
    private val readout = 0.02584
    private val exposure = 0.010

    private fun info(timeOffsetS: Double?, refersTo: RecordingInfo.TimestampRefersTo = RecordingInfo.TimestampRefersTo.START_OF_EXPOSURE) =
        RecordingInfo(
            camera = RecordingInfo.Camera(
                timestampRefersTo = refersTo,
                calibration = RecordingInfo.CameraParameters(intrinsics = listOf(500.0, 500.0, 320.0, 240.0), timeOffsetS = timeOffsetS),
            ),
            extra = mapOf("recorder" to mapOf("fps" to 30), "calibration" to mapOf("source" to "app", "name" to "test")),
        )

    @Suppress("UNCHECKED_CAST")
    private fun RecordingInfo.about() = (extra["calibration"] as Map<String, Any?>)["time_offset"] as Map<String, Any?>?

    @Test
    fun `the clocks' offset plus half the exposure and half the readout`() {
        assertEquals(0.019376, frameTimeOffsetS(clocks, exposure, readout)!!, 1e-12)
        assertEquals(0.024376, frameTimeOffsetS(clocks, 0.020, readout)!!, 1e-12)
        assertEquals(-0.002 + 0.005 + 0.01292, frameTimeOffsetS(-0.002, exposure, readout)!!, 1e-12)
    }

    @Test
    fun `nothing calibrated stays nothing`() {
        assertNull(frameTimeOffsetS(null, exposure, readout))
        assertNull(frameTimeOffsetS(null, null, null))
    }

    @Test
    fun `a time that isn't known adds nothing`() {
        assertEquals(clocks + exposure / 2, frameTimeOffsetS(clocks, exposure, null)!!, 1e-12)
        assertEquals(clocks + readout / 2, frameTimeOffsetS(clocks, null, readout)!!, 1e-12)
        assertEquals(clocks, frameTimeOffsetS(clocks, null, null)!!, 0.0)
        assertEquals(clocks, frameTimeOffsetS(clocks, Double.NaN, Double.NaN)!!, 0.0)
        assertEquals(clocks, frameTimeOffsetS(clocks, 0.0, -1.0)!!, 0.0)
    }

    @Test
    fun `a recording's header carries the whole offset and says what went into it`() {
        val r = info(clocks).withFrameTimeOffset(exposure, readout, RecordingInfo.ExposureKnown.FIXED)
        assertEquals(0.019376, r.camera!!.calibration!!.timeOffsetS!!, 1e-12)
        assertEquals(
            mapOf("clocks_s" to clocks, "exposure_s" to exposure, "readout_s" to readout, "exposure" to "fixed"),
            r.about(),
        )
        // The rest of the header stays.
        assertEquals(listOf(500.0, 500.0, 320.0, 240.0), r.camera!!.calibration!!.intrinsics)
        assertEquals(mapOf("fps" to 30), r.extra["recorder"])
        assertEquals("app", (r.extra["calibration"] as Map<*, *>)["source"])
        val yaml = r.toYaml()
        assert("time_offset_s: 0.019376" in yaml) { yaml }
        assert("clocks_s: 0.001456" in yaml) { yaml }
    }

    @Test
    fun `no calibrated offset leaves the recording as it is`() {
        val without = info(null)
        assertSame(without, without.withFrameTimeOffset(exposure, readout, RecordingInfo.ExposureKnown.FIXED))
        val noCalibration = RecordingInfo(camera = RecordingInfo.Camera(rollingShutterReadoutS = readout))
        assertSame(noCalibration, noCalibration.withFrameTimeOffset(exposure, readout, RecordingInfo.ExposureKnown.FIXED))
        val empty = RecordingInfo()
        assertSame(empty, empty.withFrameTimeOffset(exposure, readout, RecordingInfo.ExposureKnown.FIXED))
    }

    @Test
    fun `no readout or no exposure reported`() {
        val noReadout = info(clocks).withFrameTimeOffset(exposure, null, RecordingInfo.ExposureKnown.FIXED)
        assertEquals(0.006456, noReadout.camera!!.calibration!!.timeOffsetS!!, 1e-12)
        assertEquals(mapOf("clocks_s" to clocks, "exposure_s" to exposure, "exposure" to "fixed"), noReadout.about())

        val noExposure = info(clocks).withFrameTimeOffset(Double.NaN, readout, RecordingInfo.ExposureKnown.MEAN)
        assertEquals(0.014376, noExposure.camera!!.calibration!!.timeOffsetS!!, 1e-12)
        assertEquals(mapOf("clocks_s" to clocks, "readout_s" to readout), noExposure.about())

        val neither = info(clocks).withFrameTimeOffset(null, null, RecordingInfo.ExposureKnown.AT_START)
        assertEquals(clocks, neither.camera!!.calibration!!.timeOffsetS!!, 0.0)
        assertEquals(mapOf<String, Any?>("clocks_s" to clocks), neither.about())
    }

    @Test
    fun `an exposure that changed is marked as its mean`() {
        val r = info(clocks).withFrameTimeOffset(0.0123456789, readout, RecordingInfo.ExposureKnown.MEAN)
        assertEquals("mean", r.about()!!["exposure"])
        assertEquals(0.012346, r.about()!!["exposure_s"])
        // To the microsecond, like the rest of the header.
        assertEquals(0.020549, r.camera!!.calibration!!.timeOffsetS!!, 1e-12)
    }

    @Test
    fun `a timestamp at the middle of the exposure has that half already`() {
        val r = info(clocks, RecordingInfo.TimestampRefersTo.MIDDLE_OF_EXPOSURE)
            .withFrameTimeOffset(exposure, readout, RecordingInfo.ExposureKnown.FIXED)
        assertEquals(0.014376, r.camera!!.calibration!!.timeOffsetS!!, 1e-12)
        assertEquals(mapOf("clocks_s" to clocks, "readout_s" to readout), r.about())
    }

    @Test
    fun `finishing replaces what the start wrote rather than adding to it`() {
        // The recorder applies it to the header as started, twice: at the start and at the end.
        val start = info(clocks)
        val atStart = start.withFrameTimeOffset(0.008, readout, RecordingInfo.ExposureKnown.AT_START)
        val atEnd = start.withFrameTimeOffset(exposure, readout, RecordingInfo.ExposureKnown.FIXED)
        assertEquals(0.018376, atStart.camera!!.calibration!!.timeOffsetS!!, 1e-12)
        assertEquals("at_start", atStart.about()!!["exposure"])
        assertEquals(0.019376, atEnd.camera!!.calibration!!.timeOffsetS!!, 1e-12)
        assertEquals(clocks, atEnd.about()!!["clocks_s"])
    }
}
