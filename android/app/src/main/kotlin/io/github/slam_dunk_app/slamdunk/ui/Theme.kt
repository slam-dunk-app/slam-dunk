package io.github.slam_dunk_app.slamdunk.ui

import android.graphics.BlurMaskFilter
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow as ComposeShadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.PathParser
import io.github.slam_dunk_app.core.IconName
import io.github.slam_dunk_app.core.tokens.Rgba
import io.github.slam_dunk_app.core.tokens.Shadow
import io.github.slam_dunk_app.core.tokens.Tokens
import io.github.slam_dunk_app.core.tokens.Typography

/** Turns tokens into Compose values. Lengths in the tokens are dp. */
val Rgba.color: Color
    get() = Color(red, green, blue, alpha)

val Double.dp: Dp
    get() = toFloat().dp

/** A text style from a typography token, with the platform's UI font for "system-ui". */
fun Typography.style(color: Color = Tokens.color.text.primary.color, shadow: Shadow? = null, density: Density? = null): TextStyle =
    TextStyle(
        color = color,
        fontFamily = FontFamily.Default,
        fontSize = fontSize.sp,
        fontWeight = FontWeight(fontWeight.toInt()),
        letterSpacing = letterSpacing.sp,
        lineHeight = (fontSize * lineHeight).sp,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        shadow = if (shadow != null && density != null) {
            with(density) {
                ComposeShadow(shadow.color.color, Offset(shadow.offsetX.dp.toPx(), shadow.offsetY.dp.toPx()), cssBlur(shadow.blur.dp.toPx()))
            }
        } else {
            null
        },
    )

/** The design's text shadow on pages and the timer, so text holds on bright scenes. */
@Composable
fun Typography.onFeed(color: Color = Tokens.color.text.primary.color): TextStyle =
    style(color, Tokens.shadow.text, LocalDensity.current)

fun IconName.icon(): Icon = Icon.valueOf(name)

/**
 * One of the design's icons: 24-unit outline paths, stroked in [color] with round caps and joins
 * at [stroke] units, scaled to [size]. [shadow] draws the icon shadow (drops on the feed).
 */
@Composable
fun DesignIcon(icon: Icon, size: Double, stroke: Double, color: Color, modifier: Modifier = Modifier, shadow: Shadow? = null) {
    val paths = remember(icon) { icon.paths.map { PathParser.createPathFromPathData(it) } }
    val density = LocalDensity.current
    Canvas(modifier.size(size.dp)) {
        val scale = this.size.width / 24f
        drawIconPaths(paths, scale, (stroke * scale).toFloat(), color, shadow, density)
    }
}

private fun DrawScope.drawIconPaths(paths: List<android.graphics.Path>, scale: Float, strokePx: Float, color: Color, shadow: Shadow?, density: Density) {
    val canvas = drawContext.canvas.nativeCanvas
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = strokePx / scale
    }
    canvas.save()
    canvas.scale(scale, scale)
    if (shadow != null) {
        with(density) {
            paint.color = shadow.color.argb
            val blur = cssBlur(shadow.blur.dp.toPx()) / scale
            if (blur > 0) paint.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
            canvas.save()
            canvas.translate(shadow.offsetX.dp.toPx() / scale, shadow.offsetY.dp.toPx() / scale)
            for (p in paths) canvas.drawPath(p, paint)
            canvas.restore()
            paint.maskFilter = null
        }
    }
    paint.color = android.graphics.Color.argb(color.alpha, color.red, color.green, color.blue)
    for (p in paths) canvas.drawPath(p, paint)
    canvas.restore()
}

/**
 * CSS blur radii (box-shadow, text-shadow, drop-shadow) are twice the Gaussian's standard
 * deviation; Android's shadow and blur radii map to σ = 0.57735 r + 0.5.
 */
fun cssBlur(px: Float): Float = ((px / 2 - 0.5f) / 0.57735f).coerceAtLeast(0f)

/** A soft shadow behind a rounded rectangle filled with [fill], from a shadow token (cards). */
fun Modifier.tokenShadow(shadow: Shadow, radius: Dp, fill: Color): Modifier = drawBehind {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.argb(fill.alpha, fill.red, fill.green, fill.blue)
        setShadowLayer(cssBlur(shadow.blur.dp.toPx()).coerceAtLeast(0.01f), shadow.offsetX.dp.toPx(), shadow.offsetY.dp.toPx(), shadow.color.argb)
    }
    val r = radius.toPx()
    drawContext.canvas.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, r, r, paint)
}

/**
 * Every control takes taps from at least `size.touchTarget` around its centre (behaviour.md,
 * Accessibility). Compose already widens the hit area of small clickables to the view
 * configuration's minimum touch target; this sets that minimum from the token.
 */
@Composable
fun TouchTargets(content: @Composable () -> Unit) {
    val base = LocalViewConfiguration.current
    val target = Tokens.size.touchTarget.dp
    val config = remember(base) {
        object : ViewConfiguration by base {
            override val minimumTouchTargetSize = DpSize(target, target)
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides config, content = content)
}
