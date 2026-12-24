package org.geocrew.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.style.Drawn
import org.geocrew.core.style.LineKind
import org.geocrew.core.style.PointShape
import org.geocrew.storage.NO_SHAPES

/**
 * One operation in a row's ⋮ menu (ADR 0017): its name and icon, whether it
 * can be used, whether it deletes (said in the error colour), and for a choice
 * among several, whether it is the one chosen. A null entry is a divider.
 */
data class MoreItem(
    val label: Int,
    val icon: ImageVector,
    val enabled: Boolean = true,
    val danger: Boolean = false,
    val checked: Boolean? = null,
    val run: () -> Unit,
)

/** A row's ⋮: its operations, as QGIS keeps them in a layer's context menu. */
@Composable
fun MoreMenu(items: List<MoreItem?>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.files_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) { MoreItems(items) { open = false } }
    }
}

/** What a menu lists of [items], null for a line between them; [onDone] closes it before what was tapped is done. */
@Composable
fun MoreItems(items: List<MoreItem?>, onDone: () -> Unit) {
    for (item in items) {
        if (item == null) {
            HorizontalDivider()
            continue
        }
        val color = if (item.danger) MaterialTheme.colorScheme.error else LocalContentColor.current
        DropdownMenuItem(
            text = { Text(stringResource(item.label), color = if (item.enabled) color else color.copy(alpha = 0.38f)) },
            leadingIcon = { Icon(item.icon, null, tint = if (item.danger) MaterialTheme.colorScheme.error else LocalContentColor.current) },
            trailingIcon = if (item.checked == true) ({ Icon(Icons.Rounded.Check, stringResource(R.string.chosen)) }) else null,
            enabled = item.enabled,
            onClick = {
                onDone()
                item.run()
            },
        )
    }
}

/**
 * A row of the layer list (ADR 0017), lined up with the section headers: the
 * ≡ that drags it ([handle]; rows that do not move keep its room), the
 * layer's look in small ([swatch]), its name and [detail], then the eye and
 * the ⋮ ([more]) at the right edge. Tapping the row opens it. A [marked]
 * row has a dot after its name: edits not saved yet, as QGIS marks them.
 */
@Composable
fun LayerRow(
    title: String,
    detail: String?,
    visible: Boolean,
    onToggle: (() -> Unit)?,
    swatch: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detailError: Boolean = false,
    indent: Dp = 0.dp,
    handle: (@Composable () -> Unit)? = null,
    more: (@Composable () -> Unit)? = null,
    marked: Boolean = false,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(start = 4.dp + indent, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (handle != null) handle() else Spacer(Modifier.width(48.dp))
        Spacer(Modifier.width(4.dp))
        swatch()
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (marked) {
                    val unsaved = stringResource(R.string.layer_unsaved)
                    Box(
                        Modifier.padding(start = 6.dp).size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary)
                            .semantics { contentDescription = unsaved },
                    )
                }
            }
            detail?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (detailError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onToggle != null) VisibilityButton(visible, onToggle)
        if (more != null) more() else Spacer(Modifier.width(48.dp))
    }
}

/** Where an opened row's content starts: under its name (handle 4 + 48, gap 4, swatch 24, gap 16). */
val ROW_TEXT = 96.dp

