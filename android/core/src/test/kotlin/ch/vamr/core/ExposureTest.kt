package ch.vamr.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The exposure rules: ported from design/src/core/exposure.test.ts. */
class ExposureTest {
    private fun time(ms: Int) = ExposureChoice.Time(ms)

    @Test
    fun `leaves room in a frame for the sensor to read out`() {
        assertEquals(18.0, maxExposureMs(50))
        assertEquals(36.0, maxExposureMs(25))
    }

    @Test
    fun `without manual exposure, fixes it at the start, keeping the time chosen`() {
        val setting = ExposureSetting(auto = false, choice = time(10))
        assertEquals(ExposureChoice.AtStart, choiceInUse(setting, manual = false))
        assertEquals(time(10), unavailableExposure(setting, manual = false))
        assertEquals(time(10), choiceInUse(setting, manual = true))
        assertNull(unavailableExposure(setting, manual = true))
        assertNull(unavailableExposure(ExposureSetting(false, ExposureChoice.AtStart), manual = false))
    }

    @Test
    fun `the phone exposes for Automatic exposure and At start, the app for a time`() {
        kotlin.test.assertTrue(phoneExposes(ExposureSetting(true, time(10)), manual = true))
        kotlin.test.assertTrue(phoneExposes(ExposureSetting(false, ExposureChoice.AtStart), manual = true))
        kotlin.test.assertFalse(phoneExposes(ExposureSetting(false, time(10)), manual = true))
        kotlin.test.assertTrue(phoneExposes(ExposureSetting(false, time(10)), manual = false))
    }

    @Test
    fun `parses tap targets`() {
        assertEquals(ExposureChoice.AtStart, ExposureChoice.parse("start"))
        assertEquals(time(10), ExposureChoice.parse("10"))
        assertNull(ExposureChoice.parse("15"))
    }
}
