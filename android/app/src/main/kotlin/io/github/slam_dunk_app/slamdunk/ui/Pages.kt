package io.github.slam_dunk_app.slamdunk.ui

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
import androidx.compose.runtime.Composable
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
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.github.slam_dunk_app.core.NetworkAccess
import io.github.slam_dunk_app.core.AppState
import io.github.slam_dunk_app.core.Event
import io.github.slam_dunk_app.core.laptopDetail
import io.github.slam_dunk_app.core.Capability
import io.github.slam_dunk_app.core.Has
import io.github.slam_dunk_app.core.capabilities
import io.github.slam_dunk_app.core.FRAME_RATES
import io.github.slam_dunk_app.core.ExposureChoice
import io.github.slam_dunk_app.core.FrameRateSetting
import io.github.slam_dunk_app.core.cameraCapabilities
import io.github.slam_dunk_app.core.choiceInUse
import io.github.slam_dunk_app.core.exposureLabel
import io.github.slam_dunk_app.core.exposureLine
import io.github.slam_dunk_app.core.exposureNote
import io.github.slam_dunk_app.core.exposureSegment
import io.github.slam_dunk_app.core.unavailableExposure
import io.github.slam_dunk_app.core.frameRate
import io.github.slam_dunk_app.core.frameRateLabel
import io.github.slam_dunk_app.core.frameRateNote
import io.github.slam_dunk_app.core.unavailableChoice
import io.github.slam_dunk_app.core.CameraChoiceView
import io.github.slam_dunk_app.core.CameraSetting
import io.github.slam_dunk_app.core.NoteLevel
import io.github.slam_dunk_app.core.cameraChoice
import io.github.slam_dunk_app.core.cameraLabel
import io.github.slam_dunk_app.core.cameraNote
import io.github.slam_dunk_app.core.cameraOptions
import io.github.slam_dunk_app.core.Issue
import io.github.slam_dunk_app.core.Level
import io.github.slam_dunk_app.core.PageId
import io.github.slam_dunk_app.core.Recording
import io.github.slam_dunk_app.core.Row as StatusRow
import io.github.slam_dunk_app.core.RowState
import io.github.slam_dunk_app.core.Sensor
import io.github.slam_dunk_app.core.Setting
import io.github.slam_dunk_app.core.Text
import io.github.slam_dunk_app.core.formatDuration
import io.github.slam_dunk_app.core.formatSize
import io.github.slam_dunk_app.core.formatWhen
import io.github.slam_dunk_app.core.issues
import io.github.slam_dunk_app.core.recordingsSummary
import io.github.slam_dunk_app.core.resultSummary
import io.github.slam_dunk_app.core.GRIDS
import io.github.slam_dunk_app.core.GridSetting
import io.github.slam_dunk_app.core.Note
import io.github.slam_dunk_app.core.exposureFits
import io.github.slam_dunk_app.core.grid
import io.github.slam_dunk_app.core.gridLabel
import io.github.slam_dunk_app.core.gridSegment
import io.github.slam_dunk_app.core.possibleRates
import io.github.slam_dunk_app.core.rows
import io.github.slam_dunk_app.core.tokens.Tokens

/** What the pages can do; the screen wires these to events. */
class PageActions(
    val fix: (Sensor) -> Unit,
    val toggle: (Setting) -> Unit,
    /** Tap on a rate of the frame rate control. */
    val pickFrameRate: (Int) -> Unit,
    /** Tap on a segment of the exposure control. */
    val pickExposure: (ExposureChoice) -> Unit,
    /** Tap on a segment of the power grid control, by mains frequency. */
    val pickGrid: (Int) -> Unit,
    /** Tap on a segment of the compression control: lossless or JPEG. */
    val pickCompression: (Boolean) -> Unit,
    /** Tap on a camera of the camera list, by id. */
    val pickCamera: (String) -> Unit,
    /** A fix that leads to another page. */
    val openPage: (PageId) -> Unit,
    val select: (String) -> Unit,
    val share: (String) -> Unit,
    val delete: (String) -> Unit,
    /** Opens one recording's folder, or with null the folder with all of them. */
    val showFolder: (String?) -> Unit,
    /** The calibration pages' own events. */
    val send: (Event) -> Unit,
    val printBoard: () -> Unit,
    val importCalibration: () -> Unit,
    /** Share in a calibration's details: its id, or [io.github.slam_dunk_app.core.factoryId] of a camera. */
    val shareCalibration: (String) -> Unit,
    val saveCalibration: (String) -> Unit,
    /** Allow on the local network card: ask the system. */
    val allowLocalNetwork: () -> Unit,
    val removeLaptop: (String) -> Unit,
)

