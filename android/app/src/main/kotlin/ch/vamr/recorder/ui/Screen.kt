package ch.vamr.recorder.ui

import android.opengl.GLSurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import ch.vamr.core.Animated
import ch.vamr.core.AppState
import ch.vamr.core.DROPS
import ch.vamr.core.DropId
import ch.vamr.core.Event
import ch.vamr.core.Insets
import ch.vamr.core.Overall
import ch.vamr.core.Page
import ch.vamr.core.PageId
import ch.vamr.core.Sensor
import ch.vamr.core.Setting
import ch.vamr.core.Stage
import ch.vamr.core.Text
import ch.vamr.core.Viewport
import ch.vamr.core.backdropTarget
import ch.vamr.core.canRecord
import ch.vamr.core.closePosition
import ch.vamr.core.drop
import ch.vamr.core.feedMessage
import ch.vamr.core.formatTimer
import ch.vamr.core.handlesBack
import ch.vamr.core.iconOpacity
import ch.vamr.core.layout
import ch.vamr.core.overall
import ch.vamr.core.pageOpen
import ch.vamr.core.restingLayout
import ch.vamr.core.shutterLook
import ch.vamr.core.tokens.Tokens
import ch.vamr.recorder.ui.gl.GlassRenderer
import kotlin.math.roundToInt

/** A drop takes taps once its icon is at least this visible. */
private const val TAPPABLE = 0.5

private val RESTING_SIZE = mapOf(
    DropId.STATUS to Tokens.size.drop.status,
    DropId.RECORDINGS to Tokens.size.drop.side,
    DropId.SETTINGS to Tokens.size.drop.side,
)

/** Everything the screen needs from outside. */
class ScreenHost(
    val renderer: GlassRenderer,
    val dispatch: (Event) -> Unit,
    /** The fixes on problems: ask the system (permissions, location settings, retry the camera). */
    val fix: (Sensor) -> Unit,
    val share: (String) -> Unit,
    val delete: (String) -> Unit,
    val showFolder: () -> Unit,
    /** Monotonic time in ms (the clock of AppState's times): System.nanoTime() / 1e6. */
    val now: () -> Double,
    val wallNow: () -> Long,
    val reducedMotion: () -> Boolean,
    val thumbnail: @Composable (String?) -> ImageBitmap?,
)

/**
 * The app's screen: the glass (drawn by [GlassRenderer] underneath) and everything on it, the
 * drops' contents, the camera message, the pages and the card (design/src/render/ui/screen.ts).
 *
 * The state changes by events; what moves is set every frame from the [Stage] and the clock.
 */
@Composable
fun RecorderScreen(state: AppState, host: ScreenHost) {
    val current by rememberUpdatedState(state)
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val insets = WindowInsets.safeDrawing
    BoxWithConstraints(Modifier.fillMaxSize().background(Tokens.color.feed.unavailableBottom.color)) {
        val viewport = with(density) {
            Viewport(
                maxWidth.value.toDouble(),
                maxHeight.value.toDouble(),
                Insets(
                    insets.getTop(this).toDp().value.toDouble(),
                    insets.getRight(this, direction).toDp().value.toDouble(),
                    insets.getBottom(this).toDp().value.toDouble(),
                    insets.getLeft(this, direction).toDp().value.toDouble(),
                ),
            )
        }
        val stage = remember(viewport) { Stage(layout(state, viewport), backdropTarget(state)) }
        var frameNow by remember { mutableDoubleStateOf(host.now()) }
        val motion = remember { ScreenMotion() }
        var previous by remember { mutableStateOf<AppState?>(null) }

        // Like Screen.render: bring the animated values in line with a new state.
        SideEffect {
            motion.render(state, previous, host.now(), host.reducedMotion())
            previous = state
        }

        // Like the mock's frame loop: step the springs and draw the glass, every frame.
        LaunchedEffect(stage) {
            var last = Double.NaN
            while (true) {
                withFrameNanos { nanos ->
                    val now = nanos / 1e6
                    val dt = if (last.isNaN()) 0.0 else (now - last).coerceIn(0.0, 100.0)
                    last = now
                    val s = current
                    val target = backdropTarget(s)
                    stage.step(dt, layout(s, viewport), target, host.reducedMotion())
                    host.renderer.frame = GlassRenderer.Frame(DROPS.map(stage::drop), stage.backdrop)
                    // Without the camera, the dark "no feed" gradient (the design's feed.unavailable).
                    host.renderer.showFeed = s.permissions.camera == ch.vamr.core.CameraAccess.GRANTED
                    host.renderer.requestRender?.invoke()
                    frameNow = now
                }
            }
        }

        AndroidView(
            factory = { context ->
                GLSurfaceView(context).apply {
                    setEGLContextClientVersion(3)
                    preserveEGLContextOnPause = true
                    setRenderer(host.renderer)
                    renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                    host.renderer.requestRender = ::requestRender
                }
            },
            modifier = Modifier.fillMaxSize().semantics { invisibleToUser() },
        )

        FeedMessageView(state, motion, { frameNow }, viewport, host)
        PageView(state, motion, { frameNow }, viewport, host)
        for (id in listOf(DropId.STATUS, DropId.RECORDINGS, DropId.SETTINGS)) {
            DropView(id, state, stage, { frameNow }, host)
        }
        ShutterView(state, stage, { frameNow }, host)
        CardView(state, motion, { frameNow }, viewport, host)

        BackHandler(enabled = state.handlesBack()) { host.dispatch(Event.Back) }
    }
}

