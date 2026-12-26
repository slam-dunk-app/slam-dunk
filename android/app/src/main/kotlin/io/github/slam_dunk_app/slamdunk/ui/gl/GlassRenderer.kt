package io.github.slam_dunk_app.slamdunk.ui.gl

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.util.Log
import io.github.slam_dunk_app.core.Backdrop
import io.github.slam_dunk_app.core.Box
import io.github.slam_dunk_app.core.Kernel
import io.github.slam_dunk_app.core.tokens.Rgba
import io.github.slam_dunk_app.core.tokens.Tokens
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the camera feed and the liquid glass drops with OpenGL ES 3, using the design's own shaders
 * (design/src/render/gl, copied into the assets at build time) unchanged, as the mock's
 * glass.ts does with WebGL 2.
 *
 * Per frame: the camera image (an external texture) is first copied upright into a regular
 * texture, the "feed" (the one Android-specific pass). From there on it's the mock's pipeline: the
 * feed is drawn small, blurred twice (frost, backdrop), and glass.frag composes the screen.
 */
class GlassRenderer(private val assets: AssetManager, private val density: Float) : GLSurfaceView.Renderer {
    /** What to draw: set from the UI thread every frame, read on the GL thread. */
    class Frame(val drops: List<Box>, val backdrop: Backdrop, val sprites: List<Sprite> = emptyList())

    /** Something drawn over the glass, moving with it: top-left x, y, width, height in dp. */
    sealed interface Sprite {
        val x: Double
        val y: Double
        val w: Double
        val h: Double
        val alpha: Float

        /** A bitmap (premultiplied), cached per [slot] and uploaded again when [content] changes. */
        class Image(val slot: String, val content: String, val bitmap: () -> Bitmap, override val x: Double, override val y: Double, override val w: Double, override val h: Double, override val alpha: Float) : Sprite

        /** A filled rounded rectangle; [rgba] not premultiplied. */
        class Shape(val rgba: FloatArray, override val x: Double, override val y: Double, override val w: Double, override val h: Double, val radius: Double, override val alpha: Float) : Sprite
    }

    @Volatile
    var frame: Frame = Frame(emptyList(), Backdrop(0.0, 0.0))

    private lateinit var sprite: Program
    private val spriteTextures = HashMap<String, Pair<String, Int>>()

    /** Called on the GL thread when the camera can start streaming into [SurfaceTexture]. */
    var onCameraTexture: ((SurfaceTexture) -> Unit)? = null

    /** Called when the renderer can't run (shaders failed): the UI falls back. */
    var onFailure: ((Throwable) -> Unit)? = null

    /** A still picture instead of the camera (scenario mode). Set before the surface exists. */
    @Volatile
    var still: Bitmap? = null

    @Volatile
    private var cameraFrames = 0

    @Volatile
    var showFeed: Boolean = true

    /** How much larger than the screen the feed is drawn (the mock's photo: 1.08). */
    @Volatile
    var overscan: Float = 1f

    /** Draw the whole feed, as large as fits, instead of filling the screen with it (while calibrating). */
    @Volatile
    var wholeFeed: Boolean = false

    private var cameraTexture = 0
    private var surfaceTexture: SurfaceTexture? = null
    private val transform = FloatArray(16)
    private var cameraSize = 0 to 0

    private lateinit var oes: Program
    private lateinit var feed: Program
    private lateinit var blur: Program
    private lateinit var glass: Program
    private var vertexBuffer = 0

    private var feedTexture = 0
    private var feedFramebuffer = 0
    private var feedSize = 0 to 0
    private var feedReady = false
    private var stillUploaded: Bitmap? = null

    private var targets: Map<String, Target>? = null
    private var frostKernel = Kernel.gaussian(0.0)
    private var backdropKernel = Kernel.gaussian(0.0)
    private var widthPx = 0
    private var heightPx = 0
    private var failed = false

    private class Program(val id: Int, val uniforms: Map<String, Int>) {
        operator fun get(name: String) = uniforms[name] ?: -1
    }

