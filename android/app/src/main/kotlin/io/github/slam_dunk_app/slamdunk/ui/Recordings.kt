package io.github.slam_dunk_app.slamdunk.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.Job
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.github.slam_dunk_app.core.AppState
import io.github.slam_dunk_app.core.Recording
import io.github.slam_dunk_app.core.Text
import io.github.slam_dunk_app.core.formatDuration
import io.github.slam_dunk_app.core.recordingPlace
import io.github.slam_dunk_app.core.formatSize
import io.github.slam_dunk_app.core.formatWhen
import io.github.slam_dunk_app.core.recordingsSummary
import io.github.slam_dunk_app.core.tokens.Tokens
import io.github.slam_dunk_app.core.tokens.Transition
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.min

/*
 * The recordings page (behaviour.md, Recordings): rows that come in one after another, light up
 * when pressed, open to show their actions, and swipe away to be deleted.
 */

private val rowSpring = Tokens.motion.spring.row

private fun <T> rowSpring(reducedMotion: Boolean): FiniteAnimationSpec<T> =
    if (reducedMotion) snap() else spring(rowSpring.dampingRatio.toFloat(), rowSpring.stiffness.toFloat())

internal fun <T> tween(t: Transition, extraDelayMs: Double = 0.0): FiniteAnimationSpec<T> =
    tween(t.durationMs.toInt(), (t.delayMs + extraDelayMs).toInt(), CubicBezierEasing(t.easing.x1.toFloat(), t.easing.y1.toFloat(), t.easing.x2.toFloat(), t.easing.y2.toFloat()))

/** Rows past this many come in together, so a long list doesn't take long to appear. */
private const val MAX_STAGGERED = 8

@Composable
fun RecordingsPage(s: AppState, wallNow: Long, thumbnail: @Composable (String?) -> ImageBitmap?, actions: PageActions, reducedMotion: Boolean) {
    val selected = s.page?.selected
    Row(
        Modifier.fillMaxWidth().padding(bottom = Tokens.space.page.headerGap.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
    ) {
        BasicText(recordingsSummary(s.recordings), Modifier.weight(1f), style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color))
        Row(
            Modifier.pressable(reducedMotion) { actions.showFolder(null) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.markGap.dp),
        ) {
            DesignIcon(Icon.FOLDER, Tokens.size.icon.link, Tokens.size.icon.dropStroke, Tokens.color.text.primary.color, shadow = Tokens.shadow.text)
            BasicText(Text.SHOW_FOLDER, style = Tokens.typography.action.onFeed())
        }
    }
    RecordingList(s.recordings, selected, wallNow, thumbnail, actions, reducedMotion) { recordingPlace(s, it) }
}

/**
 * The rows, with the ones that just left kept until they've closed their gap. Recordings are
 * always newest first, so a leaving row keeps its place by its start time.
 */