/** The animated values that aren't springs: fades, the card's slide, the switches. */
private class ScreenMotion {
    val pageOpacity = Animated(0.0)
    val messageOpacity = Animated(1.0)
    val cardOpacity = Animated(0.0)
    val cardMove = Animated(0.0)
    val knob = Setting.entries.associateWith { Animated(Double.NaN) }
    val switchColor = Setting.entries.associateWith { Animated(Double.NaN) }
    var shownCard: Int? = null
    /** The card shown, kept while it fades out; observable, since it's set after composition. */
    var card by mutableStateOf<ch.vamr.core.Card?>(null)
    val titleFocus = FocusRequester()
    var focusTitle = false

    fun render(s: AppState, previous: AppState?, now: Double, reducedMotion: Boolean) {
        fun move(t: ch.vamr.core.tokens.Transition) = if (reducedMotion) null else t
        messageOpacity.set(if (s.page != null) 0.0 else 1.0, now, Tokens.motion.feedMessage.fade)

        val page = s.page
        if (page?.phase == Page.Phase.CLOSING) pageOpacity.jump(0.0)
        if (page?.phase == Page.Phase.OPEN && previous?.page?.phase != Page.Phase.OPEN) {
            pageOpacity.jump(0.0)
            pageOpacity.set(1.0, now, Tokens.motion.page.contentIn)
            focusTitle = true
        }

        for (key in Setting.entries) {
            val on = if (s.settings[key]) 1.0 else 0.0
            val k = knob.getValue(key)
            val c = switchColor.getValue(key)
            if (k.target.isNaN()) {
                k.jump(on)
                c.jump(on)
            }
            k.set(on, now, move(Tokens.motion.switch.knob))
            c.set(on, now, Tokens.motion.switch.color)
        }

        val card = s.card
        if (card != null && card.id != shownCard) {
            this.card = card
            cardOpacity.jump(0.0)
            cardMove.jump(0.0)
            cardOpacity.set(1.0, now, Tokens.motion.card.fadeIn)
            cardMove.set(1.0, now, move(Tokens.motion.card.moveIn))
        } else if (card == null && shownCard != null) {
            cardOpacity.set(0.0, now, Tokens.motion.card.fadeOut)
            cardMove.set(0.0, now, move(Tokens.motion.card.moveOut))
        }
        shownCard = card?.id
    }
}

/** Places a child with its top-left at [at] (in dp), read at layout time so frames don't recompose. */
private fun Modifier.at(at: () -> Offset): Modifier = offset {
    val o = at()
    IntOffset((o.x * density).roundToInt(), (o.y * density).roundToInt())
}

@Composable
private fun DropView(id: DropId, s: AppState, stage: Stage, frame: () -> Double, host: ScreenHost) {
    val size = RESTING_SIZE.getValue(id)
    val origin = if (s.pageOpen()) s.page?.id?.drop() else null
    val isOrigin = origin == id
    val page = when (id) {
        DropId.STATUS -> PageId.STATUS
        DropId.RECORDINGS -> PageId.RECORDINGS
        else -> PageId.SETTINGS
    }
    // While a page is open only its close button stays reachable; while recording, nothing.
    val reachable = s.recording == null && (origin == null || isOrigin)
    val level = overall(s)
    val label = when {
        isOrigin -> Text.CLOSE
        id == DropId.STATUS -> Text.status.getValue(level)
        else -> Text.pageTitle.getValue(page)
    }
    Box(
        Modifier
            .at {
                frame()
                val b = stage.drop(id)
                Offset((b.x - size / 2).toFloat(), (b.y - size / 2).toFloat())
            }
            .size(size.dp)
            .graphicsLayer {
                frame()
                alpha = iconOpacity(stage.drop(id), size).toFloat()
            }
            .clickable(
                enabled = reachable,
                role = Role.Button,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                if (iconOpacity(stage.drop(id), size) >= TAPPABLE) host.dispatch(Event.TapDrop(page))
            }
            .semantics {
                contentDescription = label
                if (!reachable) invisibleToUser()
            },
        contentAlignment = Alignment.Center,
    ) {
        val iconSize = Tokens.size.icon.drop
        val stroke = Tokens.size.icon.dropStroke
        val white = Tokens.color.text.primary.color
        when {
            isOrigin -> DesignIcon(Icon.CLOSE, iconSize, stroke, white, shadow = Tokens.shadow.icon)
            id == DropId.STATUS -> Box {
                DesignIcon(Icon.STATUS, iconSize, stroke, white, shadow = Tokens.shadow.icon)
                if (level != Overall.OK) {
                    val dot = if (level == Overall.WARNING) Tokens.color.status.warning else Tokens.color.status.error
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = Tokens.space.statusDot.right.dp, y = -Tokens.space.statusDot.top.dp)
                            .size(Tokens.size.statusDot.dp)
                            .background(dot.color, CircleShape),
                    )
                }
            }
            id == DropId.RECORDINGS -> DesignIcon(Icon.RECORDINGS, iconSize, stroke, white, shadow = Tokens.shadow.icon)
            else -> DesignIcon(Icon.SETTINGS, iconSize, stroke, white, shadow = Tokens.shadow.icon)
        }
    }
}

