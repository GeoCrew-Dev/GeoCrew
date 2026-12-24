package org.geocrew.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.geology.Ages
import org.geocrew.core.geology.RockPatterns
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.files.manual.Help
import org.geocrew.core.style.BreakMethod
import org.geocrew.core.style.DEFAULT_RANGES
import org.geocrew.core.style.Drawn
import org.geocrew.core.style.LayerStyle
import org.geocrew.core.style.LineMark
import org.geocrew.core.style.Look
import org.geocrew.core.style.MAX_CLASSES
import org.geocrew.core.style.MAX_RANGES
import org.geocrew.core.style.MAX_RULES
import org.geocrew.core.style.MIN_RANGES
import org.geocrew.core.style.PointShape
import org.geocrew.core.style.RampPreset
import org.geocrew.core.style.StyleColor
import org.geocrew.core.style.StyleMode
import org.geocrew.core.style.StyleRange
import org.geocrew.core.style.StyleRule
import org.geocrew.core.style.ValuesFound
import org.geocrew.core.style.boundText
import org.geocrew.core.style.boundsOf
import org.geocrew.core.style.classesFor
import org.geocrew.core.style.labelOf
import org.geocrew.core.style.manualRanges
import org.geocrew.core.style.nextRuleColor
import org.geocrew.core.style.presetRamp
import org.geocrew.core.style.rampOf
import org.geocrew.core.style.rangesFor
import org.geocrew.core.style.recolored
import org.geocrew.core.style.ruleBroken
import org.geocrew.core.style.valuesLeftOut

/** What the legend and the style dialog call [rule]. */
@Composable
fun ruleText(rule: StyleRule): String = rule.name ?: filterSummary(rule.where)

/** How this style's labels are drawn on the map. */
internal fun LayerStyle.labelLook(collection: JsonObject?) = LabelLook(labelSize, labelColor.toArgb(), labelZoom, labelHalo?.toArgb(), labelOffset, worded(collection))

// Whether the labels of a layer in this style are worded by its expression: not when the layer cannot use it, and its field labels them.
private fun LayerStyle.worded(collection: JsonObject?): Boolean =
    labelExpr != null && collection != null && (collection["label_broken"] as? JsonPrimitive)?.contentOrNull != "true"

/** What gives a feature of [collection] drawn in [style] the text of its label; null when its layer has none. */
internal fun labelWords(style: LayerStyle, collection: JsonObject?): ((JsonObject) -> String?)? {
    if (style.worded(collection)) return ::labelOf
    val field = labelField(style, collection) ?: return null
    return { f -> ((f["properties"] as? JsonObject)?.get(field) as? JsonPrimitive)?.contentOrNull }
}

/** The field that labels a layer's features on the map, by its [style]: null for none. */
fun labelField(style: LayerStyle, collection: JsonObject?): String? = labelField(style, fieldNames(collection))

/** The field of a layer's [fields] that labels its features, by its [style]: null for none. */
fun labelField(style: LayerStyle, fields: List<String>): String? = when (val label = style.label) {
    null -> nameField(fields)
    "" -> null
    else -> label.takeIf { it in fields }
}

/** The number field types: a graduated style ranges over them, and they can have a value range. */
val NUMBER_TYPES = setOf("integer", "integer64", "real")

/** The label sizes to choose from: small, middle (the default) and big. */
private val LABEL_SIZES = listOf(R.string.style_label_small to 11f, R.string.style_label_middle to LayerStyle.DEFAULT_LABEL_SIZE, R.string.style_label_big to 17f)

/** From which map zoom the labels, or a layer, show (see MapLabels.ZOOMS): always, zoomed in, zoomed in far. */
private val SHOWN_FROM = listOf(R.string.style_label_always to 0, R.string.style_label_closer to MapLabels.ZOOMS[1], R.string.style_label_closest to MapLabels.ZOOMS[2])

/** The label colours to choose from: white (the default), black, yellow, red and blue. */
private val LABEL_COLORS = listOf(LayerStyle.DEFAULT_LABEL_COLOR, StyleColor.Black, StyleColor(0xFFFFEB3B), StyleColor(0xFFE53935), StyleColor(0xFF1E88E5))

/** A range as people read it: 10 – 20. */
@Composable
fun rangeText(range: StyleRange): String = stringResource(R.string.style_range, boundText(range.from), boundText(range.to))