/** Shows or hides a layer, next to its ⋮, as the box beside a layer in QGIS. */
@Composable
fun VisibilityButton(visible: Boolean, onToggle: () -> Unit) {
    IconButton(onClick = onToggle) {
        Icon(
            if (visible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
            stringResource(if (visible) R.string.layer_hide else R.string.layer_show),
            tint = if (visible) LocalContentColor.current else LocalContentColor.current.copy(alpha = 0.6f),
        )
    }
}

/**
 * A layer's look in small: a dot, a stroke or a patch in [colors], by what
 * the layer holds; a style by values or ranges gives its first colours, side
 * by side. Faded while the layer is hidden. [look] says a point's shape, how
 * a line runs, and the colour round a point or an area.
 */
@Composable
fun LegendSwatch(geometry: String?, colors: List<Color>, visible: Boolean, look: Drawn? = null) {
    // Several colours side by side, each a band of its own: classes are not blended.
    val brush = if (colors.size > 1) {
        Brush.horizontalGradient(*colors.flatMapIndexed { i, c -> listOf(i.toFloat() / colors.size to c, (i + 1f) / colors.size to c) }.toTypedArray())
    } else {
        SolidColor(colors.firstOrNull() ?: Color.Gray)
    }
    Box(Modifier.size(24.dp).alpha(if (visible) 1f else 0.38f), contentAlignment = Alignment.Center) {
        when (LayerKind.of(geometry)) {
            LayerKind.LINE -> if (look?.mark != null) MarkPiece(look, Modifier.size(width = 24.dp, height = 18.dp)) else if (look == null) {
                Box(Modifier.size(width = 20.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(brush))
            } else {
                Canvas(Modifier.size(width = 22.dp, height = look.width.coerceIn(1f, SWATCH_LINE).dp)) {
                    // Broken as a thin line is, or a wide one's strokes would not fit in it.
                    val dashes = dashes(look.line, minOf(size.height, 3.dp.toPx()))
                    drawLine(brush, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), size.height, pathEffect = dashes)
                }
            }
            // A pattern is drawn in the colour of the edge, over a paler area, as on the map.
            LayerKind.POLYGON -> if (look?.pattern != null) Canvas(Modifier.size(20.dp).clip(RoundedCornerShape(4.dp)).border(1.5.dp, look.stroke?.ui ?: look.color.ui, RoundedCornerShape(4.dp))) {
                drawRect(brush, alpha = 0.3f)
                fillPattern(look, scale = 0.7f)
            } else if (look == null || look.line == LineKind.SOLID) {
                Box(Modifier.size(18.dp).clip(RoundedCornerShape(4.dp)).background(brush).border(1.5.dp, look?.stroke?.ui ?: Color.White.copy(alpha = 0.8f), RoundedCornerShape(4.dp)))
            } else {
                // Its edge broken, in the colour the map gives it: the area's own unless it has another.
                Canvas(Modifier.size(20.dp)) {
                    val wide = 1.5.dp.toPx()
                    drawRect(brush, alpha = 0.4f)
                    drawRect(look.stroke?.let { SolidColor(it.ui) } ?: brush, Offset(wide / 2, wide / 2), Size(size.width - wide, size.height - wide), style = Stroke(wide, pathEffect = dashes(look.line, wide)))
                }
            }
            else -> if (look == null) {
                PointSymbol(PointShape.CIRCLE, brush)
            } else {
                // As big as on the map, up to what a row has room for.
                val radius = look.size.coerceIn(2f, SWATCH_POINT).dp
                Canvas(Modifier.size(radius * 2)) { drawPoint(look.shape, center, radius.toPx(), POINT_RIM.dp.toPx(), brush, look.stroke?.ui ?: Color.White) }
            }
        }
    }
}

// The biggest point (its radius) and the widest line a legend's row shows, in dp: bigger ones are shown as these.
private const val SWATCH_POINT = 11f
private const val SWATCH_LINE = 12f

/** How a line [width] pixels wide is broken when it is of [kind]; null for an unbroken one. */
fun dashes(kind: LineKind, width: Float): PathEffect? =
    if (kind == LineKind.SOLID) null else PathEffect.dashPathEffect(FloatArray(kind.pattern.size) { kind.pattern[it] * width })

/** A point of [shape] as the map draws it, 6 dp big, filled with [brush] from its left to its right, [round] round it. */
@Composable
fun PointSymbol(shape: PointShape, brush: Brush, round: Color = Color.White) {
    // Drawn within its own width: colours side by side are shared out over the point, not over what is round it.
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(12.dp)) { drawPoint(shape, center, 6.dp.toPx(), POINT_RIM.dp.toPx(), brush, round) }
    }
}

