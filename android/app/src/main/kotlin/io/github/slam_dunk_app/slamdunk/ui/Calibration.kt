package io.github.slam_dunk_app.slamdunk.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.slam_dunk_app.core.AppState
import io.github.slam_dunk_app.core.CALIBRATION_KINDS
import io.github.slam_dunk_app.core.Calibrating
import io.github.slam_dunk_app.core.CalibrationCamera
import io.github.slam_dunk_app.core.CalibrationResult
import io.github.slam_dunk_app.core.Event
import io.github.slam_dunk_app.core.Fact
import io.github.slam_dunk_app.core.Level
import io.github.slam_dunk_app.core.NoteLevel
import io.github.slam_dunk_app.core.PageId
import io.github.slam_dunk_app.core.RESULT
import io.github.slam_dunk_app.core.Step
import io.github.slam_dunk_app.core.Text
import io.github.slam_dunk_app.core.Viewport
import io.github.slam_dunk_app.core.BoardSquareFrom
import io.github.slam_dunk_app.core.boardSquareMm
import io.github.slam_dunk_app.core.boardSquareText
import io.github.slam_dunk_app.core.calibrationCameras
import io.github.slam_dunk_app.core.calibrationDetail
import io.github.slam_dunk_app.core.calibrationHint
import io.github.slam_dunk_app.core.calibrationInUse
import io.github.slam_dunk_app.core.calibrationName
import io.github.slam_dunk_app.core.calibrationSteps
import io.github.slam_dunk_app.core.calibrationValues
import io.github.slam_dunk_app.core.canShareOwnValues
import io.github.slam_dunk_app.core.chosenCalibration
import io.github.slam_dunk_app.core.factoryId
import io.github.slam_dunk_app.core.factoryValues
import io.github.slam_dunk_app.core.imuUsable
import io.github.slam_dunk_app.core.newCalibrationIntro
import io.github.slam_dunk_app.core.ownValues
import io.github.slam_dunk_app.core.ownValuesDetail
import io.github.slam_dunk_app.core.recordingCalibration
import io.github.slam_dunk_app.core.resultSummary
import io.github.slam_dunk_app.core.savedCalibrations
import io.github.slam_dunk_app.core.tokens.Tokens
import io.github.slam_dunk_app.core.usable
import io.github.slam_dunk_app.slamdunk.calibration.Coverage

/** At the top of the settings: what recordings carry, and the way to the calibration page. */
@Composable
fun CalibrationRow(s: AppState, actions: PageActions) {
    val inUse = calibrationInUse(s)
    LinkRow(onClick = { actions.openPage(PageId.CALIBRATION) }) {
        Column(Modifier.weight(1f)) {
            BasicText(Text.CALIBRATION, style = Tokens.typography.rowTitle.onFeed())
            BasicText(inUse.text, style = Tokens.typography.detail.onFeed(if (inUse.level == NoteLevel.WARNING) Tokens.color.status.warning.color else Tokens.color.text.tertiary.color))
        }
        Chevron(0f)
    }
}

/** A whole row that leads somewhere or opens something, with a [Chevron] at its right end. */
@Composable
private fun LinkRow(onClick: () -> Unit, expanded: Boolean? = null, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Tokens.size.row.minHeight.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { if (expanded != null) expandable(expanded) { onClick() } },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
        content = content,
    )
}

/** For screen readers: collapsed or expanded, with the action that changes it. */
private fun SemanticsPropertyReceiver.expandable(expanded: Boolean, toggle: () -> Unit) {
    if (expanded) collapse { toggle(); true } else expand { toggle(); true }
}

/** It points to the right, turned by [degrees]: down for what opens below, up while that is open. */
@Composable
private fun Chevron(degrees: Float) =
    DesignIcon(Icon.CHEVRON, Tokens.size.icon.action, Tokens.size.icon.dropStroke, Tokens.color.text.secondary.color, Modifier.rotate(degrees), shadow = Tokens.shadow.text)

