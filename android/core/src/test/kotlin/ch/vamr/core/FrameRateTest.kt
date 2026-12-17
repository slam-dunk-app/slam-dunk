package ch.vamr.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The frame rate rules: ported from design/src/core/frame-rate.test.ts. */
class FrameRateTest {
    private fun manual(fps: Int) = FrameRateSetting.Manual(fps)

    @Test
    fun `fallback order from each rate - itself, the lower rates down, then the higher up`() {
        assertEquals(listOf(60, 30, 15, 10), fallbackOrder(60))
        assertEquals(listOf(30, 15, 10, 60), fallbackOrder(30))
        assertEquals(listOf(15, 10, 30, 60), fallbackOrder(15))
        assertEquals(listOf(10, 15, 30, 60), fallbackOrder(10))
    }

    @Test
    fun `automatic takes the fastest rate possible`() {
        assertEquals(60, rateInUse(FrameRateSetting.Auto, listOf(10, 15, 30, 60)))
        assertEquals(30, rateInUse(FrameRateSetting.Auto, listOf(10, 15, 30)))
        assertEquals(10, rateInUse(FrameRateSetting.Auto, listOf(10)))
        assertNull(rateInUse(FrameRateSetting.Auto, emptyList()))
    }

    @Test
    fun `a manual choice is used where it's possible`() {
        assertEquals(15, rateInUse(manual(15), FRAME_RATES))
        assertNull(unavailableChoice(manual(15), FRAME_RATES))
    }

    @Test
    fun `a manual choice falls back to the next lower rate, else the next higher, and stays the choice`() {
        assertEquals(30, rateInUse(manual(60), listOf(10, 15, 30)))
        assertEquals(10, rateInUse(manual(15), listOf(10, 30, 60)))
        assertEquals(30, rateInUse(manual(10), listOf(30, 60)))
        assertEquals(60, unavailableChoice(manual(60), listOf(10, 15, 30)))
    }

    @Test
    fun `automatic is never an unavailable choice`() {
        assertNull(unavailableChoice(FrameRateSetting.Auto, listOf(10)))
    }

    @Test
    fun `rates stored by earlier versions migrate - 25 and 50 fps become 30 and 60`() {
        assertEquals(listOf(10, 30, 30, 60, 60), listOf(10, 25, 30, 50, 60).map(::migrateFrameRate))
        assertEquals(15, migrateFrameRate(15))
        assertNull(migrateFrameRate(24))
    }

    @Test
    fun `the grid comes from the country`() {
        assertEquals(50, mainsHz("ch"))
        assertEquals(60, mainsHz("US"))
        assertEquals(60, mainsHz("jp"))
        assertEquals(50, mainsHz(""))
        assertEquals(50, mainsHz(null))
    }

    @Test
    fun `the grid is the one guessed while automatic, else the one set`() {
        assertEquals(60, gridInUse(GridSetting.Auto, 60))
        assertEquals(50, gridInUse(GridSetting.Set(50), 60))
    }
}