/**
 * A layer's fields, from its ⋮ menu: each with its own menu (rename, range,
 * delete, given by [menu]), and a way to add one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FieldsSheet(
    layer: String,
    fields: List<FormField>,
    detail: @Composable (FormField) -> String,
    icon: (FormField) -> ImageVector,
    menu: @Composable (FormField) -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    val clear = ListItemDefaults.colors(containerColor = Color.Transparent)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(
                stringResource(R.string.layer_fields_of, layer),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            for (field in fields) {
                ListItem(
                    headlineContent = { Text(field.name) },
                    supportingContent = { Text(detail(field)) },
                    leadingContent = { Icon(icon(field), null) },
                    trailingContent = { menu(field) },
                    colors = clear,
                )
            }
            FilledTonalButton(onClick = onAdd, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.field_add))
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Which group a layer goes into: one of [groups] (id to name), a new one, or out of the one it is in. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupPicker(
    layer: String,
    groups: List<Pair<String, String>>,
    inGroup: Boolean,
    onPick: (String) -> Unit,
    onNew: () -> Unit,
    onOut: () -> Unit,
    onDismiss: () -> Unit,
) {
    val clear = ListItemDefaults.colors(containerColor = Color.Transparent)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(
                stringResource(R.string.layer_move_title, layer),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            for ((id, name) in groups) {
                ListItem(
                    headlineContent = { Text(name) },
                    leadingContent = { Icon(Icons.Rounded.Folder, null) },
                    colors = clear,
                    modifier = Modifier.clickable { onPick(id) },
                )
            }
            ListItem(
                headlineContent = { Text(stringResource(R.string.layer_group_new)) },
                leadingContent = { Icon(Icons.Rounded.CreateNewFolder, null) },
                colors = clear,
                modifier = Modifier.clickable(onClick = onNew),
            )
            if (inGroup) {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.layer_move_out)) },
                    leadingContent = { Icon(Icons.Rounded.DriveFileMove, null) },
                    colors = clear,
                    modifier = Modifier.clickable(onClick = onOut),
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** A group's name: new ([current] empty) or changed, not one of [existing] (in any case). */
@Composable
fun GroupNameDialog(title: String, current: String, existing: List<String>, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    val trimmed = name.trim()
    val taken = existing.any { it.equals(trimmed, ignoreCase = true) && !it.equals(current, ignoreCase = true) }
    val valid = trimmed.isNotEmpty() && trimmed.length <= ProjectFormat.MAX_NAME && trimmed != current && !taken
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.layer_group_name)) },
                singleLine = true,
                isError = taken,
                supportingText = { if (taken) Text(stringResource(R.string.layer_group_taken)) },
            )
        },
        confirmButton = { TextButton(onClick = { onDone(trimmed) }, enabled = valid) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** What a layer is: what it holds, how many features and fields, and its coordinate system. */
@Composable
fun LayerPropertiesDialog(
    name: String,
    geometry: String?,
    count: String,
    fields: Int,
    srs: String?,
    extent: List<Double>? = null,
    source: String? = null,
    onDismiss: () -> Unit,
) {
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Info, null) },
        title = { Text(name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val kind = when {
                    geometry == null -> "—"
                    geometry == NO_SHAPES -> stringResource(R.string.layer_kind_table)
                    else -> LayerKind.of(geometry)?.let { stringResource(it.label) } ?: stringResource(R.string.layer_kind_mixed)
                }
                Property(stringResource(R.string.layer_property_kind), kind)
                Property(stringResource(R.string.layer_property_count), count)
                Property(stringResource(R.string.layer_property_fields), fields.toString())
                srs?.let { Property(stringResource(R.string.layer_crs), crsShort(it)) }
                // The box around its features, in its own coordinates, by two corners.
                extent?.let { box ->
                    val (southWest, northEast) = cornerTexts(box)
                    Property(stringResource(R.string.layer_property_southwest), southWest)
                    Property(stringResource(R.string.layer_property_northeast), northEast)
                }
                // The file it was imported from: a name that may be long, under its label.
                source?.let {
                    Column {
                        Text(stringResource(R.string.layer_property_source), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(it, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

/** Where a layer came from, as its info (the action layer.info) says: the file it was imported from; null when not known. */
internal fun layerSource(info: JsonObject?): String? = (info?.get("source") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

@Composable
private fun Property(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * The south-west and north-east corners of [box] (west, south, east, north)
 * as "x, y": to six places for degrees, two for metres and the like.
 */
fun cornerTexts(box: List<Double>): Pair<String, String> {
    val places = if (box.all { kotlin.math.abs(it) <= 360 }) 6 else 2
    fun text(v: Double) = java.math.BigDecimal(v).setScale(places, java.math.RoundingMode.HALF_UP).toPlainString()
    return "${text(box[0])}, ${text(box[1])}" to "${text(box[2])}, ${text(box[3])}"
}