@Composable
private fun ExpandChevron(open: Boolean) = Chevron(if (open) -90f else 90f)

/** A row of pills: a page's or a calibration's actions. */
@Composable
private fun Pills(top: Double = Tokens.space.page.actionsTop, content: @Composable RowScope.() -> Unit) {
    val page = Tokens.space.page
    Row(
        Modifier.fillMaxWidth().padding(top = top.dp, bottom = page.rowGap.dp),
        horizontalArrangement = Arrangement.spacedBy(page.actionsGap.dp),
        content = content,
    )
}

/** Small print on a page. */
@Composable
private fun Detail(text: String, color: Color = Tokens.color.text.tertiary.color, modifier: Modifier = Modifier) =
    BasicText(text, modifier, style = Tokens.typography.detail.onFeed(color))

/**
 * The calibration page: the camera in use with its calibrations; below, smaller, the other
 * cameras with what each goes by, one of them opened like the first (design/behaviour.md,
 * Calibration).
 */
@Composable
fun CalibrationPage(s: AppState, wallNow: Long, actions: PageActions, reducedMotion: Boolean) {
    val (inUse, others) = calibrationCameras(s)
    if (inUse == null) {
        Detail(Text.CAMERAS_LATER)
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp)) {
        BasicText(inUse.name, Modifier.weight(1f).alignByBaseline().semantics { heading() }, style = Tokens.typography.sectionTitle.onFeed())
        if (others.isNotEmpty()) Detail(Text.IN_USE, Tokens.color.text.secondary.color, Modifier.alignByBaseline())
    }
    val note = calibrationInUse(s)
    if (note.level == NoteLevel.WARNING) Detail(note.text, Tokens.color.status.warning.color)
    CameraCalibrations(s, inUse, inUse = true, wallNow, actions, reducedMotion)
    if (others.isEmpty()) return
    Detail(Text.OTHER_CAMERAS, Tokens.color.text.secondary.color, Modifier.padding(top = Tokens.space.page.sectionGap.dp).semantics { heading() })
    // Back from calibrating a camera that isn't in use: to it, further down.
    val shownAtFirst = remember(s.page?.since) { s.page?.camera }
    Rows(others) { c ->
        val open = s.page?.camera == c.camera.id
        val view = remember { BringIntoViewRequester() }
        if (open && shownAtFirst == c.camera.id) {
            LaunchedEffect(s.page?.since) {
                // Once the page has been laid out, and is back at its top.
                withFrameNanos {}
                view.bringIntoView()
            }
        }
        Column(Modifier.bringIntoViewRequester(view).padding(bottom = if (open) Tokens.space.page.sectionGap.dp else 0.dp)) {
            LinkRow({ actions.send(Event.ToggleCalibrationCamera(c.camera.id)) }, expanded = open) {
                Column(Modifier.weight(1f)) {
                    if (open) {
                        BasicText(c.name, style = Tokens.typography.sectionTitle.onFeed())
                    } else {
                        BasicText(c.name, style = Tokens.typography.segment.onFeed(Tokens.color.text.secondary.color))
                        Detail(c.detail)
                    }
                }
                ExpandChevron(open)
            }
            if (open) CameraCalibrations(s, c, inUse = false, wallNow, actions, reducedMotion)
        }
    }
}

/**
 * A camera's ways to more calibrations, on top so that they stay in place however many there are;
 * then its saved ones and the factory calibration, one of them chosen, each with its details.
 */
