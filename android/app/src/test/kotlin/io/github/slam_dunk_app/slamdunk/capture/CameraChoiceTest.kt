package io.github.slam_dunk_app.slamdunk.capture

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CameraChoiceTest {
    @Test
    fun `estimates intrinsics from the focal length and the sensor's width`() {
        // A 4.3 mm lens on a sensor 5.6 mm wide, in a 1024 x 768 image.
        assertEquals(listOf(786.2857, 786.2857, 511.5, 383.5), CameraChoice.pinhole(4.3, 5.6, 1024, 768))
    }

    @Test
    fun `estimates nothing from values that can't be`() {
        assertNull(CameraChoice.pinhole(0.0, 5.6, 1024, 768))
        assertNull(CameraChoice.pinhole(4.3, 0.0, 1024, 768))
        assertNull(CameraChoice.pinhole(4.3, 5.6, 0, 768))
    }
}
