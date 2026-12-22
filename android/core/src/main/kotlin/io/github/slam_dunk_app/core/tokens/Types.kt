package io.github.slam_dunk_app.core.tokens

/** An sRGB colour with alpha, as 0xRRGGBBAA (the tokens' canonical "#rrggbbaa"). */
@JvmInline
value class Rgba(val rgba: Long) {
    val red: Float get() = ((rgba ushr 24) and 0xff) / 255f
    val green: Float get() = ((rgba ushr 16) and 0xff) / 255f
    val blue: Float get() = ((rgba ushr 8) and 0xff) / 255f
    val alpha: Float get() = (rgba and 0xff) / 255f

    /** As Android's 0xAARRGGBB. */
    val argb: Int get() = (((rgba and 0xff) shl 24) or (rgba ushr 8)).toInt()

    /** "#rrggbbaa". */
    val hex: String get() = "#%08x".format(rgba)
}

/** A cubic Bézier easing curve from (0, 0) to (1, 1), as in CSS. */
data class Bezier(val x1: Double, val y1: Double, val x2: Double, val y2: Double)

/** A timed transition: duration and delay in ms. */
data class Transition(val durationMs: Double, val delayMs: Double, val easing: Bezier)

/** Lengths in dp. */
data class Shadow(val color: Rgba, val offsetX: Double, val offsetY: Double, val blur: Double, val spread: Double)

/** Sizes in dp (sp for the font size); lineHeight relative to the font size. */
data class Typography(
    val fontFamily: String,
    val fontSize: Double,
    val fontWeight: Double,
    val letterSpacing: Double,
    val lineHeight: Double,
)