@Composable
private fun CameraCalibrations(s: AppState, c: CalibrationCamera, inUse: Boolean, wallNow: Long, actions: PageActions, reducedMotion: Boolean) {
    val camera = c.camera
    val white = Tokens.color.text.primary.color
    val danger = Tokens.color.text.danger.color
    Pills(if (inUse) Tokens.space.page.actionsTop else 0.0) {
        // A camera that can't record can't be calibrated either.
        if (usable(camera)) {
            val calibrate = { actions.send(Event.NewCalibration(camera.id)) }
            if (inUse) PrimaryPill(Text.NEW_CALIBRATION, reducedMotion, calibrate) else ActionPill(0, null, Text.NEW_CALIBRATION, white, reducedMotion, calibrate)
        }
        ActionPill(1, Icon.FOLDER, Text.IMPORT, white, reducedMotion, actions.importCalibration)
    }
    val chosen = s.chosenCalibration(camera)
    val own = s.factoryValues(camera)
    val ownFacts = ownValues(own)
    // Null stands for the factory calibration.
    Column(Modifier.selectableGroup().semantics { contentDescription = "${Text.CALIBRATION}, ${c.name}" }) {
        Rows(s.savedCalibrations(camera) + null) { saved ->
            val id = saved?.id ?: factoryId(camera.id)
            key(id) {
                val open = s.page?.selected == id
                Column {
                    if (saved != null) {
                        Choice(
                            saved.name, calibrationDetail(saved, wallNow), chosen = saved == chosen, dimmed = false,
                            onChoose = { actions.send(Event.ChooseCalibration(id)) }, open = open, onDetails = { actions.send(Event.ToggleDetails(id)) },
                        )
                        if (!open) return@Column
                        FactTable(calibrationValues(saved.values, own, saved.errorPx, saved.ownErrorPx))
                        if (s.page?.confirming == true) {
                            Detail(Text.DELETE_CALIBRATION_QUESTION, Tokens.color.text.secondary.color)
                            Pills {
                                ActionPill(0, Icon.DELETE, Text.DELETE, danger, reducedMotion) { actions.send(Event.DeleteCalibration(id)) }
                                ActionPill(1, Icon.CLOSE, Text.KEEP, white, reducedMotion) { actions.send(Event.AskDeleteCalibration(id)) }
                            }
                        } else {
                            Pills {
                                ActionPill(0, Icon.SHARE, Text.SHARE, white, reducedMotion) { actions.shareCalibration(id) }
                                ActionPill(1, Icon.DELETE, Text.DELETE, danger, reducedMotion) { actions.send(Event.AskDeleteCalibration(id)) }
                            }
                        }
                    } else {
                        Choice(
                            Text.OWN_VALUES, ownValuesDetail(own), chosen = chosen == null, dimmed = own.intrinsics == null,
                            onChoose = { actions.send(Event.ChooseFactoryCalibration(camera.id)) },
                            open = open, onDetails = if (ownFacts.isEmpty()) null else ({ actions.send(Event.ToggleDetails(id)) }),
                        )
                        if (!open || ownFacts.isEmpty()) return@Column
                        FactTable(ownFacts)
                        if (canShareOwnValues(own)) {
                            Pills { ActionPill(0, Icon.SHARE, Text.SHARE, white, reducedMotion) { actions.shareCalibration(id) } }
                        }
                    }
                }
            }
        }
    }
}

/**
 * One of the calibrations to choose from: a ring, filled in the chosen one, its name and detail;
 * then the chevron that shows its details.
 */
@Composable
private fun Choice(name: String, detail: String, chosen: Boolean, dimmed: Boolean, onChoose: () -> Unit, open: Boolean, onDetails: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .heightIn(min = Tokens.size.row.minHeight.dp)
                .selectable(selected = chosen, role = Role.RadioButton, onClick = onChoose),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
        ) {
            Box(Modifier.width(Tokens.size.row.iconColumn.dp), contentAlignment = Alignment.Center) {
                // Chosen but not reported, the factory calibration stands for none.
                Radio(chosen && !dimmed)
            }
            Column(Modifier.weight(1f).alpha(if (dimmed) Tokens.opacity.disabledRow.toFloat() else 1f)) {
                BasicText(name, style = Tokens.typography.rowTitle.onFeed())
                Detail(detail)
            }
        }
        if (onDetails != null) {
            Box(
                Modifier
                    // The chevron itself ends where the row does; its touch target reaches past it.
                    .offset(x = ((Tokens.size.touchTarget - Tokens.size.icon.action) / 2).dp)
                    .size(Tokens.size.touchTarget.dp)
                    .clickable(role = Role.Button, onClick = onDetails)
                    .semantics {
                        contentDescription = "${Text.DETAILS_OF} $name"
                        expandable(open, onDetails)
                    },
                contentAlignment = Alignment.Center,
            ) { ExpandChevron(open) }
        }
    }
}

