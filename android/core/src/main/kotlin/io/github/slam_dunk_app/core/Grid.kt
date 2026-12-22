package io.github.slam_dunk_app.core

/**
 * The local power grid (design/behaviour.md, "Power grid"): the port of design/src/core/grid.ts.
 *
 * Lights on the grid flicker at twice its frequency: 100 Hz on a 50 Hz grid, 120 Hz on a 60 Hz
 * one. An exposure of whole flicker periods catches the same amount of light in every row, so no
 * bands show (see Exposure.kt). The setting is what the user asked for: automatic (the grid
 * guessed, see [guessGrid]), or one grid.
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

/** Where the grid guessed comes from: the camera's report, the country, or neither. */
enum class GridSource(val key: String) { CAMERA("camera"), COUNTRY("country"), DEFAULT("default") }

data class GridGuess(val mainsHz: Int, val source: GridSource)

/**
 * The grid guessed: the one the camera reports, else the country's grid, else 50 Hz, as in most of
 * the world (behaviour.md, "Power grid"). The camera's report is taken as it is: on some phones it
 * is no measurement (a Pixel 9a reports 50 Hz in the dark too). Once reported, it stays until the
 * camera reports the other.
 */
fun guessGrid(camera: Int?, country: Int?): GridGuess = when {
    camera != null -> GridGuess(camera, GridSource.CAMERA)
    country != null -> GridGuess(country, GridSource.COUNTRY)
    else -> GridGuess(50, GridSource.DEFAULT)
}

/** Frames in a row that must report the same flicker before it counts: half a second at 30 fps. */
const val FLICKER_FRAMES = 15

/** The frames in a row that reported one grid's flicker; none after a frame without. */
data class FlickerRun(val mainsHz: Int?, val frames: Int) {
    /** The run after a frame that reported [seen]: the grid whose flicker it found, or null for none. */
    fun next(seen: Int?): FlickerRun = when (seen) {
        null -> NONE
        mainsHz -> FlickerRun(seen, frames + 1)
        else -> FlickerRun(seen, 1)
    }

    /** The grid this run reported, once it is long enough; else null. */
    val reported: Int? get() = if (frames >= FLICKER_FRAMES) mainsHz else null

    companion object {
        val NONE = FlickerRun(null, 0)
    }
}

/**
 * Mains frequency of the power grid in a country (ISO 3166 alpha-2, any case), as far as one
 * frequency fits it: 50 Hz for countries not on 60 Hz, as in most of the world; null without a
 * country. Japan is split (the east is on 50 Hz); one guess for the whole country.
 */
fun countryMainsHz(country: String?): Int? = when {
    country == null || country.length != 2 -> null
    country.uppercase() in SIXTY_HZ -> 60
    else -> 50
}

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
