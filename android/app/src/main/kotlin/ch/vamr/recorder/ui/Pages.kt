package ch.vamr.recorder.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.Image
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import ch.vamr.core.AppState
import ch.vamr.core.Issue
import ch.vamr.core.Level
import ch.vamr.core.PageId
import ch.vamr.core.Recording
import ch.vamr.core.Row as StatusRow
import ch.vamr.core.RowState
import ch.vamr.core.Sensor
import ch.vamr.core.Setting
import ch.vamr.core.Text
import ch.vamr.core.formatDuration
import ch.vamr.core.formatSize
import ch.vamr.core.formatWhen
import ch.vamr.core.issues
import ch.vamr.core.recordingsSummary
import ch.vamr.core.rows
import ch.vamr.core.tokens.Tokens

/** What the pages can do; the screen wires these to events. */
class PageActions(
    val fix: (Sensor) -> Unit,
    val toggle: (Setting) -> Unit,
    val select: (String) -> Unit,
    val share: (String) -> Unit,
    val delete: (String) -> Unit,
    /** Opens one recording's folder, or with null the folder with all of them. */
    val showFolder: (String?) -> Unit,
)

/**
 * The three pages on the frosted feed, in large type without boxes; only pinned problems are solid
 * cards (design/src/render/ui/pages.ts).
 */
@Composable
fun PageContent(
    s: AppState,
    id: PageId,
    wallNow: Long,
    switchOn: (Setting) -> Double,
    thumbnail: @Composable (String?) -> ImageBitmap?,
    actions: PageActions,
    titleFocus: FocusRequester,
    reducedMotion: Boolean,
) {
    Column {
        BasicText(
            Text.pageTitle.getValue(id),
            Modifier
                .padding(bottom = Tokens.space.page.titleGap.dp)
                .semantics { heading() }
                .focusRequester(titleFocus)
                .focusable(),
            style = Tokens.typography.pageTitle.onFeed(),
        )
        when (id) {
            PageId.STATUS -> StatusPage(s, actions)
            PageId.SETTINGS -> SettingsPage(switchOn, { s.settings[it] }, actions)
            PageId.RECORDINGS -> RecordingsPage(s, wallNow, thumbnail, actions, reducedMotion)
        }
    }
}

@Composable
private fun StatusPage(s: AppState, actions: PageActions) {
    val pinned = issues(s)
    if (pinned.isNotEmpty()) {
        Column(
            Modifier.padding(bottom = Tokens.space.page.pinsBottom.dp),
            verticalArrangement = Arrangement.spacedBy(Tokens.space.page.pinGap.dp),
        ) {
            for (issue in pinned) Pin(issue, actions)
        }
    }
    Rows(rows(s)) { StatusRowView(it) }
}

@Composable
private fun <T> Rows(items: List<T>, content: @Composable (T) -> Unit) {
    Column {
        items.forEachIndexed { i, item ->
            if (i > 0) Box(Modifier.fillMaxWidth().height(Tokens.size.divider.dp).background(Tokens.color.divider.color))
            content(item)
        }
    }
}

@Composable
fun Badge(level: Level) {
    val (background, foreground) = when (level) {
        Level.WARNING -> Tokens.color.status.warning to Tokens.color.status.onWarning
        Level.ERROR -> Tokens.color.status.error to Tokens.color.status.onError
    }
    Box(Modifier.size(Tokens.size.badge.dp).background(background.color, CircleShape), contentAlignment = Alignment.Center) {
        DesignIcon(Icon.ALERT, Tokens.size.icon.badge, Tokens.size.icon.badgeStroke, foreground.color)
    }
}

@Composable
private fun Pin(issue: Issue, actions: PageActions) {
    val card = Tokens.space.card
    Row(
        Modifier
            .fillMaxWidth()
            .tokenShadow(Tokens.shadow.pinnedCard, Tokens.radius.card.dp, Tokens.color.surface.card.color)
            .background(Tokens.color.surface.card.color, RoundedCornerShape(Tokens.radius.card.dp))
            .padding(start = card.paddingStart.dp, end = card.paddingEnd.dp, top = card.paddingVertical.dp, bottom = card.paddingVertical.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(card.gap.dp),
    ) {
        Badge(issue.level)
        Column(Modifier.weight(1f)) {
            BasicText(issue.title, style = Tokens.typography.cardTitle.style())
            BasicText(issue.detail, style = Tokens.typography.detail.style(Tokens.color.text.tertiary.color))
        }
        val sensor = issue.id
        if (issue.action != null && sensor != null) PrimaryButton(issue.action!!) { actions.fix(sensor) }
    }
}

/** White pill with dark text: the one fix (Allow, Grant access, Retry). */
@Composable
fun PrimaryButton(label: String, typography: ch.vamr.core.tokens.Typography = Tokens.typography.action, vertical: Double = Tokens.space.button.paddingVertical, horizontal: Double = Tokens.space.button.paddingHorizontal, onClick: () -> Unit) {
    BasicText(
        label,
        Modifier
            .clip(CircleShape)
            .background(Tokens.color.action.background.color)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = horizontal.dp, vertical = vertical.dp),
        style = typography.style(Tokens.color.action.foreground.color),
        maxLines = 1,
    )
}