/** Chosen or not: a ring, filled with a dot. A check mark would say that it is good. */
@Composable
private fun Radio(on: Boolean) {
    val color = if (on) Tokens.color.text.primary.color else Tokens.color.text.tertiary.color
    Canvas(Modifier.size(Tokens.size.radio.ring.dp)) {
        val line = Tokens.size.switch.outline.dp.toPx()
        drawCircle(color, (size.minDimension - line) / 2, style = Stroke(line))
        if (on) drawCircle(color, Tokens.size.radio.dot.dp.toPx() / 2)
    }
}

/**
 * A calibration's values: names on the left, values on the right; beside them the factory
 * calibration's, if there is any to compare with.
 */
@Composable
private fun FactTable(facts: List<Fact>) {
    val style = Tokens.typography.detail.onFeed().copy(fontFeatureSettings = "tnum", textAlign = TextAlign.End)
    val compared = facts.any { it.factory != null }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // A column is as wide as its widest line, so that the names get the rest.
    fun width(lines: List<String>): Dp = with(density) { lines.maxOf { measurer.measure(it, style, maxLines = 1).size.width }.toDp() + 1.dp }
    val valueWidth = remember(facts, style, density) { width(facts.flatMap { it.value } + if (compared) listOf(Text.MEASURED) else emptyList()) }
    val factoryWidth = remember(facts, style, density) { if (compared) width(facts.flatMap { it.factory.orEmpty() } + Text.FACTORY) else 0.dp }
    val names = Tokens.color.text.tertiary.color

    @Composable
    fun line(name: String, value: List<String>, factory: List<String>?, valueColor: Color, factoryColor: Color) = Row(
        Modifier.fillMaxWidth().padding(vertical = (Tokens.space.page.headerGap / 2).dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
    ) {
        Detail(name, names, Modifier.weight(1f))
        @Composable
        fun cell(lines: List<String>, width: Dp, color: Color) = Column(Modifier.width(width)) {
            for (l in lines) BasicText(l, Modifier.fillMaxWidth(), style = style.copy(color = color), maxLines = 1)
        }
        cell(value, valueWidth, valueColor)
        if (compared) cell(factory.orEmpty(), factoryWidth, factoryColor)
    }
    Column(Modifier.padding(bottom = Tokens.space.page.rowGap.dp)) {
        if (compared) line("", listOf(Text.MEASURED), listOf(Text.FACTORY), names, names)
        for (f in facts) {
            Divider()
            line(f.label, f.value, f.factory, Tokens.color.text.primary.color, Tokens.color.text.secondary.color)
        }
    }
}

@Composable
private fun Divider() = Box(Modifier.fillMaxWidth().height(Tokens.size.divider.dp).background(Tokens.color.divider.color))

/**
 * The new calibration page: before, what to calibrate and what to do for it; after, how it came
 * out, to name and save.
 */
@Composable
fun NewCalibrationPage(s: AppState, wallNow: Long, actions: PageActions, reducedMotion: Boolean) {
    val result = s.calibrationResult
    if (result == null) CalibrationStart(s, actions, reducedMotion) else ResultView(s, result, wallNow, actions, reducedMotion)
}

@Composable
private fun CalibrationStart(s: AppState, actions: PageActions, reducedMotion: Boolean) {
    // The IMU needs to be usable: otherwise there is nothing to choose.
    val choice = s.imuUsable()
    val withImu = choice && s.settings.calibrationWithImu
    // Until something is typed, it follows the setting: a laptop may send the size of the board it shows.
    var typed by rememberSaveable { mutableStateOf<String?>(null) }
    val square = typed ?: boardSquareText(s.settings)
    val squareMm = boardSquareMm(square)
    val squareFocus = remember { FocusRequester() }
    // The size is kept as soon as it isn't being typed any more, whatever ends that.
    val keep by rememberUpdatedState {
        val kept = s.settings.boardSquareMm == squareMm && s.settings.boardSquareFrom == BoardSquareFrom.USER
        if (typed != null && squareMm != null && !kept) actions.send(Event.SetBoardSquare(squareMm))
    }
    DisposableEffect(Unit) { onDispose { keep() } }

    newCalibrationIntro(s)?.let { Detail(it, modifier = Modifier.padding(bottom = Tokens.space.page.rowGap.dp)) }
    if (choice) {
        val kind = CALIBRATION_KINDS.indexOfFirst { it.withImu == withImu }
        val thumb by animateFloatAsState(kind.toFloat(), if (reducedMotion) snap() else tween(Tokens.motion.segmented.thumb), label = "calibration kind")
        val segments = CALIBRATION_KINDS.mapIndexed { i, k -> Segment(k.text, k.text, available = true, inUse = i == kind, chosen = false) { actions.send(Event.PickCalibrationKind(k.withImu)) } }
        Segmented(Text.CALIBRATION_KIND, segments, thumb.toDouble(), 1.0, takesTaps = true)
    }
    Column(Modifier.padding(top = Tokens.space.segmented.below.dp, bottom = Tokens.space.page.headerGap.dp)) {
        for (line in CALIBRATION_KINDS.first { it.withImu == withImu }.finds) Detail(line)
    }
    Rows(calibrationSteps(withImu, s.settings.boardSquareFrom).withIndex().toList()) { (index, step) ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = Tokens.size.row.minHeight.dp).padding(vertical = Tokens.space.row.paddingVertical.dp),
            horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
        ) {
            BasicText(
                "${index + 1}", Modifier.width(Tokens.size.row.iconColumn.dp),
                style = Tokens.typography.rowTitle.onFeed(Tokens.color.text.tertiary.color).copy(textAlign = TextAlign.Center),
            )
            Column(Modifier.weight(1f)) {
                BasicText(step.name, style = Tokens.typography.rowTitle.onFeed())
                Detail(step.detail)
                if (step.id == Step.Id.BOARD) {
                    Row(
                        Modifier
                            .pressable(reducedMotion, onClick = actions.printBoard)
                            .padding(top = Tokens.space.page.rowGap.dp, bottom = Tokens.space.page.headerGap.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.markGap.dp),
                    ) {
                        DesignIcon(Icon.SHARE, Tokens.size.icon.link, Tokens.size.icon.dropStroke, Tokens.color.text.primary.color, shadow = Tokens.shadow.text)
                        BasicText(Text.PRINT_BOARD, style = Tokens.typography.action.onFeed())
                    }
                }
            }
            if (step.id == Step.Id.SQUARE) {
                SquareField(square, { typed = it }, valid = squareMm != null, squareFocus, onLeft = keep, Modifier.align(Alignment.CenterVertically))
            }
        }
    }
    Pills {
        PrimaryPill(Text.START, reducedMotion) {
            if (withImu && squareMm == null) {
                squareFocus.requestFocus()
            } else {
                keep()
                actions.send(Event.StartCalibration(withImu))
            }
        }
    }
}

