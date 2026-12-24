package org.geocrew.core.style

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.project.Filters

/** One value of a categorized style's field, the colour it is drawn in, and what else it does not share with its layer. */
data class StyleClass(val value: String, val color: StyleColor, val scale: Float? = null, val look: Look = Look.PLAIN)

/** One range of a graduated style's field, from [from] up to [to] (the last range takes [to] too), its colour and its own [look]. */
data class StyleRange(val from: Double, val to: Double, val color: StyleColor, val look: Look = Look.PLAIN)

/**
 * One rule of a style by rules: features that meet [where] (an SQLite
 * expression, as a filter is) are drawn in [color], [scale] times the layer's
 * size or width, or by their own [look]; [name] is what the legend calls it, null for the condition itself.
 */
data class StyleRule(val where: String, val color: StyleColor, val scale: Float? = null, val name: String? = null, val look: Look = Look.PLAIN)

/** Whether a rule by [where] cannot be used on a layer with [fields]: a field it names has gone. */
fun ruleBroken(where: String, fields: List<String>): Boolean =
    Filters.quotedNames(where).any { name -> !name.equals("fid", ignoreCase = true) && fields.none { it.equals(name, ignoreCase = true) } }

/** The rule of its layer's style that [feature] is drawn by, as layer.features says; null for none. */
fun ruleOf(feature: JsonObject?): Int? = (feature?.get(RULE) as? JsonPrimitive)?.intOrNull

/** The member of a feature [ruleOf] reads. */
const val RULE = "rule"

/** What a label by an expression ([LayerStyle.labelExpr]) says of [feature], as layer.features gives it; null for nothing. */
fun labelOf(feature: JsonObject?): String? = (feature?.get(LABEL_TEXT) as? JsonPrimitive)?.contentOrNull