@Composable
private fun RecordingList(
    list: List<Recording>,
    selected: String?,
    wallNow: Long,
    thumbnail: @Composable (String?) -> ImageBitmap?,
    actions: PageActions,
    reducedMotion: Boolean,
    /** Where a recording is: on a laptop, being sent (behaviour.md, "Laptops"). */
    place: (Recording) -> String?,
) {
    // Rows there when the page opened rise in one after another; later ones (an undo) grow in.
    // A row that has left for good loses its place here, so if it comes back it grows in too.
    val initial = remember { list.map { it.id }.toMutableSet() }
    val visible = remember { mutableMapOf<String, MutableTransitionState<Boolean>>() }
    // What's drawn: the list, plus rows still closing the gap they left. Updated after
    // composition, so it lags the list by a frame, which can't be seen.
    val shown = remember { mutableStateListOf<Recording>().apply { addAll(list) } }
    val present = list.map { it.id }.toSet()
    LaunchedEffect(list) {
        val leaving = shown.filter { it.id !in present }
        val merged = (list + leaving).sortedByDescending { it.startedAt }
        if (merged != shown.toList()) {
            shown.clear()
            shown.addAll(merged)
        }
    }
    SideEffect {
        for (r in shown) visible[r.id]?.targetState = r.id in present
    }

    // The rows are built one per frame rather than all in the frame the page opens. Built at
    // once, they held up that frame for longer the more recordings there were, and with it the
    // drops, which are moved on the same thread. They aren't seen until they rise in anyway,
    // and one per frame keeps ahead of the stagger.
    val openedAt = remember { System.nanoTime() }
    var built by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (built < shown.size) {
            withFrameNanos {}
            built++
        }
        // From now on every row is built at once, such as one that comes back with an undo.
        built = Int.MAX_VALUE
    }

    if (shown.isEmpty()) {
        BasicText(
            Text.NO_RECORDINGS,
            Modifier.padding(vertical = Tokens.space.page.titleGap.dp).riseIn(0, reducedMotion, openedAt),
            style = Tokens.typography.feedMessageBody.onFeed(Tokens.color.text.tertiary.color),
        )
        return
    }
    Column {
        // A row draws a divider above it when a row still in the list is above it.
        var above = false
        // Keyed by recording, so a row's state (where it's swiped to, whether it's leaving)
        // stays with its recording when rows above it go, and isn't handed to the next one.
        shown.forEachIndexed { i, r -> if (i < built) key(r.id) {
            val inList = r.id in present
            val v = visible.getOrPut(r.id) { MutableTransitionState(r.id in initial).apply { targetState = inList } }
            if (!inList) {
                // Gone for good once it has closed its gap.
                LaunchedEffect(r.id) {
                    snapshotFlow { v.isIdle && !v.currentState }.first { it }
                    shown.removeAll { it.id == r.id }
                    visible.remove(r.id)
                    initial.remove(r.id)
                }
            }
            val divider = above
            if (inList) above = true
            AnimatedVisibility(
                visibleState = v,
                // A row that comes back (an undo) mirrors one that goes: it opens its gap, fades in
                // and grows from a little smaller.
                enter = if (reducedMotion) {
                    fadeIn(tween(Tokens.motion.card.fadeIn))
                } else {
                    expandVertically(rowSpring(false), expandFrom = Alignment.Top) +
                        fadeIn(tween(Tokens.motion.card.fadeIn)) +
                        scaleIn(tween(Tokens.motion.card.fadeIn), Tokens.motion.card.scale.toFloat())
                },
                // A leaving row fades and shrinks a little (as a card goes) while it closes its gap.
                exit = if (reducedMotion) {
                    fadeOut(tween(Tokens.motion.card.fadeOut))
                } else {
                    shrinkVertically(rowSpring(false), shrinkTowards = Alignment.Top) +
                        fadeOut(tween(Tokens.motion.card.fadeOut)) +
                        scaleOut(tween(Tokens.motion.card.fadeOut), Tokens.motion.card.scale.toFloat())
                },
            ) {
                Column(Modifier.riseIn(if (r.id in initial) i else -1, reducedMotion, openedAt)) {
                    if (divider) Box(Modifier.fillMaxWidth().height(Tokens.size.divider.dp).background(Tokens.color.divider.color))
                    RecordingRow(r, inList, r.id == selected, wallNow, thumbnail, actions, reducedMotion, place(r))
                }
            }
        } }
    }
}

/**
 * Rises into place and fades in when the page opens, [index] rows after the first; -1: as is.
 * Timed from [openedAt] (System.nanoTime), so a row built a few frames late keeps its place in
 * the stagger.
 */
@Composable
private fun Modifier.riseIn(index: Int, reducedMotion: Boolean, openedAt: Long): Modifier {
    val t = Tokens.motion.recordings
    val p = remember { Animatable(if (index < 0) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (index < 0) return@LaunchedEffect
        val late = (System.nanoTime() - openedAt) / 1e6
        p.animateTo(1f, tween(t.rowIn, (t.stagger * min(index, MAX_STAGGERED) - late).coerceAtLeast(-t.rowIn.delayMs)))
    }
    val density = LocalDensity.current.density
    return graphicsLayer {
        alpha = p.value
        if (!reducedMotion) translationY = (1 - p.value) * t.rowInOffset.toFloat() * density
    }
}

/**
 * Shrinks a little while held ([Tokens.motion.press]) and takes taps, without the platform's
 * ripple: the recordings page draws its own highlight.
 */
@Composable
internal fun Modifier.pressable(reducedMotion: Boolean, role: Role = Role.Button, label: String? = null, onClick: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && !reducedMotion) Tokens.motion.press.scale.toFloat() else 1f, rowSpring(false), label = "press")
    return graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(interaction, indication = null, role = role, onClickLabel = label, onClick = onClick)
}