/** The size of the board's squares, at the right end of its step; red while it holds no size. */
@Composable
private fun SquareField(value: String, onChange: (String) -> Unit, valid: Boolean, focus: FocusRequester, onLeft: () -> Unit, modifier: Modifier) {
    val color = if (valid) Tokens.color.text.primary.color else Tokens.color.text.danger.color
    val style = Tokens.typography.rowTitle.onFeed(color).copy(textAlign = TextAlign.End)
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .background(Tokens.color.surface.control.color, CircleShape)
            .padding(horizontal = Tokens.space.page.rowGap.dp, vertical = Tokens.space.page.markGap.dp),
        horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.markGap.dp),
    ) {
        BasicTextField(
            value,
            onChange,
            Modifier
                .width(with(LocalDensity.current) { (style.fontSize * SQUARE_FIELD_EM).toDp() })
                .alignByBaseline()
                .focusRequester(focus)
                .onFocusChanged {
                    if (focused && !it.isFocused) onLeft()
                    focused = it.isFocused
                }
                .semantics { contentDescription = Text.BOARD_SQUARE },
            textStyle = style,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            cursorBrush = SolidColor(Tokens.color.text.primary.color),
        )
        Detail(Text.MM, Tokens.color.text.secondary.color, Modifier.alignByBaseline().semantics { hideFromAccessibility() })
    }
}