/** The member of a feature [labelOf] reads. */
const val LABEL_TEXT = "label"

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
    val color: StyleColor,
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
    val labelColor: StyleColor = DEFAULT_LABEL_COLOR,
    /** The map zoom from which the labels show: 0 for always. */
    val labelZoom: Int = 0,
    /** The shape its points are drawn in. */
    val shape: PointShape = PointShape.CIRCLE,
    /** The rules of a style by rules, the first that a feature meets first; null for a style of another kind. */
    val rules: List<StyleRule>? = null,
    /** The map zoom from which the layer is drawn at all: 0 for always. */
    val zoom: Int = 0,
    /** How its lines and its areas' edges run. */
    val line: LineKind = LineKind.SOLID,
    /** The colour round its points and areas; null for the usual one, white round a point and its own round an area. */
    val stroke: StyleColor? = null,
    /** An expression whose value labels each feature, in place of the field [label] names; the project works it out ([labelOf]). */
    val labelExpr: String? = null,
    /** The colour round its labels' letters; null for black round a light one and white round a dark one. */
    val labelHalo: StyleColor? = null,
    /** How far its labels are moved from their place, in dp to the right and down. */
    val labelOffset: Pair<Float, Float> = NO_OFFSET,
    /** The id of the pattern its areas are filled with, over their colour: a rock's; null for none. */
    val pattern: String? = null,
    /** What stands along its lines, on their left with [markLeft]; null for nothing. */
    val mark: LineMark? = null,
    val markLeft: Boolean = false,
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

    private val byValue: Map<String, StyleClass> by lazy { classes.associateBy { it.value } }

    // The colour, the size times the layer's, and the look of its own that a feature with [properties], by rule [rule], is drawn in; null for the layer's.
    private fun partFor(properties: JsonObject?, rule: Int?): Triple<StyleColor, Float?, Look>? {
        if (rules != null) return rule?.let(rules::getOrNull)?.let { Triple(it.color, it.scale, it.look) }
        val field = field ?: return null
        val value = (properties?.get(field) as? JsonPrimitive)?.contentOrNull ?: return null
        val ranges = ranges ?: return byValue[value]?.let { Triple(it.color, it.scale, it.look) }
        return rangeOf(ranges, value.toDoubleOrNull() ?: return null)?.let { ranges[it] }?.let { Triple(it.color, null, it.look) }
    }

    private fun drawn(part: Triple<StyleColor, Float?, Look>?): Drawn {
        val (own, scale, look) = part ?: return Drawn(color, size, width, shape, line, stroke, pattern, mark, markLeft)
        val times = scale ?: 1f
        return Drawn(own, look.size ?: (size * times), look.width ?: (width * times), look.shape ?: shape, look.line ?: line, look.stroke ?: stroke,
            if (look.pattern == Look.NONE) null else look.pattern ?: pattern, if (look.mark == Look.NONE) null else LineMark.of(look.mark) ?: mark, look.markLeft ?: markLeft)
    }

    /** What a class, a range or a rule in [color], [scale] times its layer's size, with [look] of its own, is drawn in. */
    fun drawnAs(color: StyleColor, scale: Float?, look: Look): Drawn = drawn(Triple(color, scale, look))

    /** What a feature with [properties], by rule [rule] ([ruleOf]), is drawn in: its class, range or rule says where it has something of its own, its layer the rest. */
    fun drawnFor(properties: JsonObject?, rule: Int? = null): Drawn = drawn(partFor(properties, rule))

    /** A point's size for a feature with [properties], by rule [rule] ([ruleOf]): its class's or rule's own where it has one. */
    fun sizeFor(properties: JsonObject?, rule: Int? = null): Float = drawnFor(properties, rule).size

    /** A line's width for a feature with [properties], by rule [rule] ([ruleOf]): its class's or rule's own where it has one. */
    fun widthFor(properties: JsonObject?, rule: Int? = null): Float = drawnFor(properties, rule).width

    /** The colour a feature with [properties], by rule [rule] ([ruleOf]), is drawn in, as MapLibre takes it (see [mapColor]). */
    fun mapColorFor(properties: JsonObject?, rule: Int? = null): String = mapColor(colorFor(properties, rule))

    /** The colour a feature with [properties], by rule [rule] ([ruleOf]), is drawn in. */
    fun colorFor(properties: JsonObject?, rule: Int? = null): StyleColor = drawnFor(properties, rule).color

    /** Everything a feature may be drawn in: the layer's own first, then what its classes, ranges or rules make of it, in their order. */
    fun looks(): List<Drawn> = listOf(drawn(null)) + when (mode) {
        StyleMode.SINGLE -> emptyList()
        StyleMode.CATEGORIZED -> classes.map { drawn(Triple(it.color, it.scale, it.look)) }
        StyleMode.GRADUATED -> ranges.orEmpty().map { drawn(Triple(it.color, null, it.look)) }
        StyleMode.RULES -> rules.orEmpty().map { drawn(Triple(it.color, it.scale, it.look)) }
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
                    for (r in ranges) addJsonObject { put("from", r.from); put("to", r.to); put("color", colorHex(r.color)); r.look.put(this) }
                }
                method?.let { put("method", it.name.lowercase()) }
            } else {
                putJsonArray("classes") {
                    for (c in classes) {
                        addJsonObject {
                            put("value", c.value)
                            put("color", colorHex(c.color))
                            c.scale?.let { put("scale", it.toDouble()) }
                            c.look.put(this)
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
                        r.look.put(this)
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
        if (line != LineKind.SOLID) put("line", line.key)
        stroke?.let { put("stroke", colorHex(it)) }
        pattern?.let { put("pattern", it) }
        mark?.let { put("mark", it.key) }
        if (markLeft) put("mark_left", true)
        labelExpr?.let { put("label_expr", it) }
        labelHalo?.let { put("label_halo", colorHex(it)) }
        if (labelOffset != NO_OFFSET) putJsonArray("label_offset") { add(labelOffset.first.toDouble()); add(labelOffset.second.toDouble()) }
    }

    companion object {
        const val DEFAULT_LABEL_SIZE = 13f
        val DEFAULT_LABEL_COLOR = StyleColor.White
        const val DEFAULT_SIZE = 6f
        const val DEFAULT_WIDTH = 3f
        const val DEFAULT_FILL = 0.25f

        /** Labels where they are put, and how far they can be moved, in dp each way. */
        val NO_OFFSET = 0f to 0f
        const val MOST_OFFSET = 60f
    }
}

/** A layer's style as project.current lists it, with [fallback] for its colour when it has none of its own. */
fun styleOf(layer: JsonObject, fallback: StyleColor): LayerStyle {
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
        StyleClass(value, shown, scale, Look.of(o))
    }
    val ranges = (style?.get("ranges") as? JsonArray)?.mapNotNull { r ->
        val o = r as? JsonObject ?: return@mapNotNull null
        val from = (o["from"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
        val to = (o["to"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
        val shown = (o["color"] as? JsonPrimitive)?.contentOrNull?.let(::colorOf) ?: return@mapNotNull null
        StyleRange(from, to, shown, Look.of(o))
    }
    // One that cannot be read keeps its place, for a feature's rule is a place in the list: it is drawn as the rest.
    val rules = (style?.get("rules") as? JsonArray)?.map { r ->
        val o = r as? JsonObject
        fun text(key: String) = (o?.get(key) as? JsonPrimitive)?.contentOrNull
        val scale = (o?.get("scale") as? JsonPrimitive)?.floatOrNull?.takeIf { it in 0.25f..4f }
        StyleRule(text("where").orEmpty(), text("color")?.let(::colorOf) ?: color ?: fallback, scale, text("name")?.takeIf { it.isNotBlank() }, Look.of(o))
    }?.takeIf { it.isNotEmpty() && field == null }
    val offset = (style?.get("label_offset") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.floatOrNull?.coerceIn(-LayerStyle.MOST_OFFSET, LayerStyle.MOST_OFFSET) }
        ?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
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
        LineKind.of((style?.get("line") as? JsonPrimitive)?.contentOrNull) ?: LineKind.SOLID,
        (style?.get("stroke") as? JsonPrimitive)?.contentOrNull?.let(::colorOf),
        (style?.get("label_expr") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() },
        (style?.get("label_halo") as? JsonPrimitive)?.contentOrNull?.let(::colorOf),
        offset ?: LayerStyle.NO_OFFSET,
        (style?.get("pattern") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != Look.NONE },
        LineMark.of((style?.get("mark") as? JsonPrimitive)?.contentOrNull),
        (style?.get("mark_left") as? JsonPrimitive)?.booleanOrNull == true,
    )
}
