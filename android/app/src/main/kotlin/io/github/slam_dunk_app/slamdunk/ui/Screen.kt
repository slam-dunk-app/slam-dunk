package io.github.slam_dunk_app.slamdunk.ui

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
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.slam_dunk_app.core.Card
import io.github.slam_dunk_app.core.Animated
import io.github.slam_dunk_app.core.AppState
import io.github.slam_dunk_app.core.DROPS
import io.github.slam_dunk_app.core.DropId
import io.github.slam_dunk_app.core.Event
import io.github.slam_dunk_app.core.Insets
import io.github.slam_dunk_app.core.Overall
import io.github.slam_dunk_app.core.Page
import io.github.slam_dunk_app.core.PageId
import io.github.slam_dunk_app.core.Sensor
import io.github.slam_dunk_app.core.FRAME_RATES
import io.github.slam_dunk_app.core.GRIDS
import io.github.slam_dunk_app.core.GridSetting
import io.github.slam_dunk_app.core.grid
import io.github.slam_dunk_app.core.ExposureChoice
import io.github.slam_dunk_app.core.FrameRateSetting
import io.github.slam_dunk_app.core.cameraCapabilities
import io.github.slam_dunk_app.core.choiceInUse
import io.github.slam_dunk_app.core.Setting
import io.github.slam_dunk_app.core.frameRate
import io.github.slam_dunk_app.core.Stage
import io.github.slam_dunk_app.core.Text
import io.github.slam_dunk_app.core.Viewport
import io.github.slam_dunk_app.core.backdropTarget
import io.github.slam_dunk_app.core.closePosition
import io.github.slam_dunk_app.core.drop
import io.github.slam_dunk_app.core.camera
import io.github.slam_dunk_app.core.feedMessage
import io.github.slam_dunk_app.core.formatTimer
import io.github.slam_dunk_app.core.handlesBack
import io.github.slam_dunk_app.core.iconOpacity
import io.github.slam_dunk_app.core.layout
import io.github.slam_dunk_app.core.overall
import io.github.slam_dunk_app.core.pageOpen
import io.github.slam_dunk_app.core.parent
import io.github.slam_dunk_app.core.restingLayout
import io.github.slam_dunk_app.core.shutterEnabled
import io.github.slam_dunk_app.core.shutterLook
import io.github.slam_dunk_app.core.tokens.Tokens
import io.github.slam_dunk_app.slamdunk.calibration.Coverage
import io.github.slam_dunk_app.slamdunk.ui.gl.GlassRenderer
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
    /** Opens one recording's folder, or with null the folder with all of them. */
    val showFolder: (String?) -> Unit,
    /** Pair on the pairing card: ask for local network access, then pair. */
    val pair: () -> Unit,
    /** Allow on the local network card: ask the system. */
    val allowLocalNetwork: () -> Unit,
    val removeLaptop: (String) -> Unit,
    /** Monotonic time in ms (the clock of AppState's times): System.nanoTime() / 1e6. */
    val now: () -> Double,
    val wallNow: () -> Long,
    val reducedMotion: () -> Boolean,
    val thumbnail: @Composable (String?) -> ImageBitmap?,
    val printBoard: () -> Unit,
    val importCalibration: () -> Unit,
    /** Hands a calibration, or a camera's factory calibration, to the share sheet. */
    val shareCalibration: (String) -> Unit,
    val saveCalibration: (String) -> Unit,
    /** Where the board was seen while calibrating; read in composition. */
    val coverage: () -> Coverage?,
    /** How far the camera's images are turned from upright, in degrees clockwise. */
    val cameraRotation: () -> Int,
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
        val sprites = remember(density) { Sprites(density.density, density.fontScale) }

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
                    host.renderer.frame = GlassRenderer.Frame(
                        DROPS.map(stage::drop),
                        stage.backdrop,
                        sprites.build(s, stage, now, host.reducedMotion()),
                    )
                    // Without the camera, the dark "no feed" gradient (the design's feed.unavailable).
                    host.renderer.showFeed = s.permissions.camera == io.github.slam_dunk_app.core.CameraAccess.GRANTED && s.camera() != null
                    // While calibrating the board must be seen wherever the camera sees it.
                    host.renderer.wholeFeed = s.calibrating != null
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
            modifier = Modifier.fillMaxSize().semantics { hideFromAccessibility() },
        )

        FeedMessageView(state, motion, { frameNow }, viewport, host)
        state.calibrating?.let { CalibrationOverlay(it, host.coverage(), host.cameraRotation(), viewport) }
        if (state.recording != null) RecordingCalibrationLabel(state, viewport)
        PageView(state, motion, { frameNow }, viewport, host)
        for (id in listOf(DropId.STATUS, DropId.RECORDINGS, DropId.SETTINGS)) {
            DropView(id, state, stage, { frameNow }, host)
        }
        ShutterView(state, stage, { frameNow }, host)
        CardView(state, motion, { frameNow }, viewport, host)

        BackHandler(enabled = state.handlesBack()) { host.dispatch(Event.Back) }
    }
}

