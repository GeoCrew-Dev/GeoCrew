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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.files.NaturalOrder
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.Filters

/** One value of a categorized style's field and the colour it is drawn in. */
data class StyleClass(val value: String, val color: Color, val scale: Float? = null)

/** The sizes a class can take, as times the layer's own size or width: null for the layer's. */
val CLASS_SCALES: List<Float?> = listOf(null, 0.6f, 1.5f, 2f)

/** The class size after [scale] in [CLASS_SCALES], round to the first; one not listed goes back to the first too. */
fun nextScale(scale: Float?): Float? = CLASS_SCALES[(CLASS_SCALES.indexOf(scale) + 1) % CLASS_SCALES.size]

/** One range of a graduated style's field, from [from] up to [to] (the last range takes [to] too), and its colour. */
data class StyleRange(val from: Double, val to: Double, val color: Color)

/**
 * One rule of a style by rules: features that meet [where] (an SQLite
 * expression, as a filter is) are drawn in [color], [scale] times the layer's
 * size or width; [name] is what the legend calls it, null for the condition itself.
 */
data class StyleRule(val where: String, val color: Color, val scale: Float? = null, val name: String? = null)

/** Whether a rule by [where] cannot be used on a layer with [fields]: a field it names has gone. */
fun ruleBroken(where: String, fields: List<String>): Boolean =
    Filters.quotedNames(where).any { name -> !name.equals("fid", ignoreCase = true) && fields.none { it.equals(name, ignoreCase = true) } }

/** What the legend and the style dialog call [rule]. */
@Composable
fun ruleText(rule: StyleRule): String = rule.name ?: filterSummary(rule.where)

/** The rule of its layer's style that [feature] is drawn by, as layer.features says; null for none. */
fun ruleOf(feature: JsonObject?): Int? = (feature?.get(RULE) as? JsonPrimitive)?.intOrNull

/** The member of a feature [ruleOf] reads. */
internal const val RULE = "rule"

/** How a style colours its features: in one colour, by the values of a field, by ranges of a number field, or by rules. */
enum class StyleMode { SINGLE, CATEGORIZED, GRADUATED, RULES }

/**
 * How a layer is drawn (ADR 0006): its colour, a point's radius and a line's
 * width in dp, an area's fill opacity. A categorized style also has a [field]
 * and a colour for each of its values ([classes]); features with any other
 * value keep [color]. A graduated style has a number [field] and [ranges]
 * instead; a style by [rules] has no field, and a feature goes by the first
 * rule it meets, which the project works out ([ruleOf]). [label] is the field whose values label the features: null for
 * the layer's name field, empty for no labels; [labelSize] and [labelColor]
 * are how big and in what colour the labels are drawn, [labelZoom] from
 * which map zoom on.
 */