/** The square size field's width, by its text's size: room for "35.25". */
private const val SQUARE_FIELD_EM = 3

/** How a calibration came out; the page's title is the verdict. */
@Composable
private fun ResultView(s: AppState, result: CalibrationResult, wallNow: Long, actions: PageActions, reducedMotion: Boolean) {
    val page = Tokens.space.page
    val summary = resultSummary(result, s.factoryValues())
    val open = s.page?.selected == RESULT
    var name by rememberSaveable { mutableStateOf(calibrationName(result, wallNow)) }
    val white = Tokens.color.text.primary.color
    // Only the moving about again, for what it didn't tell about the IMU the first time.
    val moveAgain: @Composable () -> Unit = {
        if (result.moved && s.imuUsable()) Pills { ActionPill(0, Icon.IMU, Text.MOVE_AGAIN, white, reducedMotion) { actions.send(Event.MoveAgain) } }
    }
    Row(
        Modifier.padding(bottom = page.headerGap.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(page.rowGap.dp),
    ) {
        val color = when (summary.level) {
            null -> Tokens.color.status.healthy
            Level.WARNING -> Tokens.color.status.warning
            Level.ERROR -> Tokens.color.status.error
        }.color
        Box(Modifier.size(Tokens.size.statusMark.dp).background(color, CircleShape))
        BasicText(summary.error, style = Tokens.typography.timer.onFeed().copy(fontFeatureSettings = "tnum"))
    }
    for (line in summary.lines) Detail(line, Tokens.color.text.secondary.color)
    summary.missing?.let {
        Column(Modifier.padding(top = page.titleGap.dp)) {
            BasicText(it.name, style = Tokens.typography.rowTitle.onFeed(Tokens.color.status.warning.color))
            Detail(it.detail)
            moveAgain()
        }
    }
    NameField(name) { name = it }
    LinkRow({ actions.send(Event.ToggleDetails(RESULT)) }, expanded = open) {
        BasicText(Text.DETAILS, Modifier.weight(1f), style = Tokens.typography.rowTitle.onFeed())
        ExpandChevron(open)
    }
    if (open) {
        FactTable(summary.facts)
        if (summary.missing == null) moveAgain()
    }
    val save = { actions.saveCalibration(name) }
    Pills {
        // After a poor one the better way is to try again.
        if (summary.level == Level.ERROR) {
            PrimaryPill(Text.TRY_AGAIN, reducedMotion) { actions.send(Event.TryAgain) }
            ActionPill(1, Icon.CHECK, Text.SAVE, white, reducedMotion, save)
        } else {
            PrimaryPill(Text.SAVE, reducedMotion, save)
            ActionPill(1, Icon.CLOSE, Text.DISCARD, Tokens.color.text.danger.color, reducedMotion) { actions.send(Event.Back) }
        }
    }
}

/** The name of a new calibration: its label in small print above, a line below. */
@Composable
private fun NameField(value: String, onChange: (String) -> Unit) {
    Column(Modifier.padding(top = Tokens.space.page.titleGap.dp)) {
        Detail(Text.CALIBRATION_NAME, modifier = Modifier.semantics { hideFromAccessibility() })
        BasicTextField(
            value,
            onChange,
            Modifier
                .fillMaxWidth()
                .padding(top = Tokens.space.page.headerGap.dp, bottom = Tokens.space.page.rowGap.dp)
                .semantics { contentDescription = Text.CALIBRATION_NAME },
            textStyle = Tokens.typography.rowTitle.onFeed(),
            singleLine = true,
            cursorBrush = SolidColor(Tokens.color.text.primary.color),
        )
        Divider()
    }
}

/**
 * Over the feed while calibrating, which then shows the camera's whole image: what to do next,
 * and a dot on every corner of the board, in the current frame and in the views taken, so that the
 * parts of the image the board hasn't been in yet stand out.
 */
@Composable
fun CalibrationOverlay(c: Calibrating, coverage: Coverage?, rotation: Int, v: Viewport) {
    Box(Modifier.fillMaxSize()) {
        // The views taken matter only while views are taken.
        if (coverage != null) BoardCorners(coverage, rotation, taken = c.movingSince == null && !c.computing, seen = !c.computing)
        Box(
            Modifier
                .fillMaxWidth()
                .padding(top = (v.safe.top + Tokens.space.edge.top).dp, start = Tokens.space.page.side.dp, end = Tokens.space.page.side.dp),
            contentAlignment = Alignment.Center,
        ) {
            // A dark capsule, readable on the feed as well as above it.
            BasicText(
                calibrationHint(c),
                Modifier
                    .background(Tokens.color.surface.card.color, RoundedCornerShape(Tokens.radius.card.dp))
                    .padding(horizontal = Tokens.space.button.paddingHorizontal.dp, vertical = Tokens.space.button.paddingVertical.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = Tokens.typography.rowTitle.style().copy(textAlign = TextAlign.Center),
            )
        }
    }
}

/** Over the feed while recording, just above the record pill: which calibration the recording carries. */
@Composable
fun RecordingCalibrationLabel(s: AppState, v: Viewport) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        BasicText(
            recordingCalibration(s),
            Modifier.padding(
                bottom = (v.safe.bottom + 2 * Tokens.space.edge.bottom + Tokens.size.recordingPill.height).dp,
                start = Tokens.space.page.side.dp,
                end = Tokens.space.page.side.dp,
            ),
            style = Tokens.typography.detail.onFeed(Tokens.color.text.secondary.color).copy(textAlign = TextAlign.Center),
        )
    }
}

