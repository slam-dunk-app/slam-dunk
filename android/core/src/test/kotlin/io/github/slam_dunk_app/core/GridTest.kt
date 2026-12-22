package io.github.slam_dunk_app.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The grid guessed and the camera's flicker report: ported from design/src/core/grid.test.ts. */
class GridTest {
    @Test
    fun `the guess goes by the camera's report, then the country, then 50 Hz`() {
        assertEquals(GridGuess(50, GridSource.CAMERA), guessGrid(50, 60))
        assertEquals(GridGuess(60, GridSource.COUNTRY), guessGrid(null, 60))
        assertEquals(GridGuess(50, GridSource.DEFAULT), guessGrid(null, null))
    }

    private fun feed(seen: List<Int?>) = seen.fold(FlickerRun.NONE) { run, f -> run.next(f) }

    private fun frames(n: Int, mains: Int?) = List(n) { mains }

    @Test
    fun `flicker counts once enough frames in a row agree`() {
        assertNull(feed(frames(FLICKER_FRAMES - 1, 60)).reported)
        assertEquals(60, feed(frames(FLICKER_FRAMES, 60)).reported)
    }

    @Test
    fun `the flicker report starts over after a frame without flicker or with the other grid's`() {
        val almost = frames(FLICKER_FRAMES - 1, 50)
        assertNull(feed(almost + listOf(null, 50)).reported)
        assertNull(feed(almost + listOf(60, 50)).reported)
        assertEquals(FlickerRun(60, 1), feed(almost + 60))
    }

    @Test
    fun `countries map to their grid, none to none`() {
        assertEquals(50, countryMainsHz("ch"))
        assertEquals(60, countryMainsHz("US"))
        assertEquals(60, countryMainsHz("jp"))
        assertNull(countryMainsHz(null))
        assertNull(countryMainsHz(""))
    }
}