/**
 * The pages on the frosted feed, in large type without boxes; only pinned problems are solid
 * cards (design/src/render/ui/pages.ts).
 */
@Composable
fun PageContent(
    s: AppState,
    id: PageId,
    wallNow: Long,
    switchOn: (Setting) -> Double,
    /** The frame rate control's thumb (a segment index, moving; NaN if none) and how enabled it looks (0–1). */
    frameRateThumb: () -> Double,
    frameRatesEnabled: () -> Double,
    /** The exposure control's thumb; it is never greyed out. */
    exposureThumb: () -> Double,
    /** The power grid control's, likewise. */
    gridThumb: () -> Double,
    gridEnabled: () -> Double,
    /** The camera list's, likewise: its thumb is a row index. */
    cameraThumb: () -> Double,
    camerasEnabled: () -> Double,
    /** The compression control's thumb; never greyed out either. */
    compressionThumb: () -> Double,
    thumbnail: @Composable (String?) -> ImageBitmap?,
    actions: PageActions,
    titleFocus: FocusRequester,
    reducedMotion: Boolean,
) {
    Column {
        BasicText(
            pageTitle(s, id),
            Modifier
                .padding(bottom = Tokens.space.page.titleGap.dp)
                .semantics { heading() }
                .focusRequester(titleFocus)
                .focusable(),
            style = Tokens.typography.pageTitle.onFeed(),
        )
        when (id) {
            PageId.STATUS -> StatusPage(s, actions)
            PageId.SETTINGS -> {
                val thumbs = SegmentedMotion(frameRateThumb, frameRatesEnabled, exposureThumb, gridThumb, gridEnabled, cameraThumb, camerasEnabled, compressionThumb)
                SettingsPage(s, switchOn, thumbs, actions)
                Laptops(s, wallNow, actions)
            }
            PageId.RECORDINGS -> RecordingsPage(s, wallNow, thumbnail, actions, reducedMotion)
            PageId.CALIBRATION -> CalibrationPage(s, wallNow, actions, reducedMotion)
            PageId.NEW_CALIBRATION -> NewCalibrationPage(s, wallNow, actions, reducedMotion)
        }
    }
}

/** A page's title; that of a calibration's result is how it came out. */
fun pageTitle(s: AppState, id: PageId): String =
    s.calibrationResult?.takeIf { id == PageId.NEW_CALIBRATION }?.let { resultSummary(it).verdict } ?: Text.pageTitle.getValue(id)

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
    val lines = capabilities(s)
    Rows(rows(s)) { r ->
        Column {
            StatusRowView(r)
            val caps = lines[r.id].orEmpty()
            if (caps.isNotEmpty()) {
                Column(
                    Modifier.padding(
                        start = (Tokens.size.row.iconColumn + Tokens.space.page.rowGap).dp,
                        bottom = Tokens.space.page.capabilitiesBottom.dp,
                    ),
                ) {
                    for (c in caps) CapabilityLine(c)
                }
            }
        }
    }
}