@Composable
private fun StatusRowView(r: StatusRow) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Tokens.size.row.minHeight.dp).alpha(if (r.state == RowState.OFF) Tokens.opacity.disabledRow.toFloat() else 1f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
    ) {
        Box(Modifier.width(Tokens.size.row.iconColumn.dp), contentAlignment = Alignment.Center) {
            DesignIcon(r.icon.icon(), Tokens.size.icon.drop, Tokens.size.icon.dropStroke, Tokens.color.text.primary.color, shadow = Tokens.shadow.text)
        }
        Column(Modifier.weight(1f)) {
            BasicText(r.name, style = Tokens.typography.rowTitle.onFeed())
            BasicText(r.detail, style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color))
        }
        Mark(r)
    }
}

@Composable
private fun Mark(r: StatusRow) {
    val gap = Tokens.space.page.markGap.dp
    val wordStyle = Tokens.typography.statusWord
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
        when (r.state) {
            RowState.HEALTHY -> {
                DesignIcon(Icon.CHECK, Tokens.size.icon.check, Tokens.size.icon.checkStroke, Tokens.color.status.healthy.color)
                BasicText(r.word, style = wordStyle.onFeed(Tokens.color.text.secondary.color), maxLines = 1)
            }
            RowState.WARNING, RowState.ERROR -> {
                val c = if (r.state == RowState.WARNING) Tokens.color.status.warning.color else Tokens.color.status.error.color
                Box(Modifier.size(Tokens.size.statusMark.dp).background(c, CircleShape))
                BasicText(r.word, style = wordStyle.onFeed(c), maxLines = 1)
            }
            else -> BasicText(r.word, style = wordStyle.onFeed(Tokens.color.text.secondary.color), maxLines = 1)
        }
    }
}

@Composable
private fun SettingsPage(switchOn: (Setting) -> Double, checked: (Setting) -> Boolean, actions: PageActions) {
    Rows(Setting.entries) { key ->
        val text = Text.settings.getValue(key)
        val on = switchOn(key)
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = Tokens.size.row.minHeight.dp)
                // The whole row is the switch, labelled by its text (behaviour.md, Accessibility).
                .toggleable(value = checked(key), role = Role.Switch) { actions.toggle(key) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
        ) {
            Column(Modifier.weight(1f)) {
                BasicText(text.name, style = Tokens.typography.rowTitle.onFeed())
                BasicText(text.detail, style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color))
            }
            Switch(on)
        }
    }
    BasicText(
        Text.SETTINGS_FOOTNOTE,
        Modifier.padding(top = Tokens.space.page.footnoteTop.dp),
        style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color),
    )
}

/** The switch, drawn at [on] between off (0) and on (1) as it animates. */
@Composable
private fun Switch(on: Double) {
    val t = Tokens.size.switch
    val c = on.toFloat().coerceIn(0f, 1f)
    Canvas(Modifier.size(t.width.dp, t.height.dp)) {
        val track = lerp(Tokens.color.surface.control.color, Tokens.color.switch.trackOn.color, c)
        val outline = lerp(Tokens.color.switch.outlineOff.color, Tokens.color.switch.trackOn.color, c)
        val r = size.height / 2
        drawRoundRect(track, cornerRadius = CornerRadius(r, r))
        val ow = t.outline.dp.toPx()
        drawRoundRect(outline, topLeft = Offset(ow / 2, ow / 2), size = Size(size.width - ow, size.height - ow), cornerRadius = CornerRadius(r - ow / 2, r - ow / 2), style = Stroke(ow))
        val knob = (t.knobOff + (t.knobOn - t.knobOff) * c).dp.toPx()
        val insetOff = Tokens.space.switchKnobOff.dp.toPx()
        val insetOn = Tokens.space.switchKnobOn.dp.toPx()
        val inset = insetOff + (insetOn - insetOff) * c
        val travel = size.width - t.knobOn.dp.toPx() - 2 * insetOn
        val knobColor = lerp(Tokens.color.switch.knobOff.color, Tokens.color.switch.knobOn.color, c)
        drawCircle(knobColor, knob / 2, Offset(inset + on.toFloat() * travel + knob / 2, inset + knob / 2))
    }
}

