package io.github.slam_dunk_app.core

/**
 * The exposure (design/behaviour.md, "Exposure"): the port of design/src/core/exposure.ts.
 *
 * Either the phone's own auto-exposure decides (Adaptive, and Locked, which fixes what it picked
 * when recording starts), or the app holds an exposure time and picks the ISO, fixed
 * when recording starts. The times are whole periods of the lights' flicker on the grid in use
 * (Grid.kt), so they show no banding. Who decides also decides which frame rates are possible,
 * and a time decides which fit ([fitsFrame]).
 */
/** The times offered, in flicker periods: 10 and 20 ms on a 50 Hz grid, 8.3 and 16.7 on 60 Hz. */
val EXPOSURE_PERIODS = listOf(1, 2)

/**
 * A segment of the control, and the setting: Adaptive (the phone's auto-exposure, adjusting
 * throughout), Locked (the same, fixed when recording starts; stored as "start"), or a time in
 * flicker periods.
 */
sealed interface ExposureChoice {
    data object Adaptive : ExposureChoice

    data object AtStart : ExposureChoice

    data class Periods(val n: Int) : ExposureChoice {
        init {
            require(n in EXPOSURE_PERIODS) { "no exposure of $n periods" }
        }
    }

    companion object {
        val ALL: List<ExposureChoice> = listOf(Adaptive, AtStart) + EXPOSURE_PERIODS.map(::Periods)

        /** The default: one flicker period. */
        val DEFAULT: ExposureChoice = Periods(1)

        /** "adaptive", "start", "1" or "2" (a tap target's argument, a stored setting); null otherwise. */
        fun parse(v: String): ExposureChoice? = ALL.firstOrNull { it.key == v }

        /**
         * A choice as stored by this or an earlier version, which stored times in ms: 5 and 10 ms
         * become one period, 20 ms two. Null for anything else.
         */
        fun migrate(stored: String): ExposureChoice? = parse(stored) ?: when (stored) {
            "5", "10" -> Periods(1)
            "20" -> Periods(2)
            else -> null
        }

        /**
         * The setting as stored: the choice, or, from versions with an Automatic exposure switch
         * ([legacyAuto] its stored state), Adaptive where the switch was on.
         */
        fun load(stored: String?, legacyAuto: Boolean?): ExposureChoice {
            if (legacyAuto == true) return Adaptive
            return stored?.let(::migrate) ?: DEFAULT
        }
    }
}

/** "adaptive", "start" or the number of periods: how a choice is stored and named in scenarios. */
val ExposureChoice.key: String
    get() = when (this) {
        ExposureChoice.Adaptive -> "adaptive"
        ExposureChoice.AtStart -> "start"
        is ExposureChoice.Periods -> n.toString()
    }

/** The choice that applies: a time needs manual exposure; without it, Locked. */
fun choiceInUse(setting: ExposureChoice, manual: Boolean): ExposureChoice =
    if (setting is ExposureChoice.Periods && !manual) ExposureChoice.AtStart else setting

/** The phone's auto-exposure runs the camera (and so decides the frame rates possible). */
fun phoneExposes(setting: ExposureChoice, manual: Boolean): Boolean =
    choiceInUse(setting, manual) !is ExposureChoice.Periods

/** A time chosen that the camera can't do (no manual exposure), else null. */
fun unavailableExposure(setting: ExposureChoice, manual: Boolean): ExposureChoice.Periods? =
    (setting as? ExposureChoice.Periods)?.takeIf { !manual }

/** A time in ms: whole flicker periods of the grid. */
fun exposureMs(c: ExposureChoice.Periods, mainsHz: Int): Double = c.n * flickerPeriodMs(mainsHz)

/** The exposure time the app holds, in ms; null where the phone's auto-exposure decides. */
fun heldExposureMs(setting: ExposureChoice, manual: Boolean, mainsHz: Int): Double? =
    (choiceInUse(setting, manual) as? ExposureChoice.Periods)?.let { exposureMs(it, mainsHz) }

/** The longest exposure that fits in a frame at [fps], with room for the sensor to read out. */
fun maxExposureMs(fps: Int): Double = 900.0 / fps

/** An exposure of [ms] fits a frame at [fps] (null, no time held, fits any). */
fun fitsFrame(ms: Double?, fps: Int): Boolean = ms == null || ms <= maxExposureMs(fps) + 1e-9

/**
 * The rates of [rates] an exposure of [ms] fits. Where it fits none, all of them: the camera then
 * shortens the time to fit, rather than not record.
 */
fun ratesFitting(rates: List<Int>, ms: Double?): List<Int> =
    rates.filter { fitsFrame(ms, it) }.ifEmpty { rates }

/** A time as the app writes it, to a tenth of a ms: "10", "8.3", "16.7". */
fun formatMs(ms: Double): String {
    val tenths = Math.round(ms * 10)
    return if (tenths % 10 == 0L) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
}
