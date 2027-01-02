package io.github.slam_dunk_app.slamdunk.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import io.github.slam_dunk_app.core.AppState
import io.github.slam_dunk_app.core.Calibrating
import io.github.slam_dunk_app.core.Calibration
import io.github.slam_dunk_app.core.Event
import io.github.slam_dunk_app.core.Text
import io.github.slam_dunk_app.core.Viewport
import io.github.slam_dunk_app.core.BoardSquareFrom
import io.github.slam_dunk_app.core.boardSquareMm
import io.github.slam_dunk_app.core.boardSquareText
import io.github.slam_dunk_app.core.calibrationDetail
import io.github.slam_dunk_app.core.calibrationHint
import io.github.slam_dunk_app.core.calibrationName
import io.github.slam_dunk_app.core.calibrationValues
import io.github.slam_dunk_app.core.recordingCalibration
import io.github.slam_dunk_app.core.chosenCalibration
import io.github.slam_dunk_app.core.imuUsable
import io.github.slam_dunk_app.core.ownValues
import io.github.slam_dunk_app.core.ownValuesDetail
import io.github.slam_dunk_app.core.resultSummary
import io.github.slam_dunk_app.core.tokens.Tokens
import io.github.slam_dunk_app.slamdunk.calibration.Coverage

/**
 * On the settings page: which calibration recordings carry, the phone's own values or a saved
 * one, and the ways to more of them (design/behaviour.md, Calibration).
 */
@Composable
fun CalibrationChoice(s: AppState, wallNow: Long, actions: PageActions, reducedMotion: Boolean) {
    val page = Tokens.space.page
    val chosen = s.chosenCalibration()
    BasicText(
        Text.CALIBRATION,
        Modifier.padding(top = page.pinsBottom.dp, bottom = page.headerGap.dp).semantics { heading() },
        style = Tokens.typography.statusWord.onFeed(Tokens.color.text.secondary.color),
    )
    // Null stands for the phone's own values.
    Rows(listOf<Calibration?>(null) + s.calibrations) { c ->
        if (c == null) {
            val own = s.measurements.camera.own
            Column {
                Choice(Text.OWN_VALUES, ownValuesDetail(own), chosen == null, dimmed = own.intrinsics == null, onDelete = null) {
                    actions.send(Event.ChooseCalibration(null))
                }
                // Chosen, they show what the phone reports, and what it doesn't.
                if (chosen == null && ownValues(own).isNotEmpty()) Facts(ownValues(own), Modifier.padding(bottom = Tokens.space.page.rowGap.dp))
            }
        } else {
            Column {
                Choice(c.name, calibrationDetail(c, wallNow), c == chosen, dimmed = false, onDelete = { actions.send(Event.AskDeleteCalibration(c.id)) }) {
                    actions.send(Event.ChooseCalibration(c.id))
                }
                // The chosen calibration shows what it found.
                if (c == chosen) Facts(calibrationValues(c.values, s.measurements.camera.own), Modifier.padding(bottom = Tokens.space.page.rowGap.dp))
                if (s.page?.selected == c.id) {
                    BasicText(Text.DELETE_CALIBRATION_QUESTION, style = Tokens.typography.detail.onFeed(Tokens.color.text.secondary.color))
                    Pills {
                        ActionPill(0, Icon.DELETE, Text.DELETE, Tokens.color.text.danger.color, reducedMotion) { actions.send(Event.DeleteCalibration(c.id)) }
                        ActionPill(1, Icon.CLOSE, Text.KEEP, Tokens.color.text.primary.color, reducedMotion) { actions.send(Event.AskDeleteCalibration(c.id)) }
                    }
                }
            }
        }
    }
    Pills {
        ActionPill(0, Icon.CAMERA, Text.NEW_CALIBRATION, Tokens.color.text.primary.color, reducedMotion) { actions.send(Event.NewCalibration) }
        ActionPill(1, Icon.FOLDER, Text.IMPORT, Tokens.color.text.primary.color, reducedMotion, actions.importCalibration)
    }
}