@Composable
private fun RecordingsPage(s: AppState, wallNow: Long, thumbnail: @Composable (String?) -> ImageBitmap?, actions: PageActions, reducedMotion: Boolean) {
    val list = s.recordings
    val selected = s.page?.selected
    Row(
        Modifier.fillMaxWidth().padding(bottom = Tokens.space.page.headerGap.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
    ) {
        BasicText(recordingsSummary(list), Modifier.weight(1f), style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color))
        Row(
            Modifier.clickable(role = Role.Button) { actions.showFolder(null) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.markGap.dp),
        ) {
            DesignIcon(Icon.FOLDER, Tokens.size.icon.link, Tokens.size.icon.dropStroke, Tokens.color.text.primary.color, shadow = Tokens.shadow.text)
            BasicText(Text.SHOW_FOLDER, style = Tokens.typography.action.onFeed())
        }
    }
    if (list.isEmpty()) {
        BasicText(
            Text.NO_RECORDINGS,
            Modifier.padding(vertical = Tokens.space.page.titleGap.dp),
            style = Tokens.typography.feedMessageBody.onFeed(Tokens.color.text.tertiary.color),
        )
        return
    }
    Rows(list) { r -> RecordingRow(r, r.id == selected, wallNow, thumbnail, actions, reducedMotion) }
}

@Composable
private fun RecordingRow(r: Recording, selected: Boolean, wallNow: Long, thumbnail: @Composable (String?) -> ImageBitmap?, actions: PageActions, reducedMotion: Boolean) {
    // Our own highlight instead of the platform's ripple (behaviour.md, Recordings): rounded,
    // past the content on both sides, clear of the dividers; lit while pressed or open.
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val lit by animateFloatAsState(if (pressed || selected) 1f else 0f, tween(Tokens.motion.card.fadeIn.durationMs.toInt()), label = "highlight")
    val spring = Tokens.motion.spring.row
    val scale by animateFloatAsState(
        if (pressed && !reducedMotion) Tokens.motion.press.scale.toFloat() else 1f,
        if (reducedMotion) snap() else spring(spring.dampingRatio.toFloat(), spring.stiffness.toFloat()),
        label = "press",
    )
    val outset = Tokens.space.row.highlightOutset.dp
    val inset = Tokens.space.row.highlightInset.dp
    val radius = Tokens.radius.row.dp
    val highlight = Tokens.color.surface.pressed.color
    Column(
        Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .drawBehind {
                if (lit <= 0f) return@drawBehind
                drawRoundRect(
                    highlight.copy(alpha = highlight.alpha * lit),
                    topLeft = Offset(-outset.toPx(), inset.toPx()),
                    size = Size(size.width + 2 * outset.toPx(), size.height - 2 * inset.toPx()),
                    cornerRadius = CornerRadius(radius.toPx()),
                )
            },
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(interaction, indication = null, role = Role.Button, onClickLabel = if (selected) "Hide actions" else "Show actions") { actions.select(r.id) }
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
                BasicText("${formatDuration(r.durationMs)} · ${formatSize(r.sizeBytes)}", style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color))
            }
        }
        if (selected) {
            // Three equal pills across the row.
            Row(
                Modifier.padding(bottom = Tokens.space.page.rowGap.dp),
                horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.actionsGap.dp),
            ) {
                SecondaryButton(Icon.SHARE, Text.SHARE, Tokens.color.text.primary.color, Modifier.weight(1f)) { actions.share(r.id) }
                SecondaryButton(Icon.FOLDER, Text.FOLDER, Tokens.color.text.primary.color, Modifier.weight(1f)) { actions.showFolder(r.id) }
                SecondaryButton(Icon.DELETE, Text.DELETE, Tokens.color.text.danger.color, Modifier.weight(1f)) { actions.delete(r.id) }
            }
        }
    }
}

@Composable
private fun SecondaryButton(icon: Icon, label: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier
            .clip(CircleShape)
            .background(Tokens.color.surface.control.color)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = Tokens.space.button.paddingVertical.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tokens.space.button.iconGap.dp, Alignment.CenterHorizontally),
    ) {
        DesignIcon(icon, Tokens.size.icon.action, Tokens.size.icon.dropStroke, color)
        BasicText(label, style = Tokens.typography.action.style(color), maxLines = 1)
    }
}