/** A capability line: check, cross or question mark, its name, and its value on the right. */
@Composable
private fun CapabilityLine(c: Capability) {
    val tertiary = Tokens.color.text.tertiary.color
    val (icon, color) = when (c.has) {
        Has.YES -> Icon.CHECK to Tokens.color.status.healthy.color
        Has.NO -> Icon.CLOSE to tertiary
        Has.UNKNOWN -> Icon.HELP to tertiary
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = Tokens.size.row.capabilityHeight.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.capabilityGap.dp),
    ) {
        DesignIcon(icon, Tokens.size.icon.capability, Tokens.size.icon.capabilityStroke, color, shadow = Tokens.shadow.text)
        BasicText(
            c.name,
            Modifier.weight(1f),
            style = Tokens.typography.detail.onFeed(if (c.has == Has.YES) Tokens.color.text.secondary.color else tertiary),
        )
        BasicText(c.value, style = Tokens.typography.detail.onFeed(tertiary), maxLines = 1)
    }
}

@Composable
fun <T> Rows(items: List<T>, content: @Composable (T) -> Unit) {
    Column {
        items.forEachIndexed { i, item ->
            if (i > 0) Box(Modifier.fillMaxWidth().height(Tokens.size.divider.dp).background(Tokens.color.divider.color))
            content(item)
        }
    }
}

@Composable
fun Badge(level: Level) = when (level) {
    Level.WARNING -> Badge(Icon.ALERT, Tokens.color.status.warning.color, Tokens.color.status.onWarning.color)
    Level.ERROR -> Badge(Icon.ALERT, Tokens.color.status.error.color, Tokens.color.status.onError.color)
}

/** A card's badge: an icon on a disc. Pairing cards have the laptop or a check (behaviour.md, "Laptops"). */
@Composable
fun Badge(icon: Icon, background: Color, foreground: Color) {
    Box(Modifier.size(Tokens.size.badge.dp).background(background, CircleShape), contentAlignment = Alignment.Center) {
        DesignIcon(icon, Tokens.size.icon.badge, Tokens.size.icon.badgeStroke, foreground)
    }
}

@Composable
private fun Pin(issue: Issue, actions: PageActions, trailing: (@Composable () -> Unit)? = null) {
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
        val opens = issue.opens
        val action = issue.action
        if (trailing != null) {
            trailing()
        } else if (action != null && opens != null) {
            PrimaryButton(action) { actions.openPage(opens) }
        } else if (action != null && sensor != null) {
            PrimaryButton(action) { actions.fix(sensor) }
        }
    }
}

/** White pill with dark text: the one fix (Allow, Grant access, Retry). */
@Composable
fun PrimaryButton(label: String, typography: io.github.slam_dunk_app.core.tokens.Typography = Tokens.typography.action, vertical: Double = Tokens.space.button.paddingVertical, horizontal: Double = Tokens.space.button.paddingHorizontal, onClick: () -> Unit) {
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
private fun SettingsPage(s: AppState, switchOn: (Setting) -> Double, m: SegmentedMotion, actions: PageActions) {
    // Calibration first, so that it is easy to find. The camera before the frame rates, which depend on it. Magnetometer and barometer only where the
    // device has them.
    val sensors = listOf(Setting.IMU, Setting.GPS, Setting.MAGNETOMETER, Setting.BAROMETER).filter {
        when (it) {
            Setting.MAGNETOMETER -> s.measurements.magnetometer != null
            Setting.BAROMETER -> s.measurements.barometer != null
            else -> true
        }
    }
    val blocks: List<Any> = listOf("calibration", "camera", "frameRate", "exposure", "grid", "compression") + sensors
    Rows(blocks) { key ->
        when (key) {
            "calibration" -> CalibrationRow(s, actions)
            "camera" -> CameraSettings(s, switchOn(Setting.AUTO_CAMERA), m.cameraThumb(), m.camerasEnabled(), actions)
            "frameRate" -> SettingBlock {
                AutoHead(Setting.AUTO_FRAME_RATE, s.settings[Setting.AUTO_FRAME_RATE], switchOn(Setting.AUTO_FRAME_RATE), actions)
                FrameRates(s, m.frameRateThumb(), m.frameRatesEnabled(), actions)
            }
            "exposure" -> SettingBlock {
                SettingHead(Text.exposure.name, null)
                Exposures(s, m.exposureThumb(), actions)
            }
            "grid" -> SettingBlock {
                AutoHead(Setting.AUTO_GRID, s.settings[Setting.AUTO_GRID], switchOn(Setting.AUTO_GRID), actions)
                Grids(s, m.gridThumb(), m.gridEnabled(), actions)
            }
            "compression" -> SettingBlock {
                SettingHead(Text.compression.name, null)
                Compression(s, m.compressionThumb(), actions)
            }
            is Setting -> SwitchRow(key, s.settings[key], switchOn(key), actions)
        }
    }
}

/** A setting with a control: its head, the control and the lines below, as one block without dividers. */
@Composable
private fun SettingBlock(content: @Composable () -> Unit) {
    Column(Modifier.padding(bottom = Tokens.space.segmented.end.dp)) { content() }
}

/**
 * The head of a setting with a control: the name on a line as high as a switch, [trailing] (an
 * "Auto" switch) beside it, and the detail under both at full width. The same space above the name
 * in every block, whatever follows.
 */
@Composable
private fun SettingHead(name: String, detail: String?, trailing: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = Tokens.space.row.paddingVertical.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = Tokens.size.switch.height.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
        ) {
            BasicText(name, Modifier.weight(1f), style = Tokens.typography.rowTitle.onFeed())
            trailing?.invoke()
        }
        if (detail != null) {
            BasicText(detail, style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color))
        }
    }
}

