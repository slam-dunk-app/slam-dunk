package ch.vamr.core

/**
 * The local power grid (design/behaviour.md, "Power grid"): the port of design/src/core/grid.ts.
 *
 * Lights on the grid flicker at twice its frequency: 100 Hz on a 50 Hz grid, 120 Hz on a 60 Hz
 * one. An exposure of whole flicker periods catches the same amount of light in every row, so no
 * bands show (see Exposure.kt). The setting is what the user asked for: automatic (the grid
 * guessed from the country), or one grid.
 */
val GRIDS = listOf(50, 60)

sealed interface GridSetting {
    data object Auto : GridSetting

    data class Set(val mainsHz: Int) : GridSetting {
        init {
            require(mainsHz in GRIDS) { "no power grid $mainsHz" }
        }
    }
}

/** The grid the app goes by: the one set, else the one guessed. */
fun gridInUse(setting: GridSetting, guessed: Int): Int = when (setting) {
    GridSetting.Auto -> guessed
    is GridSetting.Set -> setting.mainsHz
}

/** One period of the lights' flicker, in ms: 10 on a 50 Hz grid, 8.33… on a 60 Hz one. */
fun flickerPeriodMs(mainsHz: Int): Double = 1000.0 / (2 * mainsHz)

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
