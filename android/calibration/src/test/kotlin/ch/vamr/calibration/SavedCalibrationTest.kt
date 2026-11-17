package ch.vamr.calibration

import ch.vamr.dataset.RecordingInfo.CameraParameters
import ch.vamr.dataset.RecordingInfo.Distortion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SavedCalibrationTest {
    private val saved = SavedCalibration(
        name = "Pixel 9 Pro \"desk\"",
        createdAt = 1_794_835_925_000,
        device = "Google Pixel 9 Pro",
        camera = "back ultra-wide (3)",
        width = 1024,
        height = 768,
        parameters = CameraParameters(
            listOf(358.2, 357.9, 511.6, 383.1),
            Distortion(Distortion.Model.EQUIDISTANT, listOf(0.012, -0.004, 0.001, -0.0002)),
        ),
        errorPx = 0.31,
        views = 30,
    )

    @Test
    fun `reads back what it wrote`() {
        assertEquals(saved, SavedCalibration.parse(saved.toJson()))
        val compared = saved.copy(deviceErrorPx = 2.4, testErrorPx = 0.36, testViews = 5)
        assertEquals(compared, SavedCalibration.parse(compared.toJson()))
    }

    @Test
    fun `leaves out how the camera sits to the IMU in files from before`() {
        val before = saved.toJson().replace(
            "\"views\": 30",
            "\"views\": 30, \"T_imu_camera\": [[0.0, -1.0, 0.0, 0.012], [-1.0, 0.0, 0.0, -0.034], [0.0, 0.0, -1.0, 0.002], [0, 0, 0, 1]], \"time_offset_s\": 0.0031, \"imu_distance_measured\": true",
        )
        assertEquals(saved, SavedCalibration.parse(before))
    }

    @Test
    fun `holds for one camera at one size`() {
        assertTrue(saved.fits("Google Pixel 9 Pro", "back ultra-wide (3)", 1024, 768))
        assertFalse(saved.fits("Google Pixel 9a", "back ultra-wide (3)", 1024, 768))
        assertFalse(saved.fits("Google Pixel 9 Pro", "back main (0)", 1024, 768))
        assertFalse(saved.fits("Google Pixel 9 Pro", "back ultra-wide (3)", 1280, 960))
    }

    @Test
    fun `rejects what isn't a calibration`() {
        assertNull(SavedCalibration.parse("not json"))
        assertNull(SavedCalibration.parse("{}"))
        assertNull(SavedCalibration.parse(saved.toJson().replace("vamr-calibration", "something-else")))
        assertNull(SavedCalibration.parse(saved.toJson().replace("\"format_version\": 1", "\"format_version\": 2")))
        // Three distortion values are no model of the dataset format.
        assertNull(SavedCalibration.parse(saved.toJson().replace(Regex(",\\s*-2\\.0E-4"), "")))
    }
}