/**
 * The head of a setting with an Automatic switch: its name and what it is, then "Auto" and the
 * switch, which take the tap together and are labelled for screen readers as "Automatic …".
 */
@Composable
private fun AutoHead(key: Setting, checked: Boolean, on: Double, actions: PageActions) {
    val text = Text.settings.getValue(key)
    SettingHead(text.name, text.detail) {
        Row(
            Modifier
                .toggleable(value = checked, role = Role.Switch) { actions.toggle(key) }
                .semantics(mergeDescendants = true) { contentDescription = text.label ?: text.name },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
        ) {
            BasicText(
                Text.AUTO,
                Modifier.clearAndSetSemantics {},
                style = Tokens.typography.detail.onFeed(Tokens.color.text.secondary.color),
                maxLines = 1,
            )
            Switch(on)
        }
    }
}

/** A line under a control: what the choice in use does. */
@Composable
private fun LineBelow(text: String) {
    BasicText(
        text,
        Modifier.padding(top = Tokens.space.segmented.below.dp),
        style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color),
    )
}

/** What asks for network access: the system's dialog, or the app's settings once only they can. */
internal fun allowText(access: NetworkAccess): String = if (access == NetworkAccess.BLOCKED) Text.OPEN_SETTINGS else Text.ALLOW

/** The paired laptops, the last block of settings (behaviour.md, "Settings", "Laptops"). */
@Composable
private fun Laptops(s: AppState, wallNow: Long, actions: PageActions) {
    Box(Modifier.fillMaxWidth().height(Tokens.size.divider.dp).background(Tokens.color.divider.color))
    Column(Modifier.semantics { contentDescription = Text.LAPTOPS_GROUP }) {
        // Only paired laptops need it; a code in view says so on its own card.
        if (s.permissions.localNetwork != NetworkAccess.GRANTED && s.laptops.isNotEmpty()) {
            Box(Modifier.padding(vertical = Tokens.space.page.rowGap.dp)) {
                Pin(
                    Issue(
                        id = null, level = Level.WARNING, title = Text.localNetworkPin.name,
                        detail = Text.localNetworkPin.detail, action = null, card = null,
                    ),
                    actions,
                    trailing = { PrimaryButton(allowText(s.permissions.localNetwork)) { actions.allowLocalNetwork() } },
                )
            }
        }
        if (s.laptops.isEmpty()) {
            LaptopRow(Text.noLaptop.name, Text.noLaptop.detail, null)
        } else {
            Rows(s.laptops) { l ->
                LaptopRow(l.name, laptopDetail(s, l, wallNow)) {
                    BasicText(
                        Text.REMOVE,
                        Modifier
                            .clickable(role = Role.Button, onClickLabel = "${Text.REMOVE} ${l.name}") { actions.removeLaptop(l.id) }
                            .padding(vertical = Tokens.space.button.paddingVertical.dp),
                        style = Tokens.typography.action.onFeed(Tokens.color.text.danger.color),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun LaptopRow(name: String, detail: String, trailing: (@Composable () -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Tokens.size.row.minHeight.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
    ) {
        Box(Modifier.width(Tokens.size.row.iconColumn.dp), contentAlignment = Alignment.Center) {
            DesignIcon(Icon.LAPTOP, Tokens.size.icon.drop, Tokens.size.icon.dropStroke, Tokens.color.text.primary.color, shadow = Tokens.shadow.text)
        }
        Column(Modifier.weight(1f)) {
            BasicText(name, style = Tokens.typography.rowTitle.onFeed())
            BasicText(detail, style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color))
        }
        trailing?.invoke()
    }
}

@Composable
private fun SwitchRow(key: Setting, checked: Boolean, on: Double, actions: PageActions) {
    val text = Text.settings.getValue(key)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Tokens.size.row.minHeight.dp)
            // The whole row is the switch, labelled by its text (behaviour.md, Accessibility).
            .toggleable(value = checked, role = Role.Switch) { actions.toggle(key) }
            // Room above and below once the text wraps.
            .padding(vertical = Tokens.space.row.paddingVertical.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
    ) {
        Column(Modifier.weight(1f)) {
            BasicText(text.name, style = Tokens.typography.rowTitle.onFeed())
            text.detail?.let { BasicText(it, style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color)) }
        }
        Switch(on)
    }
}

/**
 * The camera setting: the Automatic switch and the camera list below it, as one block; a plain row
 * where there's only one camera; the switch and a note in place of the list without camera access.
 */
@Composable
private fun CameraSettings(s: AppState, on: Double, thumb: Double, enabled: Double, actions: PageActions) {
    when (val choice = cameraChoice(s)) {
        is CameraChoiceView.Only -> Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = Tokens.size.row.minHeight.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                BasicText(Text.CAMERA, style = Tokens.typography.rowTitle.onFeed())
                BasicText(choice.detail, style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color))
            }
        }
        else -> Column(Modifier.padding(bottom = Tokens.space.segmented.end.dp)) {
            AutoHead(Setting.AUTO_CAMERA, s.settings[Setting.AUTO_CAMERA], on, actions)
            if (choice is CameraChoiceView.NoAccess) {
                BasicText(
                    choice.note,
                    Modifier.padding(top = Tokens.space.segmented.below.dp),
                    style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color),
                )
            } else {
                Cameras(s, thumb, enabled, actions)
            }
        }
    }
}