/**
 * A layer's style to change: one colour from the palette; a colour for each
 * value of a field of [fields], the layer's, as [valuesOf] gives them; or
 * colours for ranges of a number field, made from a colour ramp over the
 * layer's features, read by [read] once they are needed; or a colour for each
 * of some rules, conditions on its fields; with the layer's
 * colour for the rest. By what the
 * layer holds ([geometry], an OGC name), a point's size, a line's width, an
 * area's fill, with a preview; and which field labels the features, if any.
 * [onSave] gets the style; [onReset] goes back to the default.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StyleDialog(
    layer: String,
    geometry: String?,
    style: LayerStyle,
    fields: List<FormField>,
    valuesOf: suspend (field: String) -> ValuesFound,
    read: suspend () -> JsonArray,
    onDismiss: () -> Unit,
    onSave: (LayerStyle) -> Unit,
    onReset: () -> Unit,
) {
    var color by remember { mutableStateOf(style.color) }
    var size by remember { mutableFloatStateOf(style.size) }
    var width by remember { mutableFloatStateOf(style.width) }
    var fill by remember { mutableFloatStateOf(style.fill) }
    var mode by remember { mutableStateOf(style.mode) }
    // The field coloured by its values, and the colour of each.
    var field by remember { mutableStateOf(style.field.takeIf { style.mode == StyleMode.CATEGORIZED }) }
    var classes by remember { mutableStateOf(style.classes) }
    // The number field coloured by ranges, and how the ranges are made.
    var number by remember { mutableStateOf(style.field.takeIf { style.mode == StyleMode.GRADUATED }) }
    var ranges by remember { mutableStateOf(style.ranges.orEmpty()) }
    var count by remember { mutableIntStateOf(style.ranges?.size?.coerceIn(MIN_RANGES, MAX_RANGES) ?: DEFAULT_RANGES) }
    var method by remember { mutableStateOf(style.method ?: BreakMethod.EQUAL) }
    // The colour ramp, its first colour to its last; a ready-made one may have one in the middle.
    var ramp by remember { mutableStateOf(rampOf(style.ranges.orEmpty(), style.color)) }
    // The bounds being typed by hand, while they are.
    var bounding by remember { mutableStateOf<List<String>?>(null) }
    var label by remember { mutableStateOf(style.label) }
    var attitude by remember { mutableStateOf(style.attitude) }
    var labelSize by remember { mutableFloatStateOf(style.labelSize) }
    var labelColor by remember { mutableStateOf(style.labelColor) }
    var labelZoom by remember { mutableIntStateOf(MapLabels.zoomClass(style.labelZoom)) }
    var from by remember { mutableIntStateOf(MapLabels.zoomClass(style.zoom)) }
    var shape by remember { mutableStateOf(style.shape) }
    var line by remember { mutableStateOf(style.line) }
    var stroke by remember { mutableStateOf(style.stroke) }
    var pattern by remember { mutableStateOf(style.pattern) }
    var mark by remember { mutableStateOf(style.mark) }
    var markLeft by remember { mutableStateOf(style.markLeft) }
    // The expression that words the labels; null for a field's values.
    var words by remember { mutableStateOf(style.labelExpr) }
    var halo by remember { mutableStateOf(style.labelHalo) }
    var offset by remember { mutableStateOf(style.labelOffset) }
    // The class, range or rule whose own size, shape and line are being chosen.
    var looking by remember { mutableStateOf<Pick?>(null) }
    var rules by remember { mutableStateOf(style.rules.orEmpty()) }
    // The place of the rule being changed, past the last for a new one.
    var ruling by remember { mutableStateOf<Int?>(null) }
    var picking by remember { mutableStateOf<Pick?>(null) }
    val point = geometry == null || geometry.contains("POINT")
    val area = holdsAreas(geometry)
    // The layer's features, read only for ranges.
    var features by remember { mutableStateOf<JsonArray?>(null) }
    val names = fields.map { it.name }
    val numbers = fields.filter { it.type in NUMBER_TYPES }.map { it.name }
    // The attitude symbol: for points whose layer has dip direction and dip fields.
    val attitudes = point && attitudeFields(fields) != null
    // The categorized field and its values, once read.
    var values by remember { mutableStateOf<Pair<String, ValuesFound>?>(null) }
    fun categorize(f: String) {
        field = f
        // The saved classes of this field at once; its other values follow when they are read.
        classes = if (style.mode == StyleMode.CATEGORIZED && style.field == f) style.classes else emptyList()
    }
    fun grade() {
        val f = number ?: return
        ranges = rangesFor(features ?: return, f, count, method, ramp)
    }
    // A new ramp colours the ranges anew: bounds typed by hand stay as they are.
    fun recolor(colors: List<StyleColor>) {
        ramp = colors
        if (method == BreakMethod.MANUAL) ranges = recolored(ranges, colors) else grade()
    }
    // The features are read the first time ranges are asked for, and ranges are made of them.
    LaunchedEffect(mode) {
        if (mode != StyleMode.GRADUATED || features != null) return@LaunchedEffect
        features = read()
        if (ranges.isEmpty()) grade()
    }
    // For each field chosen: values added since the style was saved get colours of their own.
    LaunchedEffect(field, mode) {
        val f = field ?: return@LaunchedEffect
        if (mode != StyleMode.CATEGORIZED || values?.first == f) return@LaunchedEffect
        val found = valuesOf(f)
        values = f to found
        classes = classesFor(found.commonest, classes)
    }
    // The symbol as the map will draw it: that of the first class, range or rule when there are some.
    val whole = LayerStyle(color, size, width, fill, shape = shape, line = line, stroke = stroke, pattern = pattern, mark = mark, markLeft = markLeft)
    // As one of no class is drawn.
    val plain = whole.drawnAs(color, null, Look.PLAIN)
    val shown = when (mode) {
        StyleMode.CATEGORIZED -> classes.firstOrNull()?.let { whole.drawnAs(it.color, it.scale, it.look) }
        StyleMode.GRADUATED -> ranges.firstOrNull()?.let { whole.drawnAs(it.color, null, it.look) }
        StyleMode.RULES -> rules.firstOrNull()?.let { whole.drawnAs(it.color, it.scale, it.look) }
        StyleMode.SINGLE -> null
    } ?: whole.drawnAs(color, null, Look.PLAIN)
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Palette, null) },
        title = { TitleWithHelp(stringResource(R.string.style_title, layer), Help.STYLE) },
        // How the features are coloured, and the preview: on the left on a phone in landscape.
        side = { sideBySide ->
            Column(if (sideBySide) Modifier.fillMaxHeight() else Modifier) {
                // Chips, which go on to another line: four names do not fit in one.
                FlowRow(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = mode == StyleMode.SINGLE, onClick = { mode = StyleMode.SINGLE }, label = { Text(stringResource(R.string.style_single)) })
                    FilterChip(
                        selected = mode == StyleMode.CATEGORIZED,
                        enabled = names.isNotEmpty(),
                        onClick = {
                            mode = StyleMode.CATEGORIZED
                            if (field == null) categorize(style.field?.takeIf { it in names && style.mode == StyleMode.CATEGORIZED } ?: names.first())
                        },
                        label = { Text(stringResource(R.string.style_categorized)) },
                    )
                    FilterChip(
                        selected = mode == StyleMode.GRADUATED,
                        enabled = numbers.isNotEmpty(),
                        onClick = {
                            mode = StyleMode.GRADUATED
                            if (number == null) {
                                number = numbers.first()
                                grade()
                            }
                        },
                        label = { Text(stringResource(R.string.style_graduated)) },
                    )
                    FilterChip(
                        selected = mode == StyleMode.RULES,
                        enabled = names.isNotEmpty(),
                        onClick = { mode = StyleMode.RULES },
                        label = { Text(stringResource(R.string.style_rules)) },
                    )
                }
                Preview(shown, fill, point, area, if (sideBySide) Modifier.weight(1f) else Modifier.height(72.dp))
            }
        },
        confirmButton = {
            TextButton(
                // A categorized style waits for its field's values, so that none is saved without its class; ranges wait for the features.
                enabled = (words == null || (!words.isNullOrBlank() && ';' !in words.orEmpty())) && when (mode) {
                    StyleMode.SINGLE -> true
                    StyleMode.CATEGORIZED -> values?.first == field
                    StyleMode.GRADUATED -> features != null
                    StyleMode.RULES -> rules.isNotEmpty()
                },
                onClick = {
                    onSave(
                        LayerStyle(
                            color, size, width, fill,
                            field = when (mode) {
                                StyleMode.CATEGORIZED -> field
                                StyleMode.GRADUATED -> number
                                StyleMode.SINGLE, StyleMode.RULES -> null
                            },
                            classes = if (mode == StyleMode.CATEGORIZED) classes else emptyList(),
                            label = label,
                            ranges = if (mode == StyleMode.GRADUATED) ranges else null,
                            method = method.takeIf { mode == StyleMode.GRADUATED },
                            attitude = attitude && attitudes,
                            labelSize = labelSize,
                            labelColor = labelColor,
                            labelZoom = labelZoom,
                            shape = shape,
                            rules = rules.takeIf { mode == StyleMode.RULES },
                            zoom = from,
                            line = line,
                            stroke = stroke,
                            labelExpr = words?.trim(),
                            labelHalo = halo,
                            labelOffset = offset,
                            pattern = pattern,
                            mark = mark,
                            markLeft = markLeft && mark != null,
                        ),
                    )
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onReset) { Text(stringResource(R.string.style_reset)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    ) {
        Column {
            when (mode) {
                StyleMode.CATEGORIZED -> {
                    val chosen = field
                    StyleField(names, chosen) { if (it != chosen) categorize(it) }
                    classes.forEachIndexed { i, c ->
                        ClassRow(c.value, geometry, whole.drawnAs(c.color, c.scale, c.look), { looking = Pick.Class(i) }) { picking = Pick.Class(i) }
                    }
                    ClassRow(stringResource(R.string.style_other), geometry, whole.drawnAs(color, null, Look.PLAIN)) { picking = Pick.Other }
                    // Values past the most a style lists go to "Other": the user is told how many.
                    val leftOut = values?.takeIf { it.first == chosen }?.second?.let { remember(it, classes) { valuesLeftOut(it, classes) } } ?: 0
                    if (leftOut > 0) {
                        Text(
                            pluralStringResource(R.plurals.style_left_out, leftOut, leftOut, MAX_CLASSES),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                }
                StyleMode.GRADUATED -> {
                    val chosen = number
                    StyleField(numbers, chosen) {
                        if (it != chosen) {
                            number = it
                            // Bounds typed for another field mean nothing for this one.
                            if (method == BreakMethod.MANUAL) method = BreakMethod.EQUAL
                            grade()
                        }
                    }
                    // Typed by hand, the bounds say how many ranges there are.
                    if (method != BreakMethod.MANUAL) {
                        StyleSlider(stringResource(R.string.style_count), count.toFloat(), MIN_RANGES.toFloat()..MAX_RANGES.toFloat(), steps = MAX_RANGES - MIN_RANGES - 1) {
                            val n = it.roundToInt()
                            if (n != count) {
                                count = n
                                grade()
                            }
                        }
                    }
                    // Chips, which go on to another line: four names do not fit in one.
                    FlowRow(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (m in BreakMethod.entries) {
                            val name = when (m) {
                                BreakMethod.EQUAL -> R.string.style_equal
                                BreakMethod.QUANTILE -> R.string.style_quantile
                                BreakMethod.NATURAL -> R.string.style_natural
                                BreakMethod.MANUAL -> R.string.style_manual
                            }
                            FilterChip(
                                selected = method == m,
                                onClick = {
                                    if (m == BreakMethod.MANUAL) {
                                        // From the ranges there are, or ones of equal width to begin with.
                                        val from = ranges.ifEmpty { features?.let { read -> number?.let { f -> rangesFor(read, f, count, BreakMethod.EQUAL, ramp) } }.orEmpty() }
                                        bounding = boundsOf(from).ifEmpty { listOf("0", "1", "2") }
                                    } else {
                                        method = m
                                        grade()
                                    }
                                },
                                label = { Text(stringResource(name)) },
                            )
                        }
                    }
                    if (method == BreakMethod.MANUAL) {
                        TextButton(onClick = { bounding = boundsOf(ranges) }) { Text(stringResource(R.string.style_bounds_change)) }
                    }
                    // The colour ramp, from its first colour to its last; a tap on either chooses another.
                    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.style_ramp), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        ColorDot(ramp.first().ui, 32.dp, Modifier.clickable { picking = Pick.RampStart })
                        Box(
                            Modifier.padding(horizontal = 8.dp).width(64.dp).height(12.dp).clip(CircleShape)
                                .background(Brush.horizontalGradient(ramp.map { it.ui })),
                        )
                        ColorDot(ramp.last().ui, 32.dp, Modifier.clickable { picking = Pick.RampEnd })
                    }
                    // Ready-made ramps.
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (preset in RampPreset.entries) {
                            val colors = presetRamp(preset, color)
                            val name = when (preset) {
                                RampPreset.BLUE_RED -> R.string.ramp_blue_red
                                RampPreset.GREEN_YELLOW_RED -> R.string.ramp_green_yellow_red
                                RampPreset.WHITE_BLACK -> R.string.ramp_white_black
                                RampPreset.SHADES -> R.string.ramp_shades
                            }
                            FilterChip(
                                selected = ramp == colors,
                                onClick = { recolor(colors) },
                                label = { Text(stringResource(name)) },
                                leadingIcon = { Box(Modifier.width(24.dp).height(8.dp).clip(CircleShape).background(Brush.horizontalGradient(colors.map { it.ui }))) },
                            )
                        }
                    }
                    ranges.forEachIndexed { i, r -> ClassRow(rangeText(r), geometry, whole.drawnAs(r.color, null, r.look), { looking = Pick.Range(i) }) { picking = Pick.Range(i) } }
                    ClassRow(stringResource(R.string.style_other), geometry, whole.drawnAs(color, null, Look.PLAIN)) { picking = Pick.Other }
                }
                StyleMode.RULES -> {
                    Text(
                        stringResource(R.string.style_rules_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(4.dp),
                    )
                    rules.forEachIndexed { i, r ->
                        RuleRow(
                            r, broken = ruleBroken(r.where, names),
                            onColor = { picking = Pick.Rule(i) },
                            onChange = { ruling = i },
                            onLook = { looking = Pick.Rule(i) },
                            onUp = { rules = rules.toMutableList().apply { add(i - 1, removeAt(i)) } }.takeIf { i > 0 },
                            onRemove = { rules = rules.filterIndexed { j, _ -> j != i } },
                        )
                    }
                    ClassRow(stringResource(R.string.style_other), geometry, whole.drawnAs(color, null, Look.PLAIN)) { picking = Pick.Other }
                    TextButton(enabled = rules.size < MAX_RULES, onClick = { ruling = rules.size }) { Text(stringResource(R.string.style_rule_add)) }
                }
                // A colour of the palette keeps the opacity there was.
                StyleMode.SINGLE -> ColorPalette(color.ui, onMore = { picking = Pick.Other }) { color = it.ofStyle.copy(alpha = color.alpha) }
            }
            if (point) {
                Text(stringResource(R.string.style_shape), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                ShapeChips(shape, shown.color) { shape = it }
                StyleSlider(stringResource(R.string.style_size), size, 2f..16f) { size = it }
            }
            if (attitudes) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.style_attitude), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.style_attitude_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = attitude, onCheckedChange = { attitude = it })
                }
            }
            if (!point) StyleSlider(stringResource(R.string.style_width), width, 1f..10f) { width = it }
            if (!point || area) LineChips(line) { line = it }
            if (!point && !area) MarkChips(mark, markLeft, plain) { m, left -> mark = m; markLeft = left }
            if (area) {
                PatternRow(pattern, plain) { pattern = it }
                // Each class whose value is a rock gets that rock's pattern; what is not known keeps what it has.
                if (mode == StyleMode.CATEGORIZED && classes.any { RockPatterns.of(it.value) != null }) {
                    TextButton(onClick = { classes = classes.map { c -> RockPatterns.of(c.value)?.let { c.copy(look = c.look.copy(pattern = it.id)) } ?: c } }) { Text(stringResource(R.string.geo_pattern_by_name)) }
                }
            }
            // Each class whose value says its geological age gets that age's colour, the youngest first as in a legend.
            val ages = LocalWords.current.lists.colors
            if (mode == StyleMode.CATEGORIZED && classes.any { Ages.of(it.value) != null }) {
                TextButton(onClick = {
                    classes = classes.map { c -> Ages.colorOf(c.value, ages)?.let { c.copy(color = StyleColor(it)) } ?: c }.sortedWith(compareBy(Ages.YOUNGEST_FIRST) { it.value })
                }) { Text(stringResource(R.string.geo_color_by_age)) }
            }
            if (area) StyleSlider(stringResource(R.string.style_fill), fill, 0f..1f, percent = true) { fill = it }
            if (point || area) ColorChoice(stringResource(R.string.style_stroke), stroke) { stroke = it }
            if (names.isNotEmpty()) {
                // Which field labels the features: the name field until another is chosen, or none.
                val labelled = labelField(LayerStyle(color, label = label), names)
                Text(stringResource(R.string.style_label), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = words == null, onClick = { words = null }, label = { Text(stringResource(R.string.style_label_field)) })
                    // Starts from the field it was labelled by, for something to go on from.
                    FilterChip(
                        selected = words != null,
                        onClick = { if (words == null) words = labelled?.let { "\"" + it.replace("\"", "\"\"") + "\"" }.orEmpty() },
                        label = { Text(stringResource(R.string.style_label_words)) },
                    )
                }
                val expression = words
                if (expression != null) {
                    ExpressionField(
                        expression, { words = it }, stringResource(R.string.style_label_expression), names,
                        problem = stringResource(R.string.filter_no_semicolon).takeIf { ';' in expression },
                    )
                    Text(stringResource(R.string.style_label_words_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    // "None": no field labels them.
                    PickList(
                        stringResource(R.string.style_label_which), names, labelled ?: "", required = false,
                        empty = stringResource(R.string.filter_no_fields), none = stringResource(R.string.style_label_none),
                    ) { label = it }
                }
                if (labelled != null || words != null) {
                    // How big the labels are, and their colour.
                    FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((text, size) in LABEL_SIZES) {
                            FilterChip(selected = labelSize == size, onClick = { labelSize = size }, label = { Text(stringResource(text)) })
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (c in LABEL_COLORS) {
                            val described = stringResource(R.string.style_label_color)
                            ColorDot(
                                c.ui, 32.dp,
                                Modifier
                                    .border(if (c == labelColor) 3.dp else 1.dp, if (c == labelColor) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                                    .clickable { labelColor = c }
                                    .semantics { contentDescription = described; selected = c == labelColor },
                            )
                        }
                    }
                    ColorChoice(stringResource(R.string.style_label_halo), halo) { halo = it }
                    OffsetSliders(offset) { offset = it }
                    // From which zoom on the labels show: always, or only once the map is zoomed in.
                    FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((text, zoom) in SHOWN_FROM) {
                            FilterChip(selected = labelZoom == zoom, onClick = { labelZoom = zoom }, label = { Text(stringResource(text)) })
                        }
                    }
                }
            }
            // From which zoom on the layer itself shows: one of many features covers the whole map when zoomed out.
            Text(stringResource(R.string.style_shown_from), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((text, zoom) in SHOWN_FROM) {
                    FilterChip(selected = from == zoom, onClick = { from = zoom }, label = { Text(stringResource(text)) })
                }
            }
        }
    }
    picking?.let { p ->
        val (title, current) = when (p) {
            is Pick.Class -> classes.getOrNull(p.index)?.let { it.value to it.color } ?: (layer to color)
            is Pick.Range -> ranges.getOrNull(p.index)?.let { rangeText(it) to it.color } ?: (layer to color)
            is Pick.Rule -> rules.getOrNull(p.index)?.let { ruleText(it) to it.color } ?: (layer to color)
            Pick.Other -> (if (mode == StyleMode.SINGLE) layer else stringResource(R.string.style_other)) to color
            Pick.RampStart -> stringResource(R.string.style_ramp) to ramp.first()
            Pick.RampEnd -> stringResource(R.string.style_ramp) to ramp.last()
        }
        ColorPickerDialog(title = title, selected = current.ui, onDismiss = { picking = null }) { colour ->
            val picked = colour.ofStyle
            picking = null
            when (p) {
                is Pick.Class -> classes = classes.mapIndexed { i, c -> if (i == p.index) c.copy(color = picked) else c }
                is Pick.Range -> ranges = ranges.mapIndexed { i, r -> if (i == p.index) r.copy(color = picked) else r }
                is Pick.Rule -> rules = rules.mapIndexed { i, r -> if (i == p.index) r.copy(color = picked) else r }
                Pick.Other -> color = picked
                Pick.RampStart -> recolor(listOf(picked) + ramp.drop(1))
                Pick.RampEnd -> recolor(ramp.dropLast(1) + picked)
            }
        }
    }
    looking?.let { p ->
        val (title, color, own) = when (p) {
            is Pick.Class -> classes.getOrNull(p.index)?.let { Triple(it.value, it.color, it.scale to it.look) }
            is Pick.Range -> ranges.getOrNull(p.index)?.let { Triple(rangeText(it), it.color, null to it.look) }
            is Pick.Rule -> rules.getOrNull(p.index)?.let { Triple(ruleText(it), it.color, it.scale to it.look) }
            else -> null
        } ?: return@let
        // A class sized by times its layer's keeps that until it is given a size of its own.
        fun set(look: Look, plain: Boolean = false) {
            looking = null
            when (p) {
                is Pick.Class -> classes = classes.mapIndexed { i, c -> if (i == p.index) c.copy(look = look, scale = c.scale.takeUnless { plain }) else c }
                is Pick.Range -> ranges = ranges.mapIndexed { i, r -> if (i == p.index) r.copy(look = look) else r }
                is Pick.Rule -> rules = rules.mapIndexed { i, r -> if (i == p.index) r.copy(look = look, scale = r.scale.takeUnless { plain }) else r }
                else -> Unit
            }
        }
        LookDialog(
            title, whole.drawnAs(color, own.first, Look.PLAIN), own.second, point = point, line = !point, area = area,
            onDismiss = { looking = null },
            onPlain = { set(Look.PLAIN, plain = true) }.takeIf { own.second != Look.PLAIN || own.first != null },
        ) { set(it) }
    }
    ruling?.let { i ->
        RuleDialog(rules.getOrNull(i), fields, onDismiss = { ruling = null }) { where, name ->
            ruling = null
            rules = if (i < rules.size) {
                rules.mapIndexed { j, r -> if (j == i) r.copy(where = where, name = name) else r }
            } else {
                rules + StyleRule(where, nextRuleColor(rules, color), name = name)
            }
        }
    }
    bounding?.let { texts ->
        BoundsDialog(texts, ramp, onDismiss = { bounding = null }) { made ->
            bounding = null
            method = BreakMethod.MANUAL
            ranges = made
            count = made.size
        }
    }
}

/**
 * The bounds of a graduated style's ranges, typed by hand ([start], lowest
 * first): one more or one fewer range, from two to nine; each bound bigger
 * than the one before. [onDone] gets the ranges, coloured along [ramp].
 */
