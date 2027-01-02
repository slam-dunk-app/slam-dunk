package io.github.slam_dunk_app.slamdunk.ui

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.PathParser
import androidx.core.graphics.createBitmap
import io.github.slam_dunk_app.core.AppState
import io.github.slam_dunk_app.core.DropId
import io.github.slam_dunk_app.core.Overall
import io.github.slam_dunk_app.core.Stage
import io.github.slam_dunk_app.core.calibrationCount
import io.github.slam_dunk_app.core.drop
import io.github.slam_dunk_app.core.formatTimer
import io.github.slam_dunk_app.core.iconOpacity
import io.github.slam_dunk_app.core.overall
import io.github.slam_dunk_app.core.pageOpen
import io.github.slam_dunk_app.core.parent
import io.github.slam_dunk_app.core.shutterEnabled
import io.github.slam_dunk_app.core.shutterLook
import io.github.slam_dunk_app.core.tokens.Rgba
import io.github.slam_dunk_app.core.tokens.Shadow
import io.github.slam_dunk_app.core.tokens.Tokens
import io.github.slam_dunk_app.slamdunk.ui.gl.GlassRenderer.Sprite
import kotlin.math.ceil

/**
 * What moves with the drops, drawn by the glass renderer in the same frame as the glass: the
 * drops' icons, the status dot, the record disc and the timer. (Drawn by the views on top, they
 * reached the screen a frame or two after the glass and visibly trailed their drops.)
 *
 * Positions follow design/src/render/ui/screen.ts, `frame`. All lengths in dp.
 */
class Sprites(private val density: Float, private val fontScale: Float) {
    private val icons = HashMap<String, Bitmap>()
    private var timerText = ""
    private var timerBitmap: Bitmap? = null

    fun build(s: AppState, stage: Stage, now: Double, reducedMotion: Boolean): List<Sprite> {
        val out = ArrayList<Sprite>()
        val origin = if (s.pageOpen()) s.page?.id?.drop() else null
        val level = overall(s)
        for (id in listOf(DropId.STATUS, DropId.RECORDINGS, DropId.SETTINGS)) {
            val resting = if (id == DropId.STATUS) Tokens.size.drop.status else Tokens.size.drop.side
            val box = stage.drop(id)
            val alpha = iconOpacity(box, resting).toFloat()
            if (alpha <= 0f) continue
            val icon = when {
                // On a submenu the drop leads back to the page it belongs to.
                origin == id -> if (s.page?.id?.parent != null) Icon.BACK else Icon.CLOSE
                id == DropId.STATUS -> Icon.STATUS
                id == DropId.RECORDINGS -> Icon.RECORDINGS
                else -> Icon.SETTINGS
            }
            out += icon(icon, box.x, box.y, alpha)
            if (id == DropId.STATUS && origin != id && level != Overall.OK) {
                // The problem dot, at the icon's top right (space.statusDot: CSS right and top).
                val size = Tokens.size.icon.drop
                val dot = Tokens.size.statusDot
                val color = if (level == Overall.WARNING) Tokens.color.status.warning else Tokens.color.status.error
                out += shape(color, box.x + size / 2 - dot - Tokens.space.statusDot.right, box.y - size / 2 + Tokens.space.statusDot.top, dot, dot, dot / 2, alpha)
            }
        }

        val shutter = stage.drop(DropId.SHUTTER)
        val opacity = iconOpacity(shutter, Tokens.size.drop.shutter) * if (s.shutterEnabled()) 1.0 else Tokens.opacity.disabledShutter
        if (opacity > 0) {
            val look = shutterLook(shutter)
            val left = shutter.x - shutter.w / 2
            val top = shutter.y - shutter.h / 2
            val d = look.disc
            out += shape(Tokens.color.record, left + d.x - d.size / 2, top + d.y - d.size / 2, d.size, d.size, d.radius, opacity.toFloat())
            val timerAlpha = (look.timerOpacity * opacity).toFloat()
            // The pill of a recording shows its time; that of a calibration, its views.
            val calibrating = s.calibrating
            val since = s.recording?.startedAt ?: calibrating?.startedAt
            if (timerAlpha > 0 && since != null) {
                val elapsed = now - since
                val dim = elapsed % Tokens.motion.blink.period >= Tokens.motion.blink.period / 2 && !reducedMotion
                val dot = Tokens.size.timer.dot
                val x = left + Tokens.size.timer.inset
                out += shape(Tokens.color.record, x, shutter.y - dot / 2, dot, dot, dot / 2, timerAlpha * if (dim) Tokens.opacity.blinkDim.toFloat() else 1f)
                val text = timer(calibrating?.let { calibrationCount(it, now) } ?: formatTimer(elapsed))
                val w = text.width / density
                val h = text.height / density
                out += Sprite.Image("timer", timerText, { text }, x + dot + Tokens.size.timer.gap - TEXT_MARGIN, shutter.y - h / 2, w.toDouble(), h.toDouble(), timerAlpha)
            }
        }
        return out
    }