/**
 * The camera list: the frame rates' segmented control on its side, one camera per row, its name on
 * the left and its detail on the right. The camera in use is under a solid thumb at [thumb] (a row
 * index, sliding); the list is greyed out by [enabled] while Automatic is on. Then the note.
 */
@Composable
private fun Cameras(s: AppState, thumb: Double, enabled: Double, actions: PageActions) {
    val t = Tokens.size.segmented
    val auto = s.settings.camera == CameraSetting.Auto
    val dim = Tokens.opacity.disabledRow
    val thumbColor = Tokens.color.segmented.thumb.color
    Column(
        Modifier
            .padding(top = Tokens.space.segmented.above.dp)
            .fillMaxWidth()
            .graphicsLayer { alpha = (dim + (1 - dim) * enabled.coerceIn(0.0, 1.0)).toFloat() }
            .background(Tokens.color.segmented.track.color, RoundedCornerShape((t.row / 2 + t.inset).dp))
            .padding(t.inset.dp)
            .drawBehind {
                if (!thumb.isNaN()) {
                    val h = t.row.dp.toPx()
                    drawRoundRect(thumbColor, Offset(0f, h * thumb.toFloat()), Size(size.width, h), CornerRadius(h / 2))
                }
            }
            .selectableGroup()
            .semantics {
                contentDescription = Text.CAMERA_GROUP
                if (auto) disabled()
            },
    ) {
        for (o in cameraOptions(s)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(t.row.dp)
                    .alpha(if (o.available) 1f else Tokens.opacity.unavailableSegment.toFloat())
                    .then(
                        if (o.chosenButUnavailable) {
                            Modifier.border(t.outline.dp, Tokens.color.segmented.outline.color, CircleShape)
                        } else {
                            Modifier
                        },
                    )
                    .clip(CircleShape)
                    .selectable(selected = o.inUse, enabled = !auto && o.available, role = Role.RadioButton) { actions.pickCamera(o.id) }
                    .semantics { contentDescription = cameraLabel(o) }
                    .padding(horizontal = Tokens.space.button.paddingHorizontal.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
            ) {
                val onThumb = Tokens.color.segmented.thumbText.color
                BasicText(
                    o.name,
                    Modifier.weight(1f),
                    style = if (o.inUse) Tokens.typography.segment.style(onThumb) else Tokens.typography.segment.onFeed(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val detail = if (o.inUse) Tokens.typography.detail.style(onThumb) else Tokens.typography.detail.onFeed(Tokens.color.text.secondary.color)
                BasicText(o.detail, style = detail.copy(fontFeatureSettings = "tnum"), maxLines = 1)
            }
        }
    }
    val note = cameraNote(s)
    if (note != null) {
        val color = if (note.level == NoteLevel.WARNING) Tokens.color.status.warning.color else Tokens.color.text.tertiary.color
        BasicText(note.text, Modifier.padding(top = Tokens.space.segmented.below.dp), style = Tokens.typography.detail.onFeed(color))
    }
}

/**
 * The frame rates below the Automatic switch: one segment per rate, the rate in use under a solid
 * thumb at [thumb] (a segment index, sliding), greyed out by [enabled] while Automatic is on. Then
 * the note about a chosen rate the camera can't do.
 */
@Composable
private fun FrameRates(s: AppState, thumb: Double, enabled: Double, actions: PageActions) {
    val auto = s.settings.frameRate == FrameRateSetting.Auto
    val available = s.possibleRates()
    val used = s.frameRate()
    val chosen = unavailableChoice(s.settings.frameRate, available)
    val segments = FRAME_RATES.map { fps ->
        Segment(fps.toString(), frameRateLabel(fps, fps == chosen), fps in available, fps == used, fps == chosen) {
            actions.pickFrameRate(fps)
        }
    }
    Segmented(Text.FRAME_RATE_GROUP, segments, thumb, enabled, takesTaps = !auto)
    NoteBelow(frameRateNote(s))
}

/**
 * The exposure choices, like the frame rates: the choice that applies under the thumb. Then the
 * line saying what it does, and the note about a time the camera can't do.
 */
@Composable
private fun Exposures(s: AppState, thumb: Double, actions: PageActions) {
    val on = s.settings.exposure
    val manual = s.cameraCapabilities().manualExposure
    val used = choiceInUse(on, manual)
    val chosen = unavailableExposure(on, manual)
    val mains = s.grid()
    val segments = ExposureChoice.ALL.map { c ->
        val can = c !is ExposureChoice.Periods || (manual && s.exposureFits(c))
        Segment(exposureSegment(c, mains), exposureLabel(c, mains, c == chosen), can, c == used, c == chosen) { actions.pickExposure(c) }
    }
    Segmented(Text.EXPOSURE_GROUP, segments, thumb, 1.0, takesTaps = true)
    LineBelow(exposureLine(used, mains))
    NoteBelow(exposureNote(s))
}

/** The compression control, JPEG or lossless, and the line saying what the one in use does. */
@Composable
private fun Compression(s: AppState, thumb: Double, actions: PageActions) {
    val segments = Text.COMPRESSION.map { o ->
        Segment(o.text, o.text, true, o.lossless == s.settings.losslessImages, false) { actions.pickCompression(o.lossless) }
    }
    Segmented(Text.COMPRESSION_GROUP, segments, thumb, 1.0, takesTaps = true)
    Text.COMPRESSION.firstOrNull { it.lossless == s.settings.losslessImages }?.let { LineBelow(it.line) }
}

/**
 * The power grid below its Automatic switch: greyed out while automatic, then showing the grid
 * guessed.
 */
@Composable
private fun Grids(s: AppState, thumb: Double, enabled: Double, actions: PageActions) {
    val used = s.grid()
    val segments = GRIDS.map { hz -> Segment(gridSegment(hz), gridLabel(hz), true, hz == used, false) { actions.pickGrid(hz) } }
    Segmented(Text.GRID_GROUP, segments, thumb, enabled, takesTaps = s.settings.grid != GridSetting.Auto)
}

/** The settings page's segmented controls: where each one's thumb is and how enabled it looks. */
class SegmentedMotion(
    val frameRateThumb: () -> Double,
    val frameRatesEnabled: () -> Double,
    val exposureThumb: () -> Double,
    val gridThumb: () -> Double,
    val gridEnabled: () -> Double,
    val cameraThumb: () -> Double,
    val camerasEnabled: () -> Double,
    val compressionThumb: () -> Double,
)

/** A segment of a segmented control: its text, what a screen reader says, and its state. */
internal class Segment(
    val text: String,
    val label: String,
    val available: Boolean,
    val inUse: Boolean,
    /** Chosen, but not available: outlined. */
    val chosen: Boolean,
    val pick: () -> Unit,
)

/**
 * A segmented control: the segment in use under a solid thumb at [thumb] (a segment index,
 * sliding), greyed out by [enabled], and taking taps on available segments if [takesTaps].
 */
@Composable
internal fun Segmented(group: String, segments: List<Segment>, thumb: Double, enabled: Double, takesTaps: Boolean) {
    val t = Tokens.size.segmented
    val dim = Tokens.opacity.disabledRow
    val thumbColor = Tokens.color.segmented.thumb.color
    Row(
        Modifier
            .padding(top = Tokens.space.segmented.above.dp)
            .fillMaxWidth()
            .height(t.height.dp)
            .graphicsLayer { alpha = (dim + (1 - dim) * enabled.coerceIn(0.0, 1.0)).toFloat() }
            .background(Tokens.color.segmented.track.color, CircleShape)
            .padding(t.inset.dp)
            .drawBehind {
                if (!thumb.isNaN()) {
                    val w = size.width / segments.size
                    drawRoundRect(thumbColor, Offset(w * thumb.toFloat(), 0f), Size(w, size.height), CornerRadius(size.height / 2))
                }
            }
            .selectableGroup()
            .semantics {
                contentDescription = group
                if (!takesTaps) disabled()
            },
    ) {
        for (seg in segments) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .alpha(if (seg.available) 1f else Tokens.opacity.unavailableSegment.toFloat())
                    .then(
                        if (seg.chosen) {
                            Modifier.border(t.outline.dp, Tokens.color.segmented.outline.color, CircleShape)
                        } else {
                            Modifier
                        },
                    )
                    .clip(CircleShape)
                    .selectable(selected = seg.inUse, enabled = takesTaps && seg.available, role = Role.RadioButton) { seg.pick() }
                    .semantics { contentDescription = seg.label },
                contentAlignment = Alignment.Center,
            ) {
                val style = if (seg.inUse) {
                    Tokens.typography.segment.style(Tokens.color.segmented.thumbText.color)
                } else {
                    Tokens.typography.segment.onFeed()
                }
                BasicText(seg.text, style = style.copy(fontFeatureSettings = "tnum"), maxLines = 1)
            }
        }
    }
}

/** The note below a segmented control, if any: a choice that can't be used, or why one can't be picked. */
@Composable
private fun NoteBelow(note: Note?) {
    if (note == null) return
    val color = if (note.level == NoteLevel.WARNING) Tokens.color.status.warning.color else Tokens.color.text.tertiary.color
    BasicText(note.text, Modifier.padding(top = Tokens.space.segmented.below.dp), style = Tokens.typography.detail.onFeed(color))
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
