package org.geocrew.android

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import org.geocrew.core.style.Drawn
import org.geocrew.core.style.LineKind
import org.geocrew.core.style.LineMark
import org.geocrew.core.style.Look
import org.geocrew.core.style.PointShape
import org.geocrew.core.style.StyleColor

// The parts of the style's page that a layer and each of its classes share: the shape of a point, how a line runs, the
// colour round points and areas; and the page for what one class has of its own.

@get:StringRes
private val LineKind.label: Int
    get() = when (this) {
        LineKind.SOLID -> R.string.line_solid
        LineKind.DASH -> R.string.line_dash
        LineKind.DOT -> R.string.line_dot
        LineKind.DASH_DOT -> R.string.line_dash_dot
    }

/** The shapes of a point, [chosen] picked, each shown in [color]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShapeChips(chosen: PointShape, color: StyleColor, onPick: (PointShape) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (s in PointShape.entries) {
            FilterChip(selected = chosen == s, onClick = { onPick(s) }, label = { Text(stringResource(s.label)) }, leadingIcon = { PointSymbol(s, SolidColor(color.ui)) })
        }
    }
}

/** How a line, or an area's edge, can run, [chosen] picked, each with a piece of it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LineChips(chosen: LineKind, onPick: (LineKind) -> Unit) {
    Text(stringResource(R.string.style_line), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (kind in LineKind.entries) {
            FilterChip(
                selected = chosen == kind, onClick = { onPick(kind) }, label = { Text(stringResource(kind.label)) },
                leadingIcon = {
                    val color = LocalContentColor.current
                    Canvas(Modifier.size(width = 28.dp, height = 2.5.dp)) {
                        drawLine(color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), size.height, pathEffect = dashes(kind, size.height))
                    }
                },
            )
        }
    }
}

/** A colour called [title] that can be left as it usually is (null; [usual] says what that is), be none (a clear one), or be picked. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColorChoice(title: String, color: StyleColor?, usual: String = stringResource(R.string.color_usual), onSet: (StyleColor?) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val none = color != null && color.alpha == 0f
    Text(title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = color == null, onClick = { onSet(null) }, label = { Text(usual) })
        FilterChip(selected = none, onClick = { onSet(StyleColor(0)) }, label = { Text(stringResource(R.string.color_none)) })
        FilterChip(
            selected = color != null && !none, onClick = { picking = true }, label = { Text(stringResource(R.string.color_own)) },
            leadingIcon = if (color != null && !none) { { ColorDot(color.ui, 18.dp) } } else null,
        )
    }
    if (picking) {
        ColorPickerDialog(title = title, selected = (color?.takeUnless { none } ?: StyleColor.Black).ui, onDismiss = { picking = false }) {
            picking = false
            onSet(it.ofStyle)
        }
    }
}

/** How far a label is moved from its place, [offset] in dp to the right and down: whole ones. */
@Composable
internal fun OffsetSliders(offset: Pair<Float, Float>, onSet: (Pair<Float, Float>) -> Unit) {
    val (right, down) = offset.first.roundToInt() to offset.second.roundToInt()
    Text(stringResource(R.string.style_label_right, right), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
    Slider(right.toFloat(), { onSet(it.roundToInt().toFloat() to offset.second) }, valueRange = -30f..30f)
    Text(stringResource(R.string.style_label_down, down), style = MaterialTheme.typography.bodyMedium)
    Slider(down.toFloat(), { onSet(offset.first to it.roundToInt().toFloat()) }, valueRange = -30f..30f)
}

/**
 * What the features of one class, range or rule, called [title], are drawn
 * in besides their colour: [look] is what it has of its own, [drawn] what
 * they are drawn in without that. What is not touched stays as the layer
 * has it. [onDone] gets the look; [onPlain] gives up all of it, and is null
 * when there is nothing to give up.
 */
@Composable
internal fun LookDialog(title: String, drawn: Drawn, look: Look, point: Boolean, line: Boolean, area: Boolean, onDismiss: () -> Unit, onPlain: (() -> Unit)?, onDone: (Look) -> Unit) {
    var now by remember { mutableStateOf(look) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        confirmButton = { TextButton(onClick = { onDone(now) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = {
            Row {
                if (onPlain != null) TextButton(onClick = onPlain) { Text(stringResource(R.string.look_plain)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
        text = {
            Column {
                Text(stringResource(R.string.look_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (point) {
                    ShapeChips(now.shape ?: drawn.shape, drawn.color) { now = now.copy(shape = it) }
                    val size = now.size ?: drawn.size
                    Text(stringResource(R.string.style_size) + " " + size.roundToInt(), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    Slider(size.coerceIn(2f, 30f), { now = now.copy(size = it.roundToInt().toFloat()) }, valueRange = 2f..30f)
                }
                if (line || area) {
                    val width = now.width ?: drawn.width
                    Text(stringResource(R.string.style_width) + " " + width.roundToInt(), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    Slider(width.coerceIn(1f, 20f), { now = now.copy(width = it.roundToInt().toFloat()) }, valueRange = 1f..20f)
                    LineChips(now.line ?: drawn.line) { now = now.copy(line = it) }
                }
                if (line && !area) MarkChips(if (now.mark == Look.NONE) null else LineMark.of(now.mark) ?: drawn.mark, now.markLeft ?: drawn.markLeft, drawn) { mark, left -> now = now.copy(mark = mark?.key ?: Look.NONE, markLeft = left) }
                if (area) PatternRow(if (now.pattern == Look.NONE) null else now.pattern ?: drawn.pattern, drawn) { now = now.copy(pattern = it ?: Look.NONE) }
                if (point || area) ColorChoice(stringResource(R.string.style_stroke), now.stroke, stringResource(R.string.color_as_layer)) { now = now.copy(stroke = it) }
            }
        },
    )
}