/**
 * Where a segmented control's thumb is, or NaN while it has none. None is the target -1, set
 * without a transition, so it's told by the target: the position itself dips below 0 while the
 * thumb overshoots on its way to the first segment.
 */
private fun Animated.thumb(now: Double): Double = if (target < 0) Double.NaN else value(now)

/** The animated values that aren't springs: fades, the card's slide, the switches. */
private class ScreenMotion {
    val pageOpacity = Animated(0.0)
    val messageOpacity = Animated(1.0)
    val cardOpacity = Animated(0.0)
    val cardMove = Animated(0.0)
    val knob = Setting.entries.associateWith { Animated(Double.NaN) }
    val switchColor = Setting.entries.associateWith { Animated(Double.NaN) }
    /** The frame rate control: where its thumb is (a segment index) and how enabled it looks. */
    val frameRateThumb = Animated(Double.NaN)
    val frameRatesEnabled = Animated(Double.NaN)
    /** The exposure control, likewise. */
    val exposureThumb = Animated(Double.NaN)
    val compressionThumb = Animated(Double.NaN)
    /** The power grid control, likewise. */
    val gridThumb = Animated(Double.NaN)
    val gridEnabled = Animated(Double.NaN)
    /** The camera list, likewise: its thumb is a row index. */
    val cameraThumb = Animated(Double.NaN)
    val camerasEnabled = Animated(Double.NaN)
    var shownCard: Int? = null
    /** The card shown, kept while it fades out; observable, since it's set after composition. */
    var card by mutableStateOf<io.github.slam_dunk_app.core.Card?>(null)
    val titleFocus = FocusRequester()
    var focusTitle = false

