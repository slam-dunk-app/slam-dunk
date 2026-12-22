package io.github.slam_dunk_app.core

/**
 * Which frame rate the camera records at (design/behaviour.md, "Frame rate"): the port of
 * design/src/core/frame-rate.ts.
 *
 * The setting is what the user asked for: automatic, or one rate. It never changes on its own.
 * What is used follows from it and the rates possible: those the camera can do that fit the
 * exposure time (see Exposure.kt). Automatic takes the fastest of them; a manual choice is used
 * where possible, else the first possible rate in its fallback order.
 */
val FRAME_RATES = listOf(10, 15, 30, 60)

sealed interface FrameRateSetting {
    data object Auto : FrameRateSetting

    data class Manual(val fps: Int) : FrameRateSetting {
        init {
            require(fps in FRAME_RATES) { "no frame rate $fps" }
        }
    }
}

/** Every rate, in the order they're tried for [wanted]: itself, the lower ones down, then up. */
fun fallbackOrder(wanted: Int): List<Int> =
    listOf(wanted) + FRAME_RATES.filter { it < wanted }.reversed() + FRAME_RATES.filter { it > wanted }

/**
 * The rate recorded at, from the rates [possible]: the fastest for automatic, else the first in
 * the choice's fallback order. Null if none is possible.
 */
fun rateInUse(setting: FrameRateSetting, possible: List<Int>): Int? = when (setting) {
    FrameRateSetting.Auto -> FRAME_RATES.lastOrNull { it in possible }
    is FrameRateSetting.Manual -> fallbackOrder(setting.fps).firstOrNull { it in possible }
}

/** A manual choice that isn't possible: the chosen rate, else null. */
fun unavailableChoice(setting: FrameRateSetting, possible: List<Int>): Int? =
    (setting as? FrameRateSetting.Manual)?.fps?.takeIf { it !in possible }

/**
 * A manual rate as stored by an earlier version, as it is now: 25 and 50 fps are gone, and
 * become 30 and 60. Null for anything that isn't a rate.
 */
fun migrateFrameRate(stored: Int): Int? =
    when (stored) {
        25 -> 30
        50 -> 60
        else -> stored
    }.takeIf { it in FRAME_RATES }