/**
 * A recording: tap to open its actions, swipe left to delete (behaviour.md, Recordings).
 *
 * The swipe moves the row with the finger, 1:1, and on release a spring takes it from where it is,
 * at the finger's speed, either back home or out to the left.
 */
@Composable
private fun RecordingRow(
    r: Recording,
    inList: Boolean,
    open: Boolean,
    wallNow: Long,
    thumbnail: @Composable (String?) -> ImageBitmap?,
    actions: PageActions,
    reducedMotion: Boolean,
    place: String?,
) {
    val density = LocalDensity.current.density
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val g = Tokens.gesture
    // Where the row is, in px (negative: to the left). Set directly while the finger is down.
    var offset by remember { mutableFloatStateOf(0f) }
    var settle by remember { mutableStateOf<Job?>(null) }
    var dragging by remember { mutableStateOf(false) }
    var width by remember { mutableFloatStateOf(1f) }
    var leaving by remember { mutableStateOf(false) }
    val armed = -offset >= g.deleteThreshold.toFloat() * width

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // A row being swiped lights up, so it reads as a card sliding over the red.
    val lit by animateFloatAsState(if (pressed || open || dragging || offset != 0f) 1f else 0f, tween(Tokens.motion.card.fadeIn), label = "highlight")
    val scale by animateFloatAsState(if (pressed && !reducedMotion) Tokens.motion.press.scale.toFloat() else 1f, rowSpring(false), label = "press")
    val pop = Tokens.motion.spring.pop
    val popSpring = if (reducedMotion) snap<Float>() else spring(pop.dampingRatio.toFloat(), pop.stiffness.toFloat())
    // The trash icon grows a little when letting go would delete.
    val iconScale by animateFloatAsState(if (armed) g.armedIconScale.toFloat() else 1f, popSpring, label = "pop")
    val solid by animateFloatAsState(if (armed) 1f else g.idleOpacity.toFloat(), tween(Tokens.motion.card.fadeIn), label = "solid")

    // A tick when crossing the threshold, either way, as the system does for its own gestures.
    var wasArmed by remember { mutableStateOf(false) }
    LaunchedEffect(armed) {
        if (armed != wasArmed && dragging) {
            view.performHapticFeedback(
                if (Build.VERSION.SDK_INT >= 34) {
                    if (armed) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE
                } else {
                    HapticFeedbackConstants.CLOCK_TICK
                },
            )
        }
        wasArmed = armed
    }

    fun settleTo(target: Float, velocity: Float, then: suspend () -> Unit = {}) {
        settle?.cancel()
        settle = scope.launch {
            if (reducedMotion) offset = target
            else animate(offset, target, velocity, rowSpring(false)) { value, _ -> offset = value }
            then()
        }
    }

    // Swiped away: out past the left edge, highlight and all, while the row closes its gap.
    fun swipeAway(velocity: Float) {
        if (leaving) return
        leaving = true
        settleTo(-(width + 2 * Tokens.space.row.highlightOutset.toFloat() * density), velocity)
        actions.delete(r.id)
    }

    // Deleted with the button: it fades and shrinks a little where it is while it closes its gap.
    fun delete() {
        if (leaving) return
        leaving = true
        actions.delete(r.id)
    }

    // Back after an undo while it was still leaving: it forgets the swipe and grows back in
    // place, as a row deleted with the button does, rather than sliding back from the left.
    LaunchedEffect(inList) {
        if (inList && leaving) {
            leaving = false
            settle?.cancel()
            offset = 0f
        }
    }

    val outset = Tokens.space.row.highlightOutset.toFloat()
    val inset = Tokens.space.row.highlightInset.toFloat()
    val gap = Tokens.space.row.swipeGap.toFloat()
    val radius = Tokens.radius.row.toFloat()
    val iconSize = Tokens.size.icon.drop.toFloat()
    Box(
        Modifier
            .fillMaxWidth()
            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(r.id) {
                val tracker = VelocityTracker()
                var finger = 0f
                detectHorizontalDragGestures(
                    onDragStart = {
                        if (leaving) return@detectHorizontalDragGestures
                        settle?.cancel()
                        tracker.resetTracking()
                        // Pick up the row where it is, even mid-spring.
                        finger = if (offset > 0f) offset / g.resistance.toFloat() else offset
                        dragging = true
                    },
                    onDragEnd = {
                        if (!dragging) return@detectHorizontalDragGestures
                        dragging = false
                        val v = tracker.calculateVelocity().x
                        val flick = v < -g.flickVelocity.toFloat() * density && -offset >= g.flickMinimum.toFloat() * width
                        if ((armed && v <= g.flickVelocity.toFloat() * density) || flick) swipeAway(v) else settleTo(0f, v)
                    },
                    onDragCancel = {
                        dragging = false
                        settleTo(0f, 0f)
                    },
                ) { change, dx ->
                    if (!dragging) return@detectHorizontalDragGestures
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    finger += dx
                    // Left follows the finger; right only gives a little, to say there's nothing there.
                    offset = if (finger > 0f) finger * g.resistance.toFloat() else maxOf(finger, -width)
                }
            }
            .drawBehind {
                // A red pill that grows from the right, a gap clear of the row.
                val right = size.width + outset * density
                val left = size.width + outset * density + offset + gap * density
                val w = right - left
                if (w <= 0f) return@drawBehind
                val top = inset * density
                drawRoundRect(
                    Tokens.color.status.error.color.copy(alpha = solid),
                    topLeft = Offset(left, top),
                    size = Size(w, size.height - 2 * top),
                    cornerRadius = CornerRadius(min(radius * density, w / 2)),
                )
            }
            .semantics { customActions = listOf(CustomAccessibilityAction(Text.DELETE) { delete(); true }) },
    ) {
        if (offset < 0f) {
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .graphicsLayer {
                        // In the row's coordinates; this box sits at the row's right end. The icon
                        // is centred in the red while it's small, then rests near its right end.
                        val icon = iconSize * density
                        val pillLeft = width + outset * density + offset + gap * density
                        val pillRight = width + outset * density
                        val x = maxOf((pillLeft + pillRight) / 2, pillRight - 2 * gap * density - icon / 2)
                        translationX = x - (width - icon / 2)
                        val grow = ((pillRight - pillLeft) / (icon + 2 * gap * density)).coerceIn(0f, 1f)
                        alpha = grow
                        scaleX = (0.6f + 0.4f * grow) * iconScale
                        scaleY = scaleX
                    },
            ) {
                DesignIcon(Icon.DELETE, Tokens.size.icon.drop, Tokens.size.icon.dropStroke, Tokens.color.text.primary.color)
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    translationX = offset
                    scaleX = scale
                    scaleY = scale
                }
                .drawBehind {
                    if (lit <= 0f) return@drawBehind
                    val o = outset * density
                    val top = inset * density
                    drawRoundRect(
                        Tokens.color.surface.pressed.color.copy(alpha = Tokens.color.surface.pressed.color.alpha * lit),
                        topLeft = Offset(-o, top),
                        size = Size(size.width + 2 * o, size.height - 2 * top),
                        cornerRadius = CornerRadius(radius * density),
                    )
                },
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(interaction, indication = null, role = Role.Button, onClickLabel = if (open) "Hide actions" else "Show actions") { actions.select(r.id) }
                    .padding(vertical = Tokens.space.recordingRow.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
            ) {
                val size = Tokens.size.thumbnail.dp
                val shape = RoundedCornerShape(Tokens.radius.thumbnail.dp)
                Box(Modifier.size(size).clip(shape).background(Tokens.color.surface.card.color)) {
                    thumbnail(r.thumbnail)?.let { Image(it, null, Modifier.size(size), contentScale = ContentScale.Crop) }
                }
                Column(Modifier.weight(1f)) {
                    BasicText(formatWhen(r.startedAt, wallNow), style = Tokens.typography.rowTitle.onFeed(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicText("${formatDuration(r.durationMs)} · ${formatSize(r.sizeBytes)}${place?.let { " · $it" }.orEmpty()}", style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color))
                }
            }
            AnimatedVisibility(
                open,
                enter = if (reducedMotion) fadeIn() else expandVertically(rowSpring(false), expandFrom = Alignment.Top) + fadeIn(),
                exit = if (reducedMotion) fadeOut() else shrinkVertically(rowSpring(false), shrinkTowards = Alignment.Top) + fadeOut(),
            ) {
                Row(
                    Modifier.padding(bottom = Tokens.space.page.rowGap.dp),
                    horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.actionsGap.dp),
                ) {
                    ActionPill(0, Icon.SHARE, Text.SHARE, Tokens.color.text.primary.color, reducedMotion) { actions.share(r.id) }
                    ActionPill(1, Icon.FOLDER, Text.FOLDER, Tokens.color.text.primary.color, reducedMotion) { actions.showFolder(r.id) }
                    ActionPill(2, Icon.DELETE, Text.DELETE, Tokens.color.text.danger.color, reducedMotion) { delete() }
                }
            }
        }
    }
}