@Composable
private fun ShutterView(s: AppState, stage: Stage, frame: () -> Double, host: ScreenHost) {
    val canRecord = s.canRecord()
    val recording = s.recording
    val density = LocalDensity.current
    Box(
        Modifier
            .layout { measurable, _ ->
                frame()
                val b = stage.drop(DropId.SHUTTER)
                val w = (b.w.coerceAtLeast(0.0) * density.density).roundToInt()
                val h = (b.h.coerceAtLeast(0.0) * density.density).roundToInt()
                val placeable = measurable.measure(Constraints.fixed(w, h))
                layout(w, h) { placeable.place(0, 0) }
            }
            .at {
                frame()
                val b = stage.drop(DropId.SHUTTER)
                Offset((b.x - b.w / 2).toFloat(), (b.y - b.h / 2).toFloat())
            }
            .graphicsLayer {
                frame()
                val o = iconOpacity(stage.drop(DropId.SHUTTER), Tokens.size.drop.shutter)
                alpha = (o * if (canRecord) 1.0 else Tokens.opacity.disabledShutter).toFloat()
            }
            .clickable(
                enabled = canRecord && !s.pageOpen(),
                role = Role.Button,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { host.dispatch(Event.TapShutter) }
            .semantics {
                contentDescription = if (recording != null) Text.STOP_RECORDING else Text.START_RECORDING
                if (!canRecord) disabled()
                if (s.pageOpen()) invisibleToUser()
            },
    ) {
        // The red disc that becomes the stop square.
        Canvas(Modifier.fillMaxSize()) {
            frame()
            val look = shutterLook(stage.drop(DropId.SHUTTER))
            val d = look.disc
            val px = this.density
            val sizePx = (d.size * px).toFloat()
            drawRoundRect(
                Tokens.color.record.color,
                topLeft = Offset(((d.x - d.size / 2) * px).toFloat(), ((d.y - d.size / 2) * px).toFloat()),
                size = Size(sizePx, sizePx),
                cornerRadius = CornerRadius((d.radius * px).toFloat()),
            )
        }
        // The timer: a blinking dot and the elapsed time.
        Row(
            Modifier
                .align(Alignment.CenterStart)
                .padding(start = Tokens.size.timer.inset.dp)
                .graphicsLayer {
                    frame()
                    alpha = shutterLook(stage.drop(DropId.SHUTTER)).timerOpacity.toFloat()
                }
                .semantics { invisibleToUser() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tokens.size.timer.gap.dp),
        ) {
            Box(
                Modifier
                    .size(Tokens.size.timer.dot.dp)
                    .graphicsLayer {
                        val now = frame()
                        val elapsed = recording?.let { now - it.startedAt } ?: 0.0
                        val dim = elapsed % Tokens.motion.blink.period >= Tokens.motion.blink.period / 2
                        alpha = if (dim && !host.reducedMotion()) Tokens.opacity.blinkDim.toFloat() else 1f
                    }
                    .background(Tokens.color.record.color, CircleShape),
            )
            TimerText(recording?.startedAt, frame)
        }
    }
}

@Composable
private fun TimerText(startedAt: Double?, frame: () -> Double) {
    // Recomposes once a second, when the text changes.
    var text by remember { mutableStateOf("00:00") }
    if (startedAt != null) {
        val now = frame()
        val next = formatTimer(now - startedAt)
        if (next != text) text = next
    }
    BasicText(text, style = Tokens.typography.timer.onFeed().copy(fontFeatureSettings = "tnum"), maxLines = 1, softWrap = false)
}

@Composable
private fun FeedMessageView(s: AppState, motion: ScreenMotion, frame: () -> Double, v: Viewport, host: ScreenHost) {
    val m = feedMessage(s) ?: return
    val fm = Tokens.space.feedMessage
    Column(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = motion.messageOpacity.value(frame()).toFloat() }
            .padding(start = fm.padding.dp, end = fm.padding.dp, top = (v.safe.top + fm.padding).dp, bottom = fm.padding.dp)
            .semantics { if (s.page != null) invisibleToUser() },
        verticalArrangement = Arrangement.spacedBy(fm.gap.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        DesignIcon(Icon.CAMERA_OFF, Tokens.size.icon.feedMessage, Tokens.size.icon.feedMessageStroke, Tokens.color.feed.messageIcon.color)
        BasicText(m.title, style = Tokens.typography.feedMessageTitle.style())
        BasicText(m.body, style = Tokens.typography.feedMessageBody.style(Tokens.color.feed.messageText.color).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center))
        Box(Modifier.padding(top = fm.gap.dp)) {
            PrimaryButton(
                m.action,
                Tokens.typography.feedMessageAction,
                fm.buttonPaddingVertical,
                fm.buttonPaddingHorizontal,
            ) { if (s.page == null) host.fix(Sensor.CAMERA) }
        }
    }
}