data class LayerStyle(
    val color: Color,
    val size: Float = DEFAULT_SIZE,
    val width: Float = DEFAULT_WIDTH,
    val fill: Float = DEFAULT_FILL,
    val field: String? = null,
    val classes: List<StyleClass> = emptyList(),
    val label: String? = null,
    val ranges: List<StyleRange>? = null,
    /** How the [ranges] were made, to make them so again; null when the style did not say. */
    val method: BreakMethod? = null,
    /** Whether each point's attitude is drawn as a symbol (a point layer with attitude fields). */
    val attitude: Boolean = false,
    /** The labels' type size in dp. */
    val labelSize: Float = DEFAULT_LABEL_SIZE,
    /** The labels' colour; a dark one gets a light halo. */
    val labelColor: Color = DEFAULT_LABEL_COLOR,
    /** The map zoom from which the labels show: 0 for always. */
    val labelZoom: Int = 0,
    /** The shape its points are drawn in. */
    val shape: PointShape = PointShape.CIRCLE,
    /** The rules of a style by rules, the first that a feature meets first; null for a style of another kind. */
    val rules: List<StyleRule>? = null,
    /** The map zoom from which the layer is drawn at all: 0 for always. */
    val zoom: Int = 0,
) {
    /** How it colours its features. */
    val mode: StyleMode
        get() = when {
            rules != null -> StyleMode.RULES
            // In a getter, field is the property's own: the style's field is this.field.
            this.field == null -> StyleMode.SINGLE
            ranges != null -> StyleMode.GRADUATED
            else -> StyleMode.CATEGORIZED
        }

    private val byValue: Map<String, String> by lazy { classes.associate { it.value to mapColor(it.color) } }
    private val byRange: List<String> by lazy { ranges.orEmpty().map { mapColor(it.color) } }
    private val byRule: List<String> by lazy { rules.orEmpty().map { mapColor(it.color) } }
    private val scales: Map<String, Float> by lazy { classes.mapNotNull { c -> c.scale?.let { c.value to it } }.toMap() }

    // How many times its layer's size or width a feature with [properties], by rule [rule], is drawn: a class or a rule says.
    private fun scaleFor(properties: JsonObject?, rule: Int?): Float {
        if (rules != null) return rule?.let(rules::getOrNull)?.scale ?: 1f
        if (ranges != null || scales.isEmpty()) return 1f
        val field = field ?: return 1f
        val value = (properties?.get(field) as? JsonPrimitive)?.contentOrNull ?: return 1f
        return scales[value] ?: 1f
    }

    /** A point's size for a feature with [properties], by rule [rule] ([ruleOf]): its class's or rule's own where it has one. */
    fun sizeFor(properties: JsonObject?, rule: Int? = null): Float = size * scaleFor(properties, rule)

    /** A line's width for a feature with [properties], by rule [rule] ([ruleOf]): its class's or rule's own where it has one. */
    fun widthFor(properties: JsonObject?, rule: Int? = null): Float = width * scaleFor(properties, rule)

    /** The colour a feature with [properties], by rule [rule] ([ruleOf]), is drawn in, as MapLibre takes it (see [mapColor]). */
    fun mapColorFor(properties: JsonObject?, rule: Int? = null): String {
        val other = mapColor(color)
        if (rules != null) return rule?.let(byRule::getOrNull) ?: other
        val field = field ?: return other
        val value = (properties?.get(field) as? JsonPrimitive)?.contentOrNull ?: return other
        val ranges = ranges ?: return byValue[value] ?: other
        return rangeOf(ranges, value.toDoubleOrNull() ?: return other)?.let { byRange[it] } ?: other
    }

    /** The colour a feature with [properties], by rule [rule] ([ruleOf]), is drawn in. */
    fun colorFor(properties: JsonObject?, rule: Int? = null): Color {
        if (rules != null) return rule?.let(rules::getOrNull)?.color ?: color
        val field = field ?: return color
        val value = (properties?.get(field) as? JsonPrimitive)?.contentOrNull ?: return color
        val ranges = ranges ?: return classes.firstOrNull { it.value == value }?.color ?: color
        return rangeOf(ranges, value.toDoubleOrNull() ?: return color)?.let { ranges[it].color } ?: color
    }

    /** Every colour (ARGB) and size a point may be drawn in: the layer's own, and those of its classes, ranges or rules. */
    internal fun pointLooks(): Set<Pair<Int, Float>> {
        val own = color.toArgb() to size
        if (rules != null) return setOf(own) + rules.map { it.color.toArgb() to size * (it.scale ?: 1f) }
        if (field == null) return setOf(own)
        return setOf(own) + (ranges?.map { it.color.toArgb() to size } ?: classes.map { it.color.toArgb() to size * (it.scale ?: 1f) })
    }

    /** As layer.style takes it. */
    fun json(): JsonObject = buildJsonObject {
        put("color", colorHex(color))
        put("size", size.toDouble())
        put("width", width.toDouble())
        put("fill", fill.toDouble())
        if (field != null) {
            put("field", field)
            val ranges = ranges
            if (ranges != null) {
                putJsonArray("ranges") {
                    for (r in ranges) addJsonObject { put("from", r.from); put("to", r.to); put("color", colorHex(r.color)) }
                }
                method?.let { put("method", it.name.lowercase()) }
            } else {
                putJsonArray("classes") {
                    for (c in classes) {
                        addJsonObject {
                            put("value", c.value)
                            put("color", colorHex(c.color))
                            c.scale?.let { put("scale", it.toDouble()) }
                        }
                    }
                }
            }
        }
        val rules = rules
        if (rules != null) {
            putJsonArray("rules") {
                for (r in rules) {
                    addJsonObject {
                        put("where", r.where)
                        put("color", colorHex(r.color))
                        r.scale?.let { put("scale", it.toDouble()) }
                        r.name?.let { put("name", it) }
                    }
                }
            }
        }
        if (label != null) put("label", label)
        if (attitude) put("attitude", true)
        if (labelSize != DEFAULT_LABEL_SIZE) put("label_size", labelSize.toDouble())
        if (labelColor != DEFAULT_LABEL_COLOR) put("label_color", colorHex(labelColor))
        if (labelZoom != 0) put("label_zoom", labelZoom)
        if (zoom != 0) put("zoom", zoom)
        if (shape != PointShape.CIRCLE) put("shape", shape.key)
    }

    companion object {
        const val DEFAULT_LABEL_SIZE = 13f
        val DEFAULT_LABEL_COLOR = Color.White
        const val DEFAULT_SIZE = 6f
        const val DEFAULT_WIDTH = 3f
        const val DEFAULT_FILL = 0.25f
    }
}

