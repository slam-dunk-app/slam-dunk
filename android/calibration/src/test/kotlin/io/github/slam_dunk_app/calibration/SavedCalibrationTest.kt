package io.github.slam_dunk_app.calibration

import io.github.slam_dunk_app.dataset.RecordingInfo.CameraParameters
import io.github.slam_dunk_app.dataset.RecordingInfo.Distortion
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
        val withImu = saved.copy(
            parameters = saved.parameters.copy(
                tImuCamera = listOf(listOf(0.0, -1.0, 0.0, 0.012), listOf(-1.0, 0.0, 0.0, -0.034), listOf(0.0, 0.0, -1.0, 0.002), listOf(0.0, 0.0, 0.0, 1.0)),
                timeOffsetS = 0.0031,
            ),
            imuDistanceMeasured = true,
            gyroResidual = 0.021,
            boardSquareM = 0.0351,
        )
        assertEquals(withImu, SavedCalibration.parse(withImu.toJson()))
    }

    @Test
    fun `a factory calibration has no error and no views`() {
        val factory = saved.copy(errorPx = null, views = 0)
        val text = factory.toJson()
        for (key in listOf("error_px", "views", "time_offset_s")) assertFalse(key in text, key)
        assertEquals(factory, SavedCalibration.parse(text))
    }

    @Test
    fun `a calibration passed on and back is the same`() {
        val later = saved.copy(createdAt = saved.createdAt + 1000)
        assertTrue(saved.sameAs(SavedCalibration.parse(saved.toJson())!!))
        assertFalse(saved.sameAs(later))
        // The factory's is as old as its export.
        assertTrue(saved.copy(errorPx = null, views = 0).sameAs(later.copy(errorPx = null, views = 0)))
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