@Composable
private fun PageView(s: AppState, motion: ScreenMotion, frame: () -> Double, v: Viewport, host: ScreenHost) {
    val page = s.page ?: return
    val close = closePosition(v)
    val p = Tokens.space.page
    val open = page.phase == Page.Phase.OPEN
    val actions = remember(host) {
        PageActions(
            fix = host.fix,
            toggle = { host.dispatch(Event.ToggleSetting(it)) },
            select = { host.dispatch(Event.SelectRecording(it)) },
            share = host.share,
            delete = host.delete,
            showFolder = host.showFolder,
        )
    }
    val scroll = rememberScrollState()
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = motion.pageOpacity.value(frame()).toFloat() }
            .semantics {
                paneTitle = Text.pageTitle.getValue(page.id)
                if (!open) invisibleToUser()
            },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll, enabled = open)
                .padding(
                    start = (v.safe.left + p.side).dp,
                    end = (v.safe.right + p.side).dp,
                    top = (close.y + close.h / 2 + p.belowClose).dp,
                    bottom = (v.safe.bottom + p.bottom).dp,
                ),
        ) {
            PageContent(
                s, page.id, host.wallNow(),
                switchOn = { motion.knob.getValue(it).value(frame()) },
                thumbnail = host.thumbnail,
                actions = actions,
                titleFocus = motion.titleFocus,
            )
        }
    }
    LaunchedEffect(page.id, page.since) {
        if (motion.focusTitle) {
            motion.focusTitle = false
            runCatching { motion.titleFocus.requestFocus() }
        }
    }
}

@Composable
private fun CardView(s: AppState, motion: ScreenMotion, frame: () -> Double, v: Viewport, host: ScreenHost) {
    val card = motion.card ?: return
    val status = restingLayout(v).getValue(DropId.STATUS)
    val c = Tokens.space.card
    val radius = Tokens.radius.card.dp
    val visible = s.card != null
    Row(
        Modifier
            .padding(start = (v.safe.left + c.side).dp, end = (v.safe.right + c.side).dp, top = (status.y + status.h / 2 + c.belowStatus).dp)
            .fillMaxWidth()
            .graphicsLayer {
                val now = frame()
                val o = motion.cardOpacity.value(now)
                val move = motion.cardMove.value(now)
                val scale = Tokens.motion.card.scale
                alpha = o.toFloat()
                translationY = (Tokens.motion.card.offset * (1 - move) * density).toFloat()
                scaleX = (scale + (1 - scale) * move).toFloat()
                scaleY = scaleX
            }
            .heightIn(min = Tokens.size.cardMinHeight.dp)
            .tokenShadow(Tokens.shadow.card, radius, Tokens.color.surface.card.color)
            .background(Tokens.color.surface.card.color, RoundedCornerShape(radius))
            .padding(start = c.paddingStart.dp, end = c.paddingEnd.dp, top = c.paddingVertical.dp, bottom = c.paddingVertical.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                if (!visible) invisibleToUser()
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(c.gap.dp),
    ) {
        Badge(card.level)
        BasicText(card.text, Modifier.weight(1f), style = Tokens.typography.card.style())
        Box(
            Modifier
                .size(Tokens.size.dismissTarget.dp)
                .clickable(enabled = visible, role = Role.Button) { host.dispatch(Event.DismissCard) }
                .semantics { contentDescription = Text.DISMISS },
            contentAlignment = Alignment.Center,
        ) {
            DesignIcon(Icon.CLOSE, Tokens.size.icon.dismiss, Tokens.size.icon.dismissStroke, Tokens.color.icon.dismiss.color)
        }
    }
}