/** Lines of small print: what a calibration found. */
@Composable
private fun Facts(lines: List<String>, modifier: Modifier = Modifier) {
    Column(modifier) {
        for (line in lines) BasicText(line, style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color))
    }
}

/** A row of glass pills, with the room around them that a page's actions get. */
@Composable
private fun Pills(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val page = Tokens.space.page
    Row(
        Modifier.fillMaxWidth().padding(top = page.actionsTop.dp, bottom = page.rowGap.dp),
        horizontalArrangement = Arrangement.spacedBy(page.actionsGap.dp),
        content = content,
    )
}

/** One of the calibrations to choose from: the chosen one has the check mark; saved ones have a trash. */
@Composable
private fun Choice(name: String, detail: String, chosen: Boolean, dimmed: Boolean, onDelete: (() -> Unit)?, onChoose: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Tokens.size.row.minHeight.dp)
            .selectable(selected = chosen, role = Role.RadioButton, onClick = onChoose),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
    ) {
        Column(Modifier.weight(1f).alpha(if (dimmed) Tokens.opacity.disabledRow.toFloat() else 1f)) {
            BasicText(name, style = Tokens.typography.rowTitle.onFeed())
            BasicText(detail, style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color))
        }
        if (chosen) DesignIcon(Icon.CHECK, Tokens.size.icon.check, Tokens.size.icon.checkStroke, Tokens.color.status.healthy.color)
        if (onDelete != null) {
            Box(
                Modifier
                    .size(Tokens.size.touchTarget.dp)
                    .clickable(role = Role.Button, onClick = onDelete)
                    .semantics { contentDescription = Text.DELETE_CALIBRATION },
                contentAlignment = Alignment.Center,
            ) {
                DesignIcon(Icon.DELETE, Tokens.size.icon.action, Tokens.size.icon.dropStroke, Tokens.color.text.secondary.color, shadow = Tokens.shadow.text)
            }
        }
    }
}

/**
 * The calibration page: before, what to do, with the board to print; after, how the calibration
 * came out, to name and save.
 */
@Composable
fun CalibrationPage(s: AppState, wallNow: Long, actions: PageActions, reducedMotion: Boolean) {
    val result = s.calibrationResult
    val primary = Tokens.color.text.primary.color
    if (result == null) {
        Rows(Text.calibrationSteps.withIndex().toList()) { (index, step) ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = Tokens.size.row.minHeight.dp).padding(vertical = Tokens.space.page.rowGap.dp),
                horizontalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
            ) {
                BasicText("${index + 1}", Modifier.width(Tokens.size.row.iconColumn.dp), style = Tokens.typography.rowTitle.onFeed())
                BasicText(step, Modifier.weight(1f), style = Tokens.typography.rowTitle.onFeed())
            }
        }
        val startCamera = { actions.send(Event.StartCalibration(withImu = false)) }
        // The square size matters only to the IMU, and the IMU option needs a usable IMU.
        if (s.imuUsable()) {
            // Until something is typed, it follows the setting: a laptop may send the size of the board it shows.
            var typed by rememberSaveable { mutableStateOf<String?>(null) }
            val square = typed ?: boardSquareText(s.settings)
            val squareMm = boardSquareMm(square)
            Field(Text.BOARD_SQUARE, square, { typed = it }, if (squareMm == null) Tokens.color.text.danger.color else primary, KeyboardType.Decimal)
            // Three pills don't fit a row: the board to print gets one of its own.
            Pills { ActionPill(0, Icon.SHARE, Text.PRINT_BOARD, primary, reducedMotion, actions.printBoard) }
            Pills {
                ActionPill(0, Icon.CAMERA, Text.START_CAMERA, primary, reducedMotion, startCamera)
                ActionPill(1, Icon.IMU, Text.START_CAMERA_AND_IMU, primary, reducedMotion) {
                    if (squareMm != null) {
                        actions.send(Event.SetBoardSquare(squareMm, if (typed == null) s.settings.boardSquareFrom else BoardSquareFrom.USER))
                        actions.send(Event.StartCalibration(withImu = true))
                    }
                }
            }
        } else {
            Pills {
                ActionPill(0, Icon.SHARE, Text.PRINT_BOARD, primary, reducedMotion, actions.printBoard)
                ActionPill(1, Icon.CAMERA, Text.START_CAMERA, primary, reducedMotion, startCamera)
            }
        }
    } else {
        val (verdict, facts) = resultSummary(result, s.measurements.camera.own)
        var name by rememberSaveable { mutableStateOf(calibrationName(result, wallNow)) }
        BasicText(verdict, style = Tokens.typography.rowTitle.onFeed())
        Facts(facts)
        Field(Text.CALIBRATION_NAME, name, { name = it }, primary)
        // Only the moving about again, for what it didn't tell about the IMU the first time.
        if (result.moved && s.imuUsable()) {
            Pills { ActionPill(0, Icon.IMU, Text.MOVE_AGAIN, primary, reducedMotion) { actions.send(Event.MoveAgain) } }
        }
        Pills {
            ActionPill(0, Icon.CHECK, Text.SAVE, primary, reducedMotion) { actions.saveCalibration(name) }
            ActionPill(1, Icon.CLOSE, Text.DISCARD, Tokens.color.text.danger.color, reducedMotion) { actions.send(Event.Back) }
        }
    }
}