/** One of a row of actions, as of an open recording: a glass pill, perhaps with an [icon], that fades and grows in [index] pills after the first. */
@Composable
fun RowScope.ActionPill(
    index: Int,
    icon: Icon?,
    label: String,
    color: Color,
    reducedMotion: Boolean,
    onClick: () -> Unit,
) {
    val t = Tokens.motion.recordings
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) { p.animateTo(1f, tween(Tokens.motion.card.fadeIn, t.stagger * index)) }
    val b = Tokens.space.button
    Row(
        Modifier
            .weight(1f)
            .graphicsLayer {
                alpha = p.value
                val grow = if (reducedMotion) 1f else 0.85f + 0.15f * p.value
                scaleX = grow
                scaleY = grow
            }
            .pressable(reducedMotion, onClick = onClick)
            .clip(RoundedCornerShape(Tokens.radius.full.dp))
            .background(Tokens.color.surface.control.color)
            .heightIn(min = Tokens.size.touchTarget.dp)
            .padding(vertical = b.paddingVertical.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(b.iconGap.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) DesignIcon(icon, Tokens.size.icon.action, Tokens.size.icon.dropStroke, color)
        BasicText(label, style = Tokens.typography.action.style(color), maxLines = 1)
    }
}

/** The white pill of a page's main action, in a row of [ActionPill]s. */
@Composable
fun RowScope.PrimaryPill(label: String, reducedMotion: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .weight(1f)
            .pressable(reducedMotion, onClick = onClick)
            .clip(RoundedCornerShape(Tokens.radius.full.dp))
            .background(Tokens.color.action.background.color)
            .heightIn(min = Tokens.size.touchTarget.dp)
            .padding(vertical = Tokens.space.button.paddingVertical.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = Tokens.typography.action.style(Tokens.color.action.foreground.color), maxLines = 1)
    }
}