/** How this style's labels are drawn on the map. */
internal fun LayerStyle.labelLook() = LabelLook(labelSize, labelColor.toArgb(), labelZoom)

/** A layer's style as project.current lists it, with [fallback] for its colour when it has none of its own. */
fun styleOf(layer: JsonObject, fallback: Color): LayerStyle {
    val style = layer["style"] as? JsonObject
    fun number(key: String) = (style?.get(key) as? JsonPrimitive)?.floatOrNull
    val color = (style?.get("color") as? JsonPrimitive)?.contentOrNull?.let(::colorOf)
    val field = (style?.get("field") as? JsonPrimitive)?.contentOrNull
    val classes = (style?.get("classes") as? JsonArray).orEmpty().mapNotNull { c ->
        val o = c as? JsonObject ?: return@mapNotNull null
        val value = (o["value"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        val shown = (o["color"] as? JsonPrimitive)?.contentOrNull?.let(::colorOf) ?: return@mapNotNull null
        // A size the style left out, or one past what the action takes, is the layer's own.
        val scale = (o["scale"] as? JsonPrimitive)?.floatOrNull?.takeIf { it in 0.25f..4f }
        StyleClass(value, shown, scale)
    }
    val ranges = (style?.get("ranges") as? JsonArray)?.mapNotNull { r ->
        val o = r as? JsonObject ?: return@mapNotNull null
        val from = (o["from"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
        val to = (o["to"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
        val shown = (o["color"] as? JsonPrimitive)?.contentOrNull?.let(::colorOf) ?: return@mapNotNull null
        StyleRange(from, to, shown)
    }
    // One that cannot be read keeps its place, for a feature's rule is a place in the list: it is drawn as the rest.
    val rules = (style?.get("rules") as? JsonArray)?.map { r ->
        val o = r as? JsonObject
        fun text(key: String) = (o?.get(key) as? JsonPrimitive)?.contentOrNull
        val scale = (o?.get("scale") as? JsonPrimitive)?.floatOrNull?.takeIf { it in 0.25f..4f }
        StyleRule(text("where").orEmpty(), text("color")?.let(::colorOf) ?: color ?: fallback, scale, text("name")?.takeIf { it.isNotBlank() })
    }?.takeIf { it.isNotEmpty() && field == null }
    return LayerStyle(
        color ?: fallback,
        number("size") ?: LayerStyle.DEFAULT_SIZE,
        number("width") ?: LayerStyle.DEFAULT_WIDTH,
        number("fill") ?: LayerStyle.DEFAULT_FILL,
        field,
        if (field == null) emptyList() else classes,
        (style?.get("label") as? JsonPrimitive)?.takeIf { it.isString }?.content,
        if (field == null) null else ranges,
        (style?.get("method") as? JsonPrimitive)?.contentOrNull?.let { m -> BreakMethod.entries.firstOrNull { it.name.equals(m, ignoreCase = true) } },
        (style?.get("attitude") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true,
        number("label_size") ?: LayerStyle.DEFAULT_LABEL_SIZE,
        (style?.get("label_color") as? JsonPrimitive)?.contentOrNull?.let(::colorOf) ?: LayerStyle.DEFAULT_LABEL_COLOR,
        number("label_zoom")?.toInt()?.coerceIn(0, 22) ?: 0,
        PointShape.of((style?.get("shape") as? JsonPrimitive)?.contentOrNull),
        rules,
        number("zoom")?.toInt()?.coerceIn(0, 22) ?: 0,
    )
}

/** The field that labels a layer's features on the map, by its [style]: null for none. */
fun labelField(style: LayerStyle, collection: JsonObject?): String? = labelField(style, fieldNames(collection))

/** The field of a layer's [fields] that labels its features, by its [style]: null for none. */
fun labelField(style: LayerStyle, fields: List<String>): String? = when (val label = style.label) {
    null -> nameField(fields)
    "" -> null
    else -> label.takeIf { it in fields }
}

private fun colorOf(hex: String): Color? = if (hex.startsWith("#")) colorOfCode(hex.substring(1)) else null

/** A colour as a style keeps it: #rrggbb, or #rrggbbaa when it is not opaque. */
fun colorHex(color: Color): String = "#" + hexCode(color, alpha = true).lowercase()

/** A colour as MapLibre takes it: #rrggbb, or rgba() when it is not opaque. */
fun mapColor(color: Color): String {
    val argb = color.toArgb()
    val a = (argb ushr 24) and 0xff
    if (a == 0xff) return "#%06x".format(argb and 0xffffff)
    return "rgba(%d, %d, %d, %.3f)".format(Locale.ROOT, (argb shr 16) and 0xff, (argb shr 8) and 0xff, argb and 0xff, a / 255.0)
}

/** The most values a categorized style lists; features with others keep the layer's colour. */
const val MAX_CLASSES = 100

/** The most rules a style has. */
const val MAX_RULES = 50

/** The colour a new rule begins with: the first of the palette that no rule of [rules] has, nor the rest ([other]). */
fun nextRuleColor(rules: List<StyleRule>, other: Color): Color {
    val used = rules.map { it.color.copy(alpha = 1f) } + other.copy(alpha = 1f)
    return CLASS_COLORS.firstOrNull { it !in used } ?: CLASS_COLORS[rules.size % CLASS_COLORS.size]
}

/** The values of a field as layer.field.values gives them: each once, the [commonest] first, not all when there are many; and how many there are in all. */
data class ValuesFound(val commonest: List<String>, val distinct: Int)

/** What layer.field.values answered ([out]). */
fun valuesFound(out: JsonObject): ValuesFound {
    val values = (out["values"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("value") as? JsonPrimitive)?.contentOrNull }
    return ValuesFound(values, (out["distinct"] as? JsonPrimitive)?.intOrNull ?: values.size)
}

/**
 * The classes for a field's [values], the commonest first: those in [kept]
 * first, as they were, then the others in natural order, in the next colours
 * of the palette. Past [MAX_CLASSES], the values fewest features have go
 * without.
 */
fun classesFor(values: List<String>, kept: List<StyleClass>): List<StyleClass> {
    val known = kept.map { it.value }.toSet()
    val added = values.filter { it !in known }.take((MAX_CLASSES - kept.size).coerceAtLeast(0)).sortedWith(NaturalOrder)
    return (kept + added.mapIndexed { i, v -> StyleClass(v, CLASS_COLORS[(kept.size + i) % CLASS_COLORS.size]) }).take(MAX_CLASSES)
}

/**
 * How many of a field's values ([found]) have no class of their own, past
 * [MAX_CLASSES], and so take the layer's colour. When not every value is
 * listed, a class whose value is not among them is taken to have features.
 */
fun valuesLeftOut(found: ValuesFound, classes: List<StyleClass>): Int {
    val listed = classes.map { it.value }.toSet()
    val seen = found.commonest.count { it !in listed }
    return if (found.distinct <= found.commonest.size) seen else maxOf(seen, found.distinct - listed.size)
}

/** The number field types: a graduated style ranges over them, and they can have a value range. */
val NUMBER_TYPES = setOf("integer", "integer64", "real")

// How many ranges a graduated style makes: at least, at most, and to begin with; and its ramp to begin with.
private const val MIN_RANGES = 2
private const val MAX_RANGES = 9
private const val DEFAULT_RANGES = 5
private val RAMP_START = Color(0xFFFFF59D)
private val RAMP_END = Color(0xFFC62828)

/** The label sizes to choose from: small, middle (the default) and big. */
private val LABEL_SIZES = listOf(R.string.style_label_small to 11f, R.string.style_label_middle to LayerStyle.DEFAULT_LABEL_SIZE, R.string.style_label_big to 17f)

/** From which map zoom the labels, or a layer, show (see MapLabels.ZOOMS): always, zoomed in, zoomed in far. */
private val SHOWN_FROM = listOf(R.string.style_label_always to 0, R.string.style_label_closer to MapLabels.ZOOMS[1], R.string.style_label_closest to MapLabels.ZOOMS[2])

/** The label colours to choose from: white (the default), black, yellow, red and blue. */
private val LABEL_COLORS = listOf(LayerStyle.DEFAULT_LABEL_COLOR, Color.Black, Color(0xFFFFEB3B), Color(0xFFE53935), Color(0xFF1E88E5))

/** The range of [ranges] that [value] falls in, by its place; null for none. */
fun rangeOf(ranges: List<StyleRange>, value: Double): Int? = ranges.indices.firstOrNull { i ->
    val r = ranges[i]
    value >= r.from && (value < r.to || (i == ranges.lastIndex && value <= r.to))
}

/** How the bounds of a number field's ranges are chosen: worked out from the values, or typed by hand (MANUAL). */
enum class BreakMethod { EQUAL, QUANTILE, NATURAL, MANUAL }

/** The colour at [t] (0 to 1) along [ramp], its colours spread evenly from one end to the other. */
fun rampColor(ramp: List<Color>, t: Float): Color {
    if (ramp.size == 1) return ramp.single()
    val x = t.coerceIn(0f, 1f) * (ramp.size - 1)
    val i = x.toInt().coerceAtMost(ramp.size - 2)
    return lerp(ramp[i], ramp[i + 1], x - i)
}

/** [ranges] coloured along [ramp] again, from its first colour to its last; their bounds kept. */
fun recolored(ranges: List<StyleRange>, ramp: List<Color>): List<StyleRange> =
    ranges.mapIndexed { i, r -> r.copy(color = rampColor(ramp, if (ranges.size == 1) 0f else i.toFloat() / (ranges.lastIndex))) }

/**
 * The bounds of [ranges] as people read them, lowest first, to change by
 * hand. The outermost two are shortened outwards, so the least and the
 * greatest value stay inside when nothing is changed.
 */
fun boundsOf(ranges: List<StyleRange>): List<String> {
    if (ranges.isEmpty()) return emptyList()
    fun outward(value: Double, way: RoundingMode) =
        BigDecimal.valueOf(value).round(MathContext(BOUND_DIGITS, way)).stripTrailingZeros().toPlainString()
    return listOf(outward(ranges.first().from, RoundingMode.FLOOR)) +
        ranges.dropLast(1).map { boundText(it.to) } +
        outward(ranges.last().to, RoundingMode.CEILING)
}

/**
 * Ranges from one bound typed by hand to the next ([texts], lowest first),
 * coloured along [ramp]: null unless each is a number bigger than the one
 * before and they make from two to nine ranges.
 */
fun manualRanges(texts: List<String>, ramp: List<Color>): List<StyleRange>? {
    if (texts.size !in MIN_RANGES + 1..MAX_RANGES + 1) return null
    val bounds = texts.map { t -> t.trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null }
    if (bounds.zipWithNext().any { (a, b) -> b <= a }) return null
    return recolored(bounds.zipWithNext().map { (a, b) -> StyleRange(a, b, Color.Unspecified) }, ramp)
}

/** Ready-made colour ramps: blue to red, green through yellow to red, white to black, and the layer's own colour from light to dark. */
enum class RampPreset { BLUE_RED, GREEN_YELLOW_RED, WHITE_BLACK, SHADES }

/** The colours of [preset], lightest or first to last; SHADES goes from a light to a dark shade of [base]. */
fun presetRamp(preset: RampPreset, base: Color): List<Color> = when (preset) {
    RampPreset.BLUE_RED -> listOf(Color(0xFF2C7BB6), Color(0xFFD7191C))
    RampPreset.GREEN_YELLOW_RED -> listOf(Color(0xFF1A9641), Color(0xFFFFEB3B), Color(0xFFD7191C))
    RampPreset.WHITE_BLACK -> listOf(Color(0xFFF5F5F5), Color(0xFF212121))
    RampPreset.SHADES -> base.copy(alpha = 1f).let { listOf(lerp(it, Color.White, 0.8f), lerp(it, Color.Black, 0.35f)) }
}

/** The ramp saved [ranges] were coloured along: the ready-made one that gives their colours ([base] for its shades), else from their first colour to their last. */
internal fun rampOf(ranges: List<StyleRange>, base: Color): List<Color> {
    if (ranges.isEmpty()) return listOf(RAMP_START, RAMP_END)
    val shown = ranges.map { colorHex(it.color) }
    return RampPreset.entries.map { presetRamp(it, base) }.firstOrNull { ramp -> ranges.size > 2 && recolored(ranges, ramp).map { colorHex(it.color) } == shown }
        ?: listOf(ranges.first().color, ranges.last().color)
}

/**
 * [count] ranges over the numbers of [field] in [features], by [method]: of
 * equal width from the least to the most; with about as many values in each;
 * or at the natural breaks of the values, so that the values in each range lie
 * as close together as they can. Coloured along the ramp from [start] to
 * [end]. Ranges that would have no width are merged; none when the field has
 * no numbers.
 */
fun rangesFor(features: JsonArray, field: String, count: Int, method: BreakMethod, start: Color, end: Color): List<StyleRange> =
    rangesFor(features, field, count, method, listOf(start, end))

/** [count] ranges as [rangesFor] makes them, coloured along [ramp]; MANUAL makes them of equal width, for the user to change. */
fun rangesFor(features: JsonArray, field: String, count: Int, method: BreakMethod, ramp: List<Color>): List<StyleRange> {
    val values = features.mapNotNull { f ->
        (((f as? JsonObject)?.get("properties") as? JsonObject)?.get(field) as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.takeIf { it.isFinite() }
    }.sorted()
    if (values.isEmpty()) return emptyList()
    val least = values.first()
    val most = values.last()
    val breaks = when (method) {
        BreakMethod.NATURAL -> listOf(least) + naturalBreaks(values, count) + most
        BreakMethod.EQUAL, BreakMethod.QUANTILE, BreakMethod.MANUAL -> (0..count).map { i ->
            when {
                i == count -> most
                method == BreakMethod.QUANTILE -> values[i * values.size / count]
                else -> least + (most - least) * i / count
            }
        }
    }.distinct()
    val sides = if (breaks.size < 2) listOf(least to most) else breaks.zipWithNext()
    return recolored(sides.map { (a, b) -> StyleRange(a, b, Color.Unspecified) }, ramp)
}

// Natural breaks look at no more values than this, a bigger field being sampled evenly, so that the dialog stays quick.
private const val MOST_FOR_BREAKS = 500

/**
 * The inner bounds that split [sorted] into at most [count] groups with the
 * least sum of squared distances from each group's mean (Jenks' natural
 * breaks, by Fisher's exact method): each bound is the least value of the
 * group above it.
 */
internal fun naturalBreaks(sorted: List<Double>, count: Int): List<Double> {
    val v = if (sorted.size <= MOST_FOR_BREAKS) sorted else List(MOST_FOR_BREAKS) { sorted[it * (sorted.size - 1) / (MOST_FOR_BREAKS - 1)] }
    val n = v.size
    val k = count.coerceIn(1, n)
    if (k == 1) return emptyList()
    // Sums and sums of squares of the first i values, to price any run of values at once.
    val sum = DoubleArray(n + 1)
    val squares = DoubleArray(n + 1)
    for (i in 0 until n) {
        sum[i + 1] = sum[i] + v[i]
        squares[i + 1] = squares[i] + v[i] * v[i]
    }
    fun cost(from: Int, to: Int): Double {
        val s = sum[to + 1] - sum[from]
        return (squares[to + 1] - squares[from] - s * s / (to - from + 1)).coerceAtLeast(0.0)
    }
    // best[c][j]: the least cost of the first j + 1 values in c + 1 groups; first[c][j]: where its last group starts.
    val best = Array(k) { DoubleArray(n) { Double.POSITIVE_INFINITY } }
    val first = Array(k) { IntArray(n) }
    for (j in 0 until n) best[0][j] = cost(0, j)
    for (c in 1 until k) {
        for (j in c until n) {
            for (i in c..j) {
                val total = best[c - 1][i - 1] + cost(i, j)
                if (total < best[c][j]) {
                    best[c][j] = total
                    first[c][j] = i
                }
            }
        }
    }
    val starts = ArrayList<Int>()
    var j = n - 1
    for (c in k - 1 downTo 1) {
        val i = first[c][j]
        starts += i
        j = i - 1
    }
    return starts.reversed().map { v[it] }
}

/** A range as people read it: 10 – 20. */
@Composable
fun rangeText(range: StyleRange): String = stringResource(R.string.style_range, boundText(range.from), boundText(range.to))

/** A range's bound as people read it: up to six significant digits, no trailing zeros, never in exponent form. */
fun boundText(value: Double): String = BigDecimal(value).round(MathContext(BOUND_DIGITS)).stripTrailingZeros().toPlainString()

// How many significant digits a range's bound is shown with.
private const val BOUND_DIGITS = 6

// The palette in an order that puts unlike colours next to each other, for classes; no white or black.
private val CLASS_COLORS = listOf(5, 0, 9, 14, 2, 7, 12, 16, 3, 10, 1, 13, 6, 18, 4, 11, 15, 8, 17).map { PALETTE[it] }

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
    fun recolor(colors: List<Color>) {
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
    // The symbol as the map will draw it: in the first class's or range's colour when there are some.
    val shown = when (mode) {
        StyleMode.CATEGORIZED -> classes.firstOrNull()?.color
        StyleMode.GRADUATED -> ranges.firstOrNull()?.color
        StyleMode.RULES -> rules.firstOrNull()?.color
        StyleMode.SINGLE -> null
    } ?: color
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
                Preview(shown, size, width, fill, shape, point, area, if (sideBySide) Modifier.weight(1f) else Modifier.height(72.dp))
            }
        },
        confirmButton = {
            TextButton(
                // A categorized style waits for its field's values, so that none is saved without its class; ranges wait for the features.
                enabled = when (mode) {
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
                        // A point's or a line's class can be drawn bigger or smaller than the rest; an area's keeps its outline.
                        val resize: (() -> Unit)? = if (point || !area) {
                            { classes = classes.mapIndexed { j, k -> if (j == i) k.copy(scale = nextScale(k.scale)) else k } }
                        } else {
                            null
                        }
                        ClassRow(c.value, c.color, c.scale, resize) { picking = Pick.Class(i) }
                    }
                    ClassRow(stringResource(R.string.style_other), color) { picking = Pick.Other }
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
                        ColorDot(ramp.first(), 32.dp, Modifier.clickable { picking = Pick.RampStart }.named(stringResource(R.string.style_ramp_first)))
                        Box(
                            Modifier.padding(horizontal = 8.dp).width(64.dp).height(12.dp).clip(CircleShape)
                                .background(Brush.horizontalGradient(ramp)),
                        )
                        ColorDot(ramp.last(), 32.dp, Modifier.clickable { picking = Pick.RampEnd }.named(stringResource(R.string.style_ramp_last)))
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
                                leadingIcon = { Box(Modifier.width(24.dp).height(8.dp).clip(CircleShape).background(Brush.horizontalGradient(colors))) },
                            )
                        }
                    }
                    ranges.forEachIndexed { i, r -> ClassRow(rangeText(r), r.color) { picking = Pick.Range(i) } }
                    ClassRow(stringResource(R.string.style_other), color) { picking = Pick.Other }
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
                            onResize = { rules = rules.mapIndexed { j, k -> if (j == i) k.copy(scale = nextScale(k.scale)) else k } }.takeIf { point || !area },
                            onUp = { rules = rules.toMutableList().apply { add(i - 1, removeAt(i)) } }.takeIf { i > 0 },
                            onRemove = { rules = rules.filterIndexed { j, _ -> j != i } },
                        )
                    }
                    ClassRow(stringResource(R.string.style_other), color) { picking = Pick.Other }
                    TextButton(enabled = rules.size < MAX_RULES, onClick = { ruling = rules.size }) { Text(stringResource(R.string.style_rule_add)) }
                }
                // A colour of the palette keeps the opacity there was.
                StyleMode.SINGLE -> ColorPalette(color, onMore = { picking = Pick.Other }) { color = it.copy(alpha = color.alpha) }
            }
            if (point) {
                Text(stringResource(R.string.style_shape), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (s in PointShape.entries) {
                        FilterChip(
                            selected = shape == s,
                            onClick = { shape = s },
                            label = { Text(stringResource(s.label)) },
                            leadingIcon = { PointSymbol(s, SolidColor(shown)) },
                        )
                    }
                }
                StyleSlider(stringResource(R.string.style_size), size, 2f..16f) { size = it }
            }
            if (attitudes) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.style_attitude), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.style_attitude_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = attitude, onCheckedChange = { attitude = it }, modifier = Modifier.named(stringResource(R.string.style_attitude)))
                }
            }
            if (!point) StyleSlider(stringResource(R.string.style_width), width, 1f..10f) { width = it }
            if (area) StyleSlider(stringResource(R.string.style_fill), fill, 0f..1f, percent = true) { fill = it }
            if (names.isNotEmpty()) {
                // Which field labels the features: the name field until another is chosen, or none.
                val labelled = labelField(LayerStyle(color, label = label), names)
                // "None": no field labels them.
                Spacer(Modifier.height(12.dp))
                PickList(
                    stringResource(R.string.style_label), names, labelled ?: "", required = false,
                    empty = stringResource(R.string.filter_no_fields), none = stringResource(R.string.style_label_none),
                ) { label = it }
                if (labelled != null) {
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
                                c, 32.dp,
                                Modifier
                                    .border(if (c == labelColor) 3.dp else 1.dp, if (c == labelColor) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                                    .clickable { labelColor = c }
                                    .semantics { contentDescription = "$described #${hexCode(c, alpha = false)}"; selected = c == labelColor },
                            )
                        }
                    }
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
        ColorPickerDialog(title = title, selected = current, onDismiss = { picking = null }) { picked ->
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
private fun BoundsDialog(start: List<String>, ramp: List<Color>, onDismiss: () -> Unit, onDone: (List<StyleRange>) -> Unit) {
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

// A value of a categorized style and its colour; a tap chooses another.
@Composable
private fun ClassRow(value: String, color: Color, scale: Float? = null, onResize: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).clickable(onClick = onClick).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ColorDot(color, 24.dp)
        Spacer(Modifier.width(12.dp))
        Text(value, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (onResize != null) {
            val times = scaleText(scale)
            val described = stringResource(R.string.style_class_size, times)
            TextButton(onClick = onResize, modifier = Modifier.semantics { contentDescription = described }) { Text(times) }
        }
    }
}

// A rule of a style: its colour, which a tap changes; what it is called, a tap on which changes the rule; its size, moving
// it before the one above ([onUp], null for the first), and taking it away. A [broken] one says so.
@Composable
private fun RuleRow(rule: StyleRule, broken: Boolean, onColor: () -> Unit, onChange: () -> Unit, onResize: (() -> Unit)?, onUp: (() -> Unit)?, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        val described = stringResource(R.string.style_rule_color)
        ColorDot(rule.color, 32.dp, Modifier.padding(start = 4.dp).clickable(onClick = onColor).semantics { contentDescription = described })
        Column(Modifier.weight(1f).clip(MaterialTheme.shapes.small).clickable(onClick = onChange).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(ruleText(rule), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (broken) Text(stringResource(R.string.style_rule_broken), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (onResize != null) {
            val times = scaleText(rule.scale)
            val size = stringResource(R.string.style_class_size, times)
            TextButton(onClick = onResize, modifier = Modifier.semantics { contentDescription = size }) { Text(times) }
        }
        if (onUp != null) IconButton(onClick = onUp) { Icon(Icons.Rounded.ArrowUpward, stringResource(R.string.move_up)) }
        IconButton(onClick = onRemove) { Icon(Icons.Rounded.Close, stringResource(R.string.style_rule_remove)) }
    }
}

/** A class's size as its row shows it: "×1" for the layer's own, "×1.5" for half as big again. */
fun scaleText(scale: Float?): String {
    val s = scale ?: 1f
    return "×" + if (s == s.roundToInt().toFloat()) s.roundToInt().toString() else String.format(Locale.ROOT, "%.2f", s).trimEnd('0')
}

@Composable
private fun StyleSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, percent: Boolean = false, steps: Int = 0, onChange: (Float) -> Unit) {
    val shown = if (percent) "${(value * 100).roundToInt()}%" else String.format(Locale.ROOT, "%.0f", value)
    Text("$label $shown", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
    Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps, modifier = Modifier.named("$label $shown"))
}

// The symbol as the map draws it: a point, a line, or an area with its outline.
@Composable
private fun Preview(color: Color, size: Float, width: Float, fill: Float, shape: PointShape, point: Boolean, area: Boolean, modifier: Modifier) {
    Canvas(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        val d = density
        when {
            point -> drawPoint(shape, Offset(this.size.width / 2, this.size.height / 2), size * d, POINT_RIM * d, SolidColor(color))
            area -> {
                val path = Path().apply {
                    moveTo(this@Canvas.size.width * 0.25f, this@Canvas.size.height * 0.2f)
                    lineTo(this@Canvas.size.width * 0.75f, this@Canvas.size.height * 0.3f)
                    lineTo(this@Canvas.size.width * 0.65f, this@Canvas.size.height * 0.8f)
                    lineTo(this@Canvas.size.width * 0.3f, this@Canvas.size.height * 0.75f)
                    close()
                }
                drawPath(path, color.copy(alpha = fill))
                drawPath(path, color, style = Stroke(width * d, join = StrokeJoin.Round))
            }
            else -> {
                val path = Path().apply {
                    moveTo(this@Canvas.size.width * 0.15f, this@Canvas.size.height * 0.7f)
                    lineTo(this@Canvas.size.width * 0.4f, this@Canvas.size.height * 0.3f)
                    lineTo(this@Canvas.size.width * 0.6f, this@Canvas.size.height * 0.6f)
                    lineTo(this@Canvas.size.width * 0.85f, this@Canvas.size.height * 0.25f)
                }
                drawPath(path, color, style = Stroke(width * d, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}
