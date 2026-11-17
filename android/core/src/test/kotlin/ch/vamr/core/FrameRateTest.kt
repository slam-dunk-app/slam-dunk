package ch.vamr.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The frame rate rules: ported from design/src/core/frame-rate.test.ts. */
class FrameRateTest {
    private fun manual(fps: Int) = FrameRateSetting.Manual(fps)

    @Test
    fun `fallback order from each rate`() {
        assertEquals(listOf(60, 50, 30, 25, 10), fallbackOrder(60, 50))
        assertEquals(listOf(50, 60, 25, 30, 10), fallbackOrder(50, 50))
        assertEquals(listOf(30, 25, 60, 50, 10), fallbackOrder(30, 50))
        assertEquals(listOf(25, 30, 50, 60, 10), fallbackOrder(25, 60))
        assertEquals(listOf(10, 25, 30, 50, 60), fallbackOrder(10, 50))
        assertEquals(listOf(10, 30, 25, 60, 50), fallbackOrder(10, 60))
    }

    @Test
    fun `a manual choice follows its own grid, not the local one`() {
        assertEquals(fallbackOrder(30, 60), fallbackOrder(30, 50))
        assertEquals(fallbackOrder(25, 50), fallbackOrder(25, 60))
    }

    @Test
    fun `automatic wants the high rate of the local grid`() {
        assertEquals(50, wantedRate(FrameRateSetting.Auto, 50))
        assertEquals(60, wantedRate(FrameRateSetting.Auto, 60))
    }

    @Test
    fun `automatic prefers the other high rate to a middle one`() {
        assertEquals(60, rateInUse(FrameRateSetting.Auto, listOf(10, 25, 30, 60), 50))
        assertEquals(50, rateInUse(FrameRateSetting.Auto, listOf(10, 25, 30, 50), 60))
    }

    @Test
    fun `automatic picks 10 only when nothing else works`() {
        assertEquals(30, rateInUse(FrameRateSetting.Auto, listOf(10, 30), 50))
        assertEquals(10, rateInUse(FrameRateSetting.Auto, listOf(10), 50))
        assertNull(rateInUse(FrameRateSetting.Auto, emptyList(), 50))
    }

    @Test
    fun `a manual choice is used where the camera can do it`() {
        assertEquals(25, rateInUse(manual(25), FRAME_RATES, 60))
        assertNull(unavailableChoice(manual(25), FRAME_RATES))
    }

    @Test
    fun `a manual choice falls back to the nearest rate where it can't, and stays the choice`() {
        assertEquals(30, rateInUse(manual(25), listOf(10, 30, 50, 60), 50))
        assertEquals(50, rateInUse(manual(25), listOf(10, 50, 60), 50))
        assertEquals(25, unavailableChoice(manual(25), listOf(10, 30, 50, 60)))
    }

    @Test
    fun `automatic is never an unavailable choice`() {
        assertNull(unavailableChoice(FrameRateSetting.Auto, listOf(10)))
    }

    @Test
    fun `the grid comes from the country`() {
        assertEquals(50, mainsHz("ch"))
        assertEquals(60, mainsHz("US"))
        assertEquals(60, mainsHz("jp"))
        assertEquals(50, mainsHz(""))
        assertEquals(50, mainsHz(null))
    }
}
