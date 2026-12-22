package io.github.slam_dunk_app.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The exposure rules: ported from design/src/core/exposure.test.ts. */
class ExposureTest {
    private val one = ExposureChoice.Periods(1)
    private val two = ExposureChoice.Periods(2)

    @Test
    fun `leaves room in a frame for the sensor to read out`() {
        assertEquals(15.0, maxExposureMs(60))
        assertEquals(30.0, maxExposureMs(30))
    }

    @Test
    fun `times are whole flicker periods of the grid in use`() {
        assertEquals(10.0, flickerPeriodMs(50))
        assertEquals(10.0, exposureMs(one, 50))
        assertEquals(20.0, exposureMs(two, 50))
        assertEquals(1000.0 / 120, exposureMs(one, 60), 1e-12)
        assertEquals(1000.0 / 60, exposureMs(two, 60), 1e-12)
    }

    @Test
    fun `times read to a tenth of a ms`() {
        assertEquals(listOf("10", "20"), listOf(exposureMs(one, 50), exposureMs(two, 50)).map(::formatMs))
        assertEquals(listOf("8.3", "16.7"), listOf(exposureMs(one, 60), exposureMs(two, 60)).map(::formatMs))
    }

    @Test
    fun `the app holds a time only with a time chosen and manual exposure`() {
        assertEquals(20.0, heldExposureMs(two, manual = true, mainsHz = 50))
        assertNull(heldExposureMs(ExposureChoice.Adaptive, manual = true, mainsHz = 50))
        assertNull(heldExposureMs(ExposureChoice.AtStart, manual = true, mainsHz = 50))
        assertNull(heldExposureMs(two, manual = false, mainsHz = 50))
    }

    @Test
    fun `two periods don't fit a frame at 60 fps, on either grid`() {
        assertTrue(fitsFrame(exposureMs(one, 50), 60))
        assertTrue(fitsFrame(exposureMs(one, 60), 60))
        assertFalse(fitsFrame(exposureMs(two, 50), 60))
        assertFalse(fitsFrame(exposureMs(two, 60), 60))
        assertTrue(fitsFrame(exposureMs(two, 50), 30))
        assertTrue(fitsFrame(null, 60))
        assertEquals(listOf(10, 15, 30), ratesFitting(listOf(10, 15, 30, 60), 20.0))
        assertEquals(listOf(60), ratesFitting(listOf(60), 20.0))
    }

    @Test
    fun `without manual exposure, fixes it at the start, keeping the time chosen`() {
        val setting = one
        assertEquals(ExposureChoice.AtStart, choiceInUse(setting, manual = false))
        assertEquals(one, unavailableExposure(setting, manual = false))
        assertEquals(one, choiceInUse(setting, manual = true))
        assertNull(unavailableExposure(setting, manual = true))
        assertNull(unavailableExposure(ExposureChoice.AtStart, manual = false))
    }

    @Test
    fun `the phone exposes for Adaptive and Locked, the app for a time`() {
        assertTrue(phoneExposes(ExposureChoice.Adaptive, manual = true))
        assertTrue(phoneExposes(ExposureChoice.AtStart, manual = true))
        assertFalse(phoneExposes(one, manual = true))
        assertTrue(phoneExposes(one, manual = false))
    }

    @Test
    fun `parses tap targets`() {
        assertEquals(ExposureChoice.Adaptive, ExposureChoice.parse("adaptive"))
        assertEquals(ExposureChoice.AtStart, ExposureChoice.parse("start"))
        assertEquals(one, ExposureChoice.parse("1"))
        assertEquals(two, ExposureChoice.parse("2"))
        assertNull(ExposureChoice.parse("10"))
    }

    @Test
    fun `choices stored by earlier versions migrate - 5 and 10 ms become one period, 20 ms two`() {
        assertEquals(
            listOf(ExposureChoice.AtStart, one, one, two, one, two),
            listOf("start", "5", "10", "20", "1", "2").map { ExposureChoice.migrate(it) },
        )
        assertNull(ExposureChoice.migrate("15"))
    }

    @Test
    fun `settings stored with the Automatic exposure switch migrate - on becomes Adaptive`() {
        // Before the switch was folded into the choice: the switch on keeps no time.
        assertEquals(ExposureChoice.Adaptive, ExposureChoice.load("2", legacyAuto = true))
        assertEquals(two, ExposureChoice.load("2", legacyAuto = false))
        assertEquals(ExposureChoice.AtStart, ExposureChoice.load("start", legacyAuto = false))
        assertEquals(one, ExposureChoice.load("10", legacyAuto = false))
        assertEquals(ExposureChoice.Adaptive, ExposureChoice.load(null, legacyAuto = true))
        // Since: the choice alone.
        assertEquals(ExposureChoice.Adaptive, ExposureChoice.load("adaptive", legacyAuto = null))
        assertEquals(two, ExposureChoice.load("2", legacyAuto = null))
        assertEquals(one, ExposureChoice.load(null, legacyAuto = null))
        assertEquals(one, ExposureChoice.load("15", legacyAuto = null))
    }
}