@Composable
private fun BoundsDialog(start: List<String>, ramp: List<StyleColor>, onDismiss: () -> Unit, onDone: (List<StyleRange>) -> Unit) {
    val texts = remember { mutableStateListOf<String>().apply { addAll(start) } }
    val made = manualRanges(texts, ramp)
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.style_bounds_title)) },
        confirmButton = { TextButton(enabled = made != null, onClick = { made?.let(onDone) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        text = {
            Column {
                Text(stringResource(R.string.style_bounds_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                texts.forEachIndexed { i, t ->
                    OutlinedTextField(
                        t, { texts[i] = it },
                        singleLine = true,
                        isError = t.trim().toDoubleOrNull() == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
                if (made == null && texts.all { it.trim().toDoubleOrNull() != null }) {
                    Text(stringResource(R.string.style_bounds_order), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
                }
                Row {
                    TextButton(enabled = texts.size <= MAX_RANGES, onClick = {
                        // One more range above the last, as wide as the one before it.
                        val last = texts.last().trim().toDoubleOrNull()
                        val before = texts.getOrNull(texts.size - 2)?.trim()?.toDoubleOrNull()
                        texts += if (last != null && before != null && last > before) boundText(last + (last - before)) else ""
                    }) { Text(stringResource(R.string.style_bounds_more)) }
                    TextButton(enabled = texts.size > MIN_RANGES + 1, onClick = { texts.removeAt(texts.lastIndex) }) { Text(stringResource(R.string.style_bounds_fewer)) }
                }
            }
        },
    )
}

/**
 * One rule of a style, [rule] or a new one: its condition on the layer's
 * [fields], in the editor filters are made in, and a name for the legend,
 * which may be left empty. [onDone] gets both.
 */
@Composable
private fun RuleDialog(rule: StyleRule?, fields: List<FormField>, onDismiss: () -> Unit, onDone: (where: String, name: String?) -> Unit) {
    val names = fields.map { it.name }
    val state = remember { ConditionState(rule?.where.orEmpty(), names, fields.filter(::numberField).map { it.name }.toSet(), first = names.firstOrNull().orEmpty()) }
    var name by remember { mutableStateOf(rule?.name.orEmpty()) }
    val where = state.result
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(if (rule == null) R.string.style_rule_add else R.string.style_rule_change)) },
        confirmButton = { TextButton(enabled = where != null, onClick = { where?.let { onDone(it, name.trim().ifEmpty { null }) } }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        text = {
            Column {
                ConditionEditor(state)
                OutlinedTextField(
                    name, { name = it }, singleLine = true,
                    label = { Text(stringResource(R.string.style_rule_name)) },
                    supportingText = { Text(stringResource(R.string.style_rule_name_hint)) },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
    )
}

// Whose colour is being chosen: a class's, a range's, a rule's, the rest's, or an end of the ramp.
private sealed interface Pick {
    data class Class(val index: Int) : Pick

    data class Range(val index: Int) : Pick

    data class Rule(val index: Int) : Pick

    data object Other : Pick

    data object RampStart : Pick

    data object RampEnd : Pick
}

// The field that colours the features, [chosen] shown, picked from a list as a tool's field is.
@Composable
private fun StyleField(fields: List<String>, chosen: String?, onChoose: (String) -> Unit) {
    Spacer(Modifier.height(12.dp))
    PickList(stringResource(R.string.style_field), fields, chosen ?: "", required = true, empty = stringResource(R.string.filter_no_fields), onPick = onChoose)
    Spacer(Modifier.height(8.dp))
}

// A value or a range of a style, in a layer of [geometry], and what it is drawn in; a tap chooses another colour, and the button beside it the rest ([onLook]).
@Composable
private fun ClassRow(value: String, geometry: String?, drawn: Drawn, onLook: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).clickable(onClick = onClick).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LegendSwatch(geometry, listOf(drawn.color.ui), visible = true, drawn)
        Spacer(Modifier.width(12.dp))
        Text(value, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (onLook != null) IconButton(onClick = onLook) { Icon(Icons.Rounded.Tune, stringResource(R.string.look_of, value)) }
    }
}

// A rule of a style: its colour, which a tap changes; what it is called, a tap on which changes the rule; its size and shape, moving
// it before the one above ([onUp], null for the first), and taking it away. A [broken] one says so.
@Composable
private fun RuleRow(rule: StyleRule, broken: Boolean, onColor: () -> Unit, onChange: () -> Unit, onLook: () -> Unit, onUp: (() -> Unit)?, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        val described = stringResource(R.string.style_rule_color)
        ColorDot(rule.color.ui, 32.dp, Modifier.padding(start = 4.dp).clickable(onClick = onColor).semantics { contentDescription = described })
        Column(Modifier.weight(1f).clip(MaterialTheme.shapes.small).clickable(onClick = onChange).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(ruleText(rule), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (broken) Text(stringResource(R.string.style_rule_broken), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        IconButton(onClick = onLook) { Icon(Icons.Rounded.Tune, stringResource(R.string.look_of, ruleText(rule))) }
        if (onUp != null) IconButton(onClick = onUp) { Icon(Icons.Rounded.ArrowUpward, stringResource(R.string.move_up)) }
        IconButton(onClick = onRemove) { Icon(Icons.Rounded.Close, stringResource(R.string.style_rule_remove)) }
    }
}

@Composable
private fun StyleSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, percent: Boolean = false, steps: Int = 0, onChange: (Float) -> Unit) {
    val shown = if (percent) "${(value * 100).roundToInt()}%" else String.format(Locale.ROOT, "%.0f", value)
    Text("$label $shown", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
    Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps)
}

// The symbol as the map draws it: a point, a line, or an area with its outline.
@Composable
private fun Preview(look: Drawn, fill: Float, point: Boolean, area: Boolean, modifier: Modifier) {
    Canvas(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        val d = density
        val color = look.color.ui
        val width = look.width * d
        val broken = dashes(look.line, width)
        when {
            point -> drawPoint(look.shape, Offset(this.size.width / 2, this.size.height / 2), look.size * d, POINT_RIM * d, SolidColor(color), look.stroke?.ui ?: Color.White)
            area -> {
                val path = Path().apply {
                    moveTo(this@Canvas.size.width * 0.25f, this@Canvas.size.height * 0.2f)
                    lineTo(this@Canvas.size.width * 0.75f, this@Canvas.size.height * 0.3f)
                    lineTo(this@Canvas.size.width * 0.65f, this@Canvas.size.height * 0.8f)
                    lineTo(this@Canvas.size.width * 0.3f, this@Canvas.size.height * 0.75f)
                    close()
                }
                drawPath(path, color.copy(alpha = fill))
                clipPath(path) { fillPattern(look) }
                drawPath(path, look.stroke?.ui ?: color, style = Stroke(width, join = StrokeJoin.Round, pathEffect = broken))
            }
            else -> {
                val path = Path().apply {
                    moveTo(this@Canvas.size.width * 0.15f, this@Canvas.size.height * 0.7f)
                    lineTo(this@Canvas.size.width * 0.4f, this@Canvas.size.height * 0.3f)
                    lineTo(this@Canvas.size.width * 0.6f, this@Canvas.size.height * 0.6f)
                    lineTo(this@Canvas.size.width * 0.85f, this@Canvas.size.height * 0.25f)
                }
                val (w, h) = this.size.width.toDouble() to this.size.height.toDouble()
                lineMarks(look, listOf(Xy(w * 0.15, h * 0.7), Xy(w * 0.4, h * 0.3), Xy(w * 0.6, h * 0.6), Xy(w * 0.85, h * 0.25)), LineMark.height(look.width.toDouble(), 7.0) * d, width)
                drawPath(path, color, style = Stroke(width, cap = if (broken == null) StrokeCap.Round else StrokeCap.Butt, join = StrokeJoin.Round, pathEffect = broken))
            }
        }
    }
}
