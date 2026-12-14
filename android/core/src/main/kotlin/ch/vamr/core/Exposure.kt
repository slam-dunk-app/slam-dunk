package ch.vamr.core

/**
 * The exposure (design/behaviour.md, "Exposure"): the port of design/src/core/exposure.ts.
 *
 * Either the phone's own auto-exposure decides (Automatic exposure, and At start, which fixes what
 * it picked when recording starts), or the app holds an exposure time and picks the ISO, fixed
 * when recording starts. Who decides also decides which frame rates are possible.
 */
val EXPOSURE_TIMES = listOf(5, 10, 20)

/** A segment of the control: At start (the phone picks it then), or a time in ms. */
sealed interface ExposureChoice {
    data object AtStart : ExposureChoice

    data class Time(val ms: Int) : ExposureChoice {
        init {
            require(ms in EXPOSURE_TIMES) { "no exposure time $ms" }
        }
    }

    companion object {
        val ALL: List<ExposureChoice> = listOf(AtStart) + EXPOSURE_TIMES.map(::Time)

        /** "start", "5", "10" or "20" (a tap target's argument, a stored setting); null otherwise. */
        fun parse(v: String): ExposureChoice? = ALL.firstOrNull { it.key == v }
    }
}

/** "start" or the time in ms: how a choice is stored and named in scenarios. */
val ExposureChoice.key: String
    get() = when (this) {
        ExposureChoice.AtStart -> "start"
        is ExposureChoice.Time -> ms.toString()
    }

data class ExposureSetting(
    /** The phone's auto-exposure, adjusting throughout. */
    val auto: Boolean = false,
    /** Used while [auto] is off; kept while it's on, so it comes back with it. */
    val choice: ExposureChoice = ExposureChoice.Time(10),
)

/** The choice that applies: a time needs manual exposure; without it, At start. */
fun choiceInUse(setting: ExposureSetting, manual: Boolean): ExposureChoice =
    if (manual) setting.choice else ExposureChoice.AtStart

/** The phone's auto-exposure runs the camera (and so decides the frame rates possible). */
fun phoneExposes(setting: ExposureSetting, manual: Boolean): Boolean =
    setting.auto || choiceInUse(setting, manual) == ExposureChoice.AtStart

/** A time chosen that the camera can't do (no manual exposure), else null. */
fun unavailableExposure(setting: ExposureSetting, manual: Boolean): ExposureChoice.Time? =
    (setting.choice as? ExposureChoice.Time)?.takeIf { !manual }

/** The longest exposure that fits in a frame at [fps], with room for the sensor to read out. */
fun maxExposureMs(fps: Int): Double = 900.0 / fps