    private class Target(val texture: Int, val framebuffer: Int, val width: Int, val height: Int)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
            val vertex = shader("fullscreen.vert.glsl")
            oes = program(vertex, OES_FRAGMENT, listOf("uCamera", "uTransform", "uTarget"))
            feed = program(vertex, shader("feed.frag.glsl"), listOf("uSize", "uTarget", "uFeed", "uFeedRect", "uFeedOn", "uOffTop", "uOffBottom"))
            blur = program(vertex, shader("blur.frag.glsl"), listOf("uSource", "uTarget", "uStep", "uTaps", "uOffsets", "uWeights"))
            glass = program(vertex, shader("glass.frag.glsl"), GLASS_UNIFORMS)
            sprite = program(vertex, SPRITE_FRAGMENT, listOf("uSize", "uScale", "uRect", "uTexture", "uMode", "uColor", "uRadius", "uAlpha"))
            spriteTextures.clear()
            val ids = IntArray(1)
            GLES30.glGenBuffers(1, ids, 0)
            vertexBuffer = ids[0]
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vertexBuffer)
            val data = floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)
            val buf = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(data).apply { position(0) }
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, buf, GLES30.GL_STATIC_DRAW)
            for (p in listOf(oes, feed, blur, glass, sprite)) {
                val location = GLES30.glGetAttribLocation(p.id, "aPosition")
                GLES30.glEnableVertexAttribArray(location)
                GLES30.glVertexAttribPointer(location, 2, GLES30.GL_FLOAT, false, 0, 0)
            }
            setConstants()

            // The camera streams into an external texture.
            GLES30.glGenTextures(1, ids, 0)
            cameraTexture = ids[0]
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            feedTexture = texture(mipmaps = true)
            GLES30.glGenFramebuffers(1, ids, 0)
            feedFramebuffer = ids[0]
            feedReady = false
            stillUploaded = null
            targets = null
            if (still == null) {
                val st = SurfaceTexture(cameraTexture)
                st.setOnFrameAvailableListener { cameraFrames++; requestRender?.invoke() }
                surfaceTexture?.release()
                surfaceTexture = st
                onCameraTexture?.invoke(st)
            }
            failed = false
        } catch (t: Throwable) {
            Log.e(TAG, "glass renderer failed", t)
            failed = true
            onFailure?.invoke(t)
        }
    }

    /** Asks the view for a frame (set by the view). */
    var requestRender: (() -> Unit)? = null

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        widthPx = width
        heightPx = height
        if (failed) return
        targets?.values?.forEach(::dispose)
        val w = width / density
        val h = height / density
        fun small(k: Int) = ceil(w / k).toInt() to ceil(h / k).toInt()
        val (fw, fh) = small(FROST_DOWNSCALE)
        val (bw, bh) = small(BACKDROP_DOWNSCALE)
        targets = mapOf(
            "feed" to target(fw, fh),
            "frostA" to target(fw, fh),
            "frostB" to target(fw, fh),
            "backA" to target(bw, bh),
            "backB" to target(bw, bh),
        )
        frostKernel = Kernel.gaussian(Tokens.glass.frostBlur / FROST_DOWNSCALE)
        backdropKernel = Kernel.gaussian(Tokens.backdrop.blur / BACKDROP_DOWNSCALE)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (failed) {
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return
        }
        val t = targets ?: return
        updateFeed()
        val f = frame
        val w = widthPx / density
        val h = heightPx / density
        val on = if (feedReady && showFeed) 1f else 0f
        val rect = coverRect(w, h)

        GLES30.glUseProgram(feed.id)
        bindTexture(0, feedTexture)
        GLES30.glUniform1i(feed["uFeed"], 0)
        GLES30.glUniform2f(feed["uSize"], w, h)
        GLES30.glUniform4fv(feed["uFeedRect"], 1, rect, 0)
        GLES30.glUniform1f(feed["uFeedOn"], on)
        drawInto(t.getValue("feed"), feed["uTarget"])

        blurPass(t.getValue("feed"), t.getValue("frostA"), 1f, 0f, frostKernel)
        blurPass(t.getValue("frostA"), t.getValue("frostB"), 0f, 1f, frostKernel)
        blurPass(t.getValue("feed"), t.getValue("backA"), 1f, 0f, backdropKernel)
        blurPass(t.getValue("backA"), t.getValue("backB"), 0f, 1f, backdropKernel)

        GLES30.glUseProgram(glass.id)
        bindTexture(0, feedTexture)
        bindTexture(1, t.getValue("frostB").texture)
        bindTexture(2, t.getValue("backB").texture)
        GLES30.glUniform2f(glass["uSize"], w, h)
        GLES30.glUniform1f(glass["uScale"], density)
        GLES30.glUniform4fv(glass["uFeedRect"], 1, rect, 0)
        GLES30.glUniform1f(glass["uFeedOn"], on)
        GLES30.glUniform1f(glass["uBackdropBlur"], f.backdrop.blur.toFloat())
        GLES30.glUniform1f(glass["uBackdropDim"], f.backdrop.dim.toFloat())
        val drops = FloatArray(4 * MAX_DROPS)
        val count = minOf(MAX_DROPS, f.drops.size)
        for (i in 0 until count) {
            val b = f.drops[i]
            drops[4 * i] = b.x.toFloat()
            drops[4 * i + 1] = b.y.toFloat()
            drops[4 * i + 2] = max(0.0, b.w / 2).toFloat()
            drops[4 * i + 3] = max(0.0, b.h / 2).toFloat()
        }
        GLES30.glUniform1i(glass["uDropCount"], count)
        GLES30.glUniform4fv(glass["uDrops"], MAX_DROPS, drops, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, widthPx, heightPx)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        drawSprites(f.sprites, w, h)
    }

    private fun drawSprites(sprites: List<Sprite>, w: Float, h: Float) {
        if (sprites.isEmpty()) return
        GLES30.glUseProgram(sprite.id)
        GLES30.glUniform2f(sprite["uSize"], w, h)
        GLES30.glUniform1f(sprite["uScale"], density)
        GLES30.glUniform1i(sprite["uTexture"], 0)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        for (s in sprites) {
            if (s.alpha <= 0f || s.w <= 0 || s.h <= 0) continue
            // Only the sprite's pixels (the triangle covers the screen).
            val x0 = Math.floor(s.x * density).toInt()
            val y0 = Math.floor(s.y * density).toInt()
            val x1 = Math.ceil((s.x + s.w) * density).toInt()
            val y1 = Math.ceil((s.y + s.h) * density).toInt()
            GLES30.glScissor(x0, heightPx - y1, x1 - x0, y1 - y0)
            GLES30.glUniform4f(sprite["uRect"], s.x.toFloat(), s.y.toFloat(), s.w.toFloat(), s.h.toFloat())
            GLES30.glUniform1f(sprite["uAlpha"], s.alpha)
            when (s) {
                is Sprite.Image -> {
                    GLES30.glUniform1i(sprite["uMode"], 0)
                    bindTexture(0, spriteTexture(s))
                }
                is Sprite.Shape -> {
                    GLES30.glUniform1i(sprite["uMode"], 1)
                    GLES30.glUniform4fv(sprite["uColor"], 1, s.rgba, 0)
                    GLES30.glUniform1f(sprite["uRadius"], s.radius.toFloat())
                }
            }
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        }
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun spriteTexture(s: Sprite.Image): Int {
        val cached = spriteTextures[s.slot]
        if (cached != null && cached.first == s.content) return cached.second
        val texture = cached?.second ?: texture(mipmaps = false)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, s.bitmap(), 0)
        spriteTextures[s.slot] = s.content to texture
        return texture
    }

    /** Brings the feed texture up to date: the newest camera image, or the still picture. */
    private fun updateFeed() {
        val bitmap = still
        if (bitmap != null) {
            if (stillUploaded !== bitmap) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, feedTexture)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
                GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
                feedSize = bitmap.width to bitmap.height
                stillUploaded = bitmap
                feedReady = true
            }
            return
        }
        val st = surfaceTexture ?: return
        if (cameraFrames == 0) return
        st.updateTexImage()
        st.getTransformMatrix(transform)
        // Mirrored by the system (a front camera before Android 13): flip it back, so the preview
        // shows what is recorded. Flipping the output's x before the transform mirrors the image.
        if (cameraMirrored) {
            android.opengl.Matrix.multiplyMM(unmirrored, 0, transform, 0, FLIP_X, 0)
            unmirrored.copyInto(transform)
        }
        // The transform includes the sensor's rotation; a quarter turn swaps width and height.
        val (bw, bh) = cameraSize
        if (bw == 0) return
        val rotated = abs(transform[0]) < abs(transform[1])
        val size = if (rotated) bh to bw else bw to bh
        if (size != feedSize) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, feedTexture)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, size.first, size.second, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, feedFramebuffer)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, feedTexture, 0)
            feedSize = size
        }
        GLES30.glUseProgram(oes.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES30.glUniform1i(oes["uCamera"], 0)
        GLES30.glUniformMatrix4fv(oes["uTransform"], 1, false, transform, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, feedFramebuffer)
        GLES30.glViewport(0, 0, size.first, size.second)
        GLES30.glUniform2f(oes["uTarget"], size.first.toFloat(), size.second.toFloat())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, feedTexture)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        feedReady = true
    }

    /**
     * The camera's buffer size (as configured, before rotation), and whether the system mirrors its
     * preview, which the renderer then undoes.
     */
    fun setCameraSize(width: Int, height: Int, mirrored: Boolean = false) {
        cameraSize = width to height
        cameraMirrored = mirrored
    }

    @Volatile
    private var cameraMirrored = false
    private val unmirrored = FloatArray(16)

    /** Where the feed lies on screen, scaled to cover it, or with [wholeFeed] to fit it: x, y, width, height in dp. */
    private fun coverRect(w: Float, h: Float): FloatArray {
        val (fw, fh) = feedSize
        if (fw == 0 || fh == 0) return floatArrayOf(0f, 0f, w, h)
        val scale = if (wholeFeed) min(w / fw, h / fh) else max(w / fw, h / fh) * overscan
        val rw = fw * scale
        val rh = fh * scale
        return floatArrayOf((w - rw) / 2, (h - rh) / 2, rw, rh)
    }

    private fun blurPass(source: Target, target: Target, dx: Float, dy: Float, kernel: Kernel) {
        GLES30.glUseProgram(blur.id)
        bindTexture(0, source.texture)
        GLES30.glUniform1i(blur["uSource"], 0)
        GLES30.glUniform2f(blur["uStep"], dx / target.width, dy / target.height)
        GLES30.glUniform1i(blur["uTaps"], kernel.taps)
        GLES30.glUniform1fv(blur["uOffsets"], Kernel.MAX_TAPS, kernel.offsets, 0)
        GLES30.glUniform1fv(blur["uWeights"], Kernel.MAX_TAPS, kernel.weights, 0)
        drawInto(target, blur["uTarget"])
    }

    private fun drawInto(target: Target, sizeUniform: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebuffer)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glUniform2f(sizeUniform, target.width.toFloat(), target.height.toFloat())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun bindTexture(unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
    }

    private fun setConstants() {
        fun rgb(c: Rgba) = floatArrayOf(c.red, c.green, c.blue)
        val top = rgb(Tokens.color.feed.unavailableTop)
        val bottom = rgb(Tokens.color.feed.unavailableBottom)
        GLES30.glUseProgram(feed.id)
        GLES30.glUniform3fv(feed["uOffTop"], 1, top, 0)
        GLES30.glUniform3fv(feed["uOffBottom"], 1, bottom, 0)

        val g = Tokens.glass
        GLES30.glUseProgram(glass.id)
        GLES30.glUniform1i(glass["uFeed"], 0)
        GLES30.glUniform1i(glass["uFrosted"], 1)
        GLES30.glUniform1i(glass["uBackdrop"], 2)
        GLES30.glUniform3fv(glass["uOffTop"], 1, top, 0)
        GLES30.glUniform3fv(glass["uOffBottom"], 1, bottom, 0)
        GLES30.glUniform3fv(glass["uTintColor"], 1, rgb(Tokens.color.glass.tint), 0)
        GLES30.glUniform2f(glass["uKeyLight"], Tokens.glass.keyLight.x.toFloat(), Tokens.glass.keyLight.y.toFloat())
        fun set(name: String, v: Double) = GLES30.glUniform1f(glass[name], v.toFloat())
        set("uFrost", g.frost)
        set("uTint", g.tint)
        set("uLift", g.lift)
        set("uRefraction", g.refraction)
        set("uRefractionBand", g.refractionBand)
        set("uMerge", g.merge)
        set("uAntialias", g.antialias)
        set("uShadowOffset", g.shadowOffset)
        set("uShadowInner", g.shadowInner)
        set("uShadowOuter", g.shadowOuter)
        set("uShadowStrength", g.shadowStrength)
        set("uRimWidth", g.rimWidth)
        set("uRimStrength", g.rimStrength)
        set("uHighlightWidth", g.highlightWidth)
        set("uHighlightInner", g.highlightInner)
        set("uHighlightBase", g.highlightBase)
        set("uKeyStrength", Tokens.glass.keyLight.strength)
        set("uKeyExponent", Tokens.glass.keyLight.exponent)
        set("uFillStrength", Tokens.glass.fillLight.strength)
        set("uFillExponent", Tokens.glass.fillLight.exponent)
    }

    private fun shader(name: String): String = assets.open("shaders/$name").bufferedReader().readText()

    private fun program(vertex: String, fragment: String, names: List<String>): Program {
        val id = GLES30.glCreateProgram()
        GLES30.glAttachShader(id, compile(GLES30.GL_VERTEX_SHADER, vertex))
        GLES30.glAttachShader(id, compile(GLES30.GL_FRAGMENT_SHADER, fragment))
        GLES30.glLinkProgram(id)
        val status = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { "shader program failed to link: ${GLES30.glGetProgramInfoLog(id)}" }
        return Program(id, names.associateWith { GLES30.glGetUniformLocation(id, it) })
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        check(status[0] != 0) { "shader failed to compile: ${GLES30.glGetShaderInfoLog(shader)}" }
        return shader
    }

    private fun texture(mipmaps: Boolean): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, if (mipmaps) GLES30.GL_LINEAR_MIPMAP_LINEAR else GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.allocateDirect(4))
        return ids[0]
    }

    private fun target(width: Int, height: Int): Target {
        val texture = texture(mipmaps = false)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        val ids = IntArray(1)
        GLES30.glGenFramebuffers(1, ids, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
        return Target(texture, ids[0], width, height)
    }

    private fun dispose(t: Target) {
        GLES30.glDeleteTextures(1, intArrayOf(t.texture), 0)
        GLES30.glDeleteFramebuffers(1, intArrayOf(t.framebuffer), 0)
    }

    /** Releases the camera texture's surface (call when the view goes away). */
    fun release() {
        surfaceTexture?.release()
        surfaceTexture = null
    }

    private companion object {
        const val TAG = "GlassRenderer"

        /** x → 1 − x on the coordinates the camera transform takes (column-major). */
        val FLIP_X = floatArrayOf(-1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 1f, 0f, 0f, 1f)
        const val MAX_DROPS = 8

        /** The frost blur runs at a quarter, the backdrop blur at an eighth of the screen resolution. */
        const val FROST_DOWNSCALE = 4
        const val BACKDROP_DOWNSCALE = 8

        val GLASS_UNIFORMS = listOf(
            "uSize", "uScale", "uFeed", "uFeedRect", "uFeedOn", "uOffTop", "uOffBottom", "uFrosted", "uBackdrop",
            "uDropCount", "uDrops", "uBackdropBlur", "uBackdropDim", "uFrost", "uTint", "uTintColor", "uLift",
            "uRefraction", "uRefractionBand", "uMerge", "uAntialias", "uShadowOffset", "uShadowInner", "uShadowOuter",
            "uShadowStrength", "uRimWidth", "uRimStrength", "uHighlightWidth", "uHighlightInner", "uHighlightBase",
            "uKeyLight", "uKeyStrength", "uKeyExponent", "uFillStrength", "uFillExponent",
        )

        /**
         * Android only: draws a sprite over the glass, a bitmap (premultiplied, as Android
         * uploads them) or an antialiased rounded rectangle, in the screen's dp coordinates.
         */
        const val SPRITE_FRAGMENT = """#version 300 es
precision highp float;
uniform vec2 uSize;
uniform float uScale;
uniform vec4 uRect;
uniform sampler2D uTexture;
uniform int uMode;
uniform vec4 uColor;
uniform float uRadius;
uniform float uAlpha;
out vec4 outColor;
void main() {
  vec2 p = vec2(gl_FragCoord.x, uSize.y * uScale - gl_FragCoord.y) / uScale;
  vec2 uv = (p - uRect.xy) / uRect.zw;
  if (uMode == 0) {
    outColor = texture(uTexture, uv) * uAlpha;
  } else {
    vec2 half_ = uRect.zw * 0.5;
    float r = min(uRadius, min(half_.x, half_.y));
    vec2 q = abs(p - uRect.xy - half_) - half_ + r;
    float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
    float a = uColor.a * clamp(0.5 - d * uScale, 0.0, 1.0) * uAlpha;
    outColor = vec4(uColor.rgb * a, a);
  }
}
"""

        /**
         * Android only: copies the camera's external texture into the feed texture, upright. The
         * feed texture's row 0 is the image's top (as WebGL uploads images); the camera texture's
         * t = 0 is its bottom, hence the flip.
         */
        const val OES_FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uCamera;
uniform mat4 uTransform;
uniform vec2 uTarget;
out vec4 outColor;
void main() {
  vec2 uv = gl_FragCoord.xy / uTarget;
  vec2 st = (uTransform * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy;
  outColor = vec4(texture(uCamera, st).rgb, 1.0);
}
"""
    }
}
