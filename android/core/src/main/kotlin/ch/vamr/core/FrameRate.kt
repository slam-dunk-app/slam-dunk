package ch.vamr.core

/**
 * Which frame rate the camera records at (design/behaviour.md, "Frame rate"): the port of
 * design/src/core/frame-rate.ts.
 *
 * The setting is what the user asked for: automatic, or one rate. It never changes on its own.
 * What is used follows from it, the rates the camera can do and the local power grid: the first
 * rate the camera can do in the wanted rate's fallback order.
 */
val FRAME_RATES = listOf(10, 25, 30, 50, 60)

sealed interface FrameRateSetting {
    data object Auto : FrameRateSetting

    data class Manual(val fps: Int) : FrameRateSetting {
        init {
            require(fps in FRAME_RATES) { "no frame rate $fps" }
        }
    }
}

/** High (50, 60), middle (25, 30), low (10). */
private fun tier(r: Int) = if (r >= 50) 2 else if (r >= 25) 1 else 0

/** The grid (mains Hz) a rate divides the flicker of evenly; 10 divides both and belongs to neither. */
private fun family(r: Int): Int? = if (r == 10) null else if (r % 25 == 0) 50 else 60

/** The rate automatic wants: the high rate of the local grid. */
fun autoRate(mainsHz: Int) = if (mainsHz == 60) 60 else 50

/** The rate the setting asks for. */
fun wantedRate(setting: FrameRateSetting, mainsHz: Int) = when (setting) {
    FrameRateSetting.Auto -> autoRate(mainsHz)
    is FrameRateSetting.Manual -> setting.fps
}

/**
 * Every rate, in the order they're tried when [wanted] isn't available: by tier distance, the
 * higher tier first where two are equally far, then the wanted rate's grid family (the local
 * grid's for 10). [wanted] itself comes first.
 */
fun fallbackOrder(wanted: Int, mainsHz: Int): List<Int> {
    val grid = family(wanted) ?: mainsHz
    return FRAME_RATES.sortedWith(
        compareBy<Int>(
            { if (it == wanted) 0 else 1 },
            { Math.abs(tier(it) - tier(wanted)) },
            { if (tier(it) > tier(wanted)) 0 else 1 },
            { if (family(it) == grid) 0 else 1 },
        ),
    )
}

/** The rate recorded at: the first in the fallback order the camera can do. Null if none. */
fun rateInUse(setting: FrameRateSetting, available: List<Int>, mainsHz: Int): Int? =
    fallbackOrder(wantedRate(setting, mainsHz), mainsHz).firstOrNull { it in available }

/** A manual choice the camera can't do: the chosen rate, else null. */
fun unavailableChoice(setting: FrameRateSetting, available: List<Int>): Int? =
    (setting as? FrameRateSetting.Manual)?.fps?.takeIf { it !in available }

/**
 * Mains frequency of the power grid in a country (ISO 3166 alpha-2, any case), as far as one
 * frequency fits it; 50 Hz for unknown or missing countries, as in most of the world. Japan is
 * split (the east is on 50 Hz); one guess for the whole country.
 */
fun mainsHz(country: String?): Int = if (country?.uppercase() in SIXTY_HZ) 60 else 50

private val SIXTY_HZ = setOf(
    // North and Central America, the Caribbean on 60 Hz.
    "US", "CA", "MX", "GT", "BZ", "SV", "HN", "NI", "CR", "PA", "CU", "DO", "HT", "PR", "BS", "BM",
    "TT", "VI", "AG", "KN", "VG", "KY", "TC", "AW", "MS",
    // South America.
    "BR", "CO", "VE", "PE", "EC", "GY", "SR",
    // Asia and the Pacific.
    "KR", "TW", "PH", "JP", "SA", "GU", "AS", "MP", "FM", "MH", "PW",
    // Africa.
    "LR",
)