    fun render(s: AppState, previous: AppState?, now: Double, reducedMotion: Boolean) {
        fun move(t: io.github.slam_dunk_app.core.tokens.Transition) = if (reducedMotion) null else t
        messageOpacity.set(if (s.page != null) 0.0 else 1.0, now, Tokens.motion.feedMessage.fade)

        val page = s.page
        if (page?.phase == Page.Phase.CLOSING) pageOpacity.jump(0.0)
        // A fix can lead from one open page straight to another: that opens it too. So do a page and
        // its submenu, to each other, and a calibration's result and a new try.
        val was = previous?.page
        if (page?.phase == Page.Phase.OPEN && (was?.phase != Page.Phase.OPEN || was.id != page.id || was.since != page.since)) {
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
        val index = s.frameRate()?.let { FRAME_RATES.indexOf(it).toDouble() } ?: -1.0
        val enabled = if (s.settings.frameRate == FrameRateSetting.Auto) 0.0 else 1.0
        // From no rate to one (a camera that could do none), the thumb appears rather than slides.
        if (frameRateThumb.target.isNaN() || index < 0 || frameRateThumb.target < 0) {
            frameRateThumb.jump(index)
        } else {
            frameRateThumb.set(index, now, move(Tokens.motion.segmented.thumb))
        }
        if (frameRatesEnabled.target.isNaN()) frameRatesEnabled.jump(enabled)
        frameRatesEnabled.set(enabled, now, Tokens.motion.switch.color)

        val exposure = s.settings.exposure
        val choice = ExposureChoice.ALL.indexOf(choiceInUse(exposure, s.cameraCapabilities().manualExposure)).toDouble()
        if (exposureThumb.target.isNaN()) exposureThumb.jump(choice) else exposureThumb.set(choice, now, move(Tokens.motion.segmented.thumb))

        val compression = Text.COMPRESSION.indexOfFirst { it.lossless == s.settings.losslessImages }.toDouble()
        if (compressionThumb.target.isNaN()) {
            compressionThumb.jump(compression)
        } else {
            compressionThumb.set(compression, now, move(Tokens.motion.segmented.thumb))
        }

        val grid = GRIDS.indexOf(s.grid()).toDouble()
        val gridOn = if (s.settings.grid == GridSetting.Auto) 0.0 else 1.0
        if (gridThumb.target.isNaN()) gridThumb.jump(grid) else gridThumb.set(grid, now, move(Tokens.motion.segmented.thumb))
        if (gridEnabled.target.isNaN()) gridEnabled.jump(gridOn)
        gridEnabled.set(gridOn, now, Tokens.motion.switch.color)

        val row = io.github.slam_dunk_app.core.cameraOptions(s).indexOfFirst { it.inUse }.toDouble()
        val camerasOn = if (s.settings.camera == io.github.slam_dunk_app.core.CameraSetting.Auto) 0.0 else 1.0
        if (cameraThumb.target.isNaN() || row < 0 || cameraThumb.target < 0) {
            cameraThumb.jump(row)
        } else {
            cameraThumb.set(row, now, move(Tokens.motion.segmented.thumb))
        }
        if (camerasEnabled.target.isNaN()) camerasEnabled.jump(camerasOn)
        camerasEnabled.set(camerasOn, now, Tokens.motion.switch.color)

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

/*
 * The drops and the record button below are only tap targets and labels: what they show is
 * drawn by the glass renderer, in the same frame as the glass (see Sprites).
 */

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
    // While a page is open only its close button stays reachable; while recording or calibrating, nothing.
    val reachable = s.recording == null && s.calibrating == null && (origin == null || isOrigin)
    val level = overall(s)
    val label = when {
        isOrigin -> if (s.page?.id?.parent != null) Text.BACK else Text.CLOSE
        id == DropId.STATUS -> Text.status.getValue(level)
        else -> Text.pageTitle.getValue(page)
    }
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .at {
                frame()
                val b = stage.drop(id)
                Offset((b.x - size / 2).toFloat(), (b.y - size / 2).toFloat())
            }
            .size(size.dp)
            // A drop that can't be reached takes no touches at all: a disabled clickable would
            // still block the page underneath (the undo card sits where the settings drop rests).
            .then(
                if (!reachable) {
                    Modifier
                } else {
                    Modifier.clickable(
                        role = Role.Button,
                        interactionSource = interaction,
                        indication = null,
                    ) {
                        if (iconOpacity(stage.drop(id), size) >= TAPPABLE) host.dispatch(Event.TapDrop(page))
                    }
                },
            )
            .semantics {
                contentDescription = label
                if (!reachable) hideFromAccessibility()
            },
    )
}

@Composable
private fun ShutterView(s: AppState, stage: Stage, frame: () -> Double, host: ScreenHost) {
    val enabled = s.shutterEnabled()
    val density = LocalDensity.current
    val shutterInteraction = remember { MutableInteractionSource() }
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
            // Same as the other drops: no touches at all while a page is open.
            .then(
                if (s.pageOpen()) {
                    Modifier
                } else {
                    Modifier.clickable(
                        enabled = enabled,
                        role = Role.Button,
                        interactionSource = shutterInteraction,
                        indication = null,
                    ) { host.dispatch(Event.TapShutter) }
                },
            )
            .semantics {
                contentDescription = when {
                    s.calibrating != null -> Text.FINISH_CALIBRATION
                    s.recording != null -> Text.STOP_RECORDING
                    else -> Text.START_RECORDING
                }
                if (!enabled) disabled()
                if (s.pageOpen()) hideFromAccessibility()
            },
    )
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
            .semantics { if (s.page != null) hideFromAccessibility() },
        verticalArrangement = Arrangement.spacedBy(fm.gap.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        DesignIcon(Icon.CAMERA_OFF, Tokens.size.icon.feedMessage, Tokens.size.icon.feedMessageStroke, Tokens.color.feed.messageIcon.color)
        BasicText(m.title, style = Tokens.typography.feedMessageTitle.style())
        BasicText(m.body, style = Tokens.typography.feedMessageBody.style(Tokens.color.feed.messageText.color).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center))
        // No camera at all: nothing to fix, so no button.
        val action = m.action ?: return@Column
        Box(Modifier.padding(top = fm.gap.dp)) {
            PrimaryButton(
                action,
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
            pickFrameRate = { host.dispatch(Event.PickFrameRate(it)) },
            pickExposure = { host.dispatch(Event.PickExposure(it)) },
            pickGrid = { host.dispatch(Event.PickGrid(it)) },
            pickCompression = { host.dispatch(Event.PickCompression(it)) },
            pickCamera = { host.dispatch(Event.PickCamera(it)) },
            openPage = { host.dispatch(Event.OpenPage(it)) },
            select = { host.dispatch(Event.SelectRecording(it)) },
            share = host.share,
            delete = host.delete,
            showFolder = host.showFolder,
            send = host.dispatch,
            printBoard = host.printBoard,
            importCalibration = host.importCalibration,
            shareCalibration = host.shareCalibration,
            saveCalibration = host.saveCalibration,
            allowLocalNetwork = host.allowLocalNetwork,
            removeLaptop = host.removeLaptop,
        )
    }
    val scroll = rememberScrollState()
    // A page that opens starts at its top, also in place of another one.
    LaunchedEffect(page.id, page.since) { if (page.phase == Page.Phase.OPEN) scroll.scrollTo(0) }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = motion.pageOpacity.value(frame()).toFloat() }
            .semantics {
                paneTitle = pageTitle(s, page.id)
                if (!open) hideFromAccessibility()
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
                frameRateThumb = { motion.frameRateThumb.thumb(frame()) },
                frameRatesEnabled = { motion.frameRatesEnabled.value(frame()) },
                exposureThumb = { motion.exposureThumb.thumb(frame()) },
                gridThumb = { motion.gridThumb.thumb(frame()) },
                gridEnabled = { motion.gridEnabled.value(frame()) },
                cameraThumb = { motion.cameraThumb.thumb(frame()) },
                camerasEnabled = { motion.camerasEnabled.value(frame()) },
                compressionThumb = { motion.compressionThumb.thumb(frame()) },
                thumbnail = host.thumbnail,
                actions = actions,
                titleFocus = motion.titleFocus,
                reducedMotion = host.reducedMotion(),
            )
        }
        if (page.id == PageId.RECORDINGS) {
            UndoCard(
                show = open && s.deleted != null,
                bottom = v.safe.bottom + Tokens.space.edge.bottom,
                side = Tokens.space.card.side,
                reducedMotion = host.reducedMotion(),
            ) { host.dispatch(Event.UndoDelete) }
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
                if (!visible) hideFromAccessibility()
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(c.gap.dp),
    ) {
        // Pairing isn't a problem: its cards have their own badges (behaviour.md, "Laptops").
        when (card.kind) {
            Card.Kind.PAIR, Card.Kind.WAITING, Card.Kind.HOTSPOT ->
                Badge(Icon.LAPTOP, Tokens.color.surface.control.color, Tokens.color.text.primary.color)
            Card.Kind.PAIRED -> Badge(Icon.CHECK, Tokens.color.status.healthy.color, Tokens.color.surface.card.color)
            else -> Badge(card.level)
        }
        BasicText(card.text, Modifier.weight(1f), style = Tokens.typography.card.style())
        when (card.kind) {
            Card.Kind.PAIR -> PrimaryButton(Text.PAIR) { if (visible) host.pair() }
            Card.Kind.LOCAL_NETWORK -> PrimaryButton(allowText(s.permissions.localNetwork)) { if (visible) host.allowLocalNetwork() }
            else -> Box(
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
}