    private fun shape(c: Rgba, x: Double, y: Double, w: Double, h: Double, radius: Double, alpha: Float) =
        Sprite.Shape(floatArrayOf(c.red, c.green, c.blue, c.alpha), x, y, w, h, radius, alpha)

    /** An icon at the drop size, with the icon shadow, centred on (cx, cy). */
    private fun icon(icon: Icon, cx: Double, cy: Double, alpha: Float): Sprite {
        val bitmap = icons.getOrPut(icon.name) { iconBitmap(icon) }
        val w = bitmap.width / density.toDouble()
        val h = bitmap.height / density.toDouble()
        return Sprite.Image(icon.name, icon.name, { bitmap }, cx - w / 2, cy - h / 2, w, h, alpha)
    }

    private fun iconBitmap(icon: Icon): Bitmap {
        val size = Tokens.size.icon.drop
        val shadow = Tokens.shadow.icon
        val margin = shadowMargin(shadow)
        val px = ceil((size + 2 * margin) * density).toInt()
        val bitmap = createBitmap(px, px)
        val canvas = Canvas(bitmap)
        val scale = (size * density / 24).toFloat()
        val paths = icon.paths.map { PathParser.createPathFromPathData(it) }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = Tokens.size.icon.dropStroke.toFloat()
        }
        canvas.translate((margin * density).toFloat(), (margin * density).toFloat())
        canvas.scale(scale, scale)
        // The shadow: the same strokes, blurred and offset.
        paint.color = shadow.color.argb
        val blur = cssBlur((shadow.blur * density).toFloat()) / scale
        if (blur > 0) paint.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        canvas.save()
        canvas.translate((shadow.offsetX * density).toFloat() / scale, (shadow.offsetY * density).toFloat() / scale)
        for (p in paths) canvas.drawPath(p, paint)
        canvas.restore()
        paint.maskFilter = null
        paint.color = Tokens.color.text.primary.argb
        for (p in paths) canvas.drawPath(p, paint)
        return bitmap
    }

    /** The timer text in its typography, with the text shadow; redrawn when it changes. */
    private fun timer(text: String): Bitmap {
        timerBitmap?.let { if (text == timerText) return it }
        val t = Tokens.typography.timer
        val shadow = Tokens.shadow.text
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, t.fontWeight.toInt(), false)
            textSize = (t.fontSize * density * fontScale).toFloat()
            letterSpacing = (t.letterSpacing / t.fontSize).toFloat()
            fontFeatureSettings = "tnum"
            color = Tokens.color.text.primary.argb
            setShadowLayer(cssBlur((shadow.blur * density).toFloat()), (shadow.offsetX * density).toFloat(), (shadow.offsetY * density).toFloat(), shadow.color.argb)
        }
        val margin = (TEXT_MARGIN * density).toFloat()
        val height = (t.fontSize * t.lineHeight * density * fontScale).toFloat()
        val bitmap = createBitmap(ceil(paint.measureText(text) + 2 * margin).toInt(), ceil(height + 2 * margin).toInt())
        val fm = paint.fontMetrics
        val baseline = margin + height / 2 - (fm.ascent + fm.descent) / 2
        Canvas(bitmap).drawText(text, margin, baseline, paint)
        timerText = text
        timerBitmap = bitmap
        return bitmap
    }

    private fun shadowMargin(s: Shadow) = s.blur + maxOf(kotlin.math.abs(s.offsetX), kotlin.math.abs(s.offsetY)) + 1

    private companion object {
        /** Room around the timer text for its shadow, in dp. */
        const val TEXT_MARGIN = 6.0
    }
}
