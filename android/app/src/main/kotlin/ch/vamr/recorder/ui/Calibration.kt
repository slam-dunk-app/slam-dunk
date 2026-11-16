package ch.vamr.recorder.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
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
import ch.vamr.core.AppState
import ch.vamr.core.Calibrating
import ch.vamr.core.Calibration
import ch.vamr.core.Event
import ch.vamr.core.Text
import ch.vamr.core.Viewport
import ch.vamr.core.calibrationDetail
import ch.vamr.core.calibrationHint
import ch.vamr.core.chosenCalibration
import ch.vamr.core.resultSummary
import ch.vamr.core.tokens.Tokens
import ch.vamr.recorder.calibration.Coverage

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
            val own = s.measurements.camera.ownCalibration
            Choice(Text.OWN_VALUES, if (own) Text.OWN_VALUES_DETAIL else Text.NO_OWN_VALUES, chosen == null, dimmed = !own, onDelete = null) {
                actions.send(Event.ChooseCalibration(null))
            }
        } else {
            Column {
                Choice(c.name, calibrationDetail(c, wallNow), c == chosen, dimmed = false, onDelete = { actions.send(Event.AskDeleteCalibration(c.id)) }) {
                    actions.send(Event.ChooseCalibration(c.id))
                }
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

/** A row of glass pills, with the room around them that a page's actions get. */
@Composable
private fun Pills(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val page = Tokens.space.page
    Row(
        Modifier.fillMaxWidth().padding(top = page.footnoteTop.dp, bottom = page.rowGap.dp),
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
fun CalibrationPage(s: AppState, actions: PageActions, reducedMotion: Boolean) {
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
        Pills {
            ActionPill(0, Icon.SHARE, Text.PRINT_BOARD, primary, reducedMotion, actions.printBoard)
            ActionPill(1, Icon.CAMERA, Text.START, primary, reducedMotion) { actions.send(Event.StartCalibration) }
        }
    } else {
        val (verdict, facts) = resultSummary(result)
        var name by rememberSaveable { mutableStateOf(actions.calibrationName) }
        BasicText(verdict, style = Tokens.typography.rowTitle.onFeed())
        for (fact in facts) BasicText(fact, style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color))
        BasicText(
            Text.CALIBRATION_NAME,
            Modifier.padding(top = Tokens.space.page.pinsBottom.dp).semantics { hideFromAccessibility() },
            style = Tokens.typography.detail.onFeed(Tokens.color.text.tertiary.color),
        )
        BasicTextField(
            name,
            { name = it },
            Modifier.fillMaxWidth().padding(vertical = Tokens.space.page.headerGap.dp).semantics { contentDescription = Text.CALIBRATION_NAME },
            textStyle = Tokens.typography.rowTitle.onFeed(),
            singleLine = true,
            cursorBrush = SolidColor(primary),
        )
        Box(Modifier.fillMaxWidth().height(Tokens.size.divider.dp).background(Tokens.color.divider.color))
        Pills {
            ActionPill(0, Icon.CHECK, Text.SAVE, primary, reducedMotion) { actions.saveCalibration(name) }
            ActionPill(1, Icon.CLOSE, Text.DISCARD, Tokens.color.text.danger.color, reducedMotion) { actions.send(Event.Back) }
        }
    }
}

/**
 * Over the feed while views are collected: what to do next, and below it the camera's whole image
 * in small, with a dot for each corner of the board in the views taken. The feed itself is cut to
 * fill the screen, so only this shows which parts of the image the board hasn't been in yet.
 */
@Composable
fun CalibrationOverlay(c: Calibrating, coverage: Coverage?, rotation: Int, v: Viewport) {
    Column(
        Modifier.fillMaxWidth().padding(top = (v.safe.top + Tokens.space.edge.top).dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Tokens.space.page.rowGap.dp),
    ) {
        BasicText(calibrationHint(c), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Tokens.typography.rowTitle.onFeed())
        if (coverage != null) CoverageMap(coverage, rotation)
    }
}

@Composable
private fun CoverageMap(coverage: Coverage, rotation: Int) {
    // The image as the screen shows it: upright, so a quarter turn swaps its sides.
    val sideways = rotation % 180 != 0
    val w = if (sideways) coverage.height else coverage.width
    val h = if (sideways) coverage.width else coverage.height
    val map = Tokens.size.coverageMap
    Canvas(
        Modifier
            .size(map.width.dp, (map.width * h / w).dp)
            .clip(RoundedCornerShape(Tokens.radius.thumbnail.dp))
            .background(Tokens.color.surface.card.color)
            .semantics { hideFromAccessibility() },
    ) {
        val scale = size.width / w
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
                drawCircle(color, map.dot.dp.toPx() / 2, upright * scale)
            }
        }
        dots(coverage.taken, Tokens.color.text.primary.color)
        dots(coverage.seen, Tokens.color.status.healthy.color)
    }
}