@Composable
private fun BoardCorners(coverage: Coverage, rotation: Int, taken: Boolean, seen: Boolean) {
    // The image as the screen shows it: upright, so a quarter turn swaps its sides.
    val sideways = rotation % 180 != 0
    val w = if (sideways) coverage.height else coverage.width
    val h = if (sideways) coverage.width else coverage.height
    Canvas(Modifier.fillMaxSize().semantics { hideFromAccessibility() }) {
        // Where the renderer draws the whole image: as large as fits, in the middle.
        val scale = minOf(size.width / w, size.height / h)
        val corner = Offset((size.width - w * scale) / 2, (size.height - h * scale) / 2)
        fun dots(points: FloatArray, color: Color, diameter: Double, alpha: Double = 1.0) {
            for (i in points.indices step 2) {
                val x = points[i]
                val y = points[i + 1]
                val upright = when (rotation) {
                    90 -> Offset(coverage.height - y, x)
                    180 -> Offset(coverage.width - x, coverage.height - y)
                    270 -> Offset(y, coverage.width - x)
                    else -> Offset(x, y)
                }
                drawCircle(color, diameter.dp.toPx() / 2, corner + upright * scale, alpha.toFloat())
            }
        }
        val dot = Tokens.size.coverageDot
        if (taken) dots(coverage.taken, Tokens.color.text.primary.color, dot.taken, Tokens.opacity.coverageDot)
        if (seen) dots(coverage.seen, Tokens.color.status.healthy.color, dot.seen)
    }
}