/**
 * "Recording deleted · Undo" at the bottom of the recordings page while a deletion can still be
 * undone. Looks like the warning card and slides in from below.
 */
@Composable
fun UndoCard(show: Boolean, bottom: Double, side: Double, reducedMotion: Boolean, onUndo: () -> Unit) {
    val card = Tokens.motion.card
    val density = LocalDensity.current.density
    val offset = (-card.offset * density).toInt()
    Box(Modifier.fillMaxSize().padding(start = side.dp, end = side.dp, bottom = bottom.dp), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(
            show,
            enter = fadeIn(tween(card.fadeIn)) + if (reducedMotion) EnterTransition.None else
                slideInVertically(tween(card.moveIn)) { offset } + scaleIn(tween(card.moveIn), card.scale.toFloat()),
            exit = fadeOut(tween(card.fadeOut)) + if (reducedMotion) ExitTransition.None else
                slideOutVertically(tween(card.moveOut)) { offset },
        ) {
            val c = Tokens.space.card
            val radius = Tokens.radius.card.dp
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = Tokens.size.cardMinHeight.dp)
                    .tokenShadow(Tokens.shadow.card, radius, Tokens.color.surface.card.color)
                    .background(Tokens.color.surface.card.color, RoundedCornerShape(radius))
                    .padding(start = c.paddingStart.dp, end = c.paddingEnd.dp, top = c.paddingVertical.dp, bottom = c.paddingVertical.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(c.gap.dp),
            ) {
                BasicText(Text.RECORDING_DELETED, Modifier.weight(1f), style = Tokens.typography.card.style())
                PrimaryButton(Text.UNDO, onClick = onUndo)
            }
        }
    }
}