/** A text field on the calibration page: its [label] in small print above, a line below. */
@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, color: Color, keyboard: KeyboardType = KeyboardType.Unspecified) {
    BasicText(
        label,
        Modifier.padding(top = Tokens.space.page.pinsBottom.dp).semantics { hideFromAccessibility() },
        style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color),
    )
    BasicTextField(
        value,
        onChange,
        Modifier.fillMaxWidth().padding(vertical = Tokens.space.page.headerGap.dp).semantics { contentDescription = label },
        textStyle = Tokens.typography.rowTitle.onFeed(color),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        singleLine = true,
        cursorBrush = SolidColor(Tokens.color.text.primary.color),
    )
    Box(Modifier.fillMaxWidth().height(Tokens.size.divider.dp).background(Tokens.color.divider.color))
}

/**
 * Over the feed while calibrating, which then shows the camera's whole image: what to do next,
 * and a dot on every corner of the board in the views taken, so that the parts of the image the
 * board hasn't been in yet stand out.
 */
@Composable
fun CalibrationOverlay(c: Calibrating, coverage: Coverage?, rotation: Int, v: Viewport) {
    Box(Modifier.fillMaxSize()) {
        if (coverage != null) BoardCorners(coverage, rotation)
        BasicText(
            calibrationHint(c),
            Modifier
                .fillMaxWidth()
                .padding(top = (v.safe.top + Tokens.space.edge.top).dp, start = Tokens.space.page.side.dp, end = Tokens.space.page.side.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = Tokens.typography.rowTitle.onFeed().copy(textAlign = TextAlign.Center),
        )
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
private fun BoardCorners(coverage: Coverage, rotation: Int) {
    // The image as the screen shows it: upright, so a quarter turn swaps its sides.
    val sideways = rotation % 180 != 0
    val w = if (sideways) coverage.height else coverage.width
    val h = if (sideways) coverage.width else coverage.height
    Canvas(Modifier.fillMaxSize().semantics { hideFromAccessibility() }) {
        // Where the renderer draws the whole image: as large as fits, in the middle.
        val scale = minOf(size.width / w, size.height / h)
        val corner = Offset((size.width - w * scale) / 2, (size.height - h * scale) / 2)
        fun dots(points: FloatArray, color: Color) {
            for (i in points.indices step 2) {
                val x = points[i]
                val y = points[i + 1]
                val upright = when (rotation) {
                    90 -> Offset(coverage.height - y, x)
                    180 -> Offset(coverage.width - x, coverage.height - y)
                    270 -> Offset(y, coverage.width - x)
                    else -> Offset(x, y)
                }
                drawCircle(color, Tokens.size.coverageDot.dp.toPx() / 2, corner + upright * scale)
            }
        }
        dots(coverage.taken, Tokens.color.text.primary.color)
        dots(coverage.seen, Tokens.color.status.healthy.color)
    }
}
