package org.geocrew.core.style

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
import org.geocrew.core.project.Filters

/** One value of a categorized style's field and the colour it is drawn in. */
data class StyleClass(val value: String, val color: StyleColor, val scale: Float? = null)

/** The sizes a class can take, as times the layer's own size or width: null for the layer's. */
val CLASS_SCALES: List<Float?> = listOf(null, 0.6f, 1.5f, 2f)

/** The class size after [scale] in [CLASS_SCALES], round to the first; one not listed goes back to the first too. */
fun nextScale(scale: Float?): Float? = CLASS_SCALES[(CLASS_SCALES.indexOf(scale) + 1) % CLASS_SCALES.size]

/** One range of a graduated style's field, from [from] up to [to] (the last range takes [to] too), and its colour. */
data class StyleRange(val from: Double, val to: Double, val color: StyleColor)

/**
 * One rule of a style by rules: features that meet [where] (an SQLite
 * expression, as a filter is) are drawn in [color], [scale] times the layer's
 * size or width; [name] is what the legend calls it, null for the condition itself.
 */
data class StyleRule(val where: String, val color: StyleColor, val scale: Float? = null, val name: String? = null)

/** Whether a rule by [where] cannot be used on a layer with [fields]: a field it names has gone. */
fun ruleBroken(where: String, fields: List<String>): Boolean =
    Filters.quotedNames(where).any { name -> !name.equals("fid", ignoreCase = true) && fields.none { it.equals(name, ignoreCase = true) } }

/** The rule of its layer's style that [feature] is drawn by, as layer.features says; null for none. */
fun ruleOf(feature: JsonObject?): Int? = (feature?.get(RULE) as? JsonPrimitive)?.intOrNull

/** The member of a feature [ruleOf] reads. */
const val RULE = "rule"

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
    fun colorFor(properties: JsonObject?, rule: Int? = null): StyleColor {
        if (rules != null) return rule?.let(rules::getOrNull)?.color ?: color
        val field = field ?: return color
        val value = (properties?.get(field) as? JsonPrimitive)?.contentOrNull ?: return color
        val ranges = ranges ?: return classes.firstOrNull { it.value == value }?.color ?: color
        return rangeOf(ranges, value.toDoubleOrNull() ?: return color)?.let { ranges[it].color } ?: color
    }

    /** Every colour (ARGB) and size a point may be drawn in: the layer's own, and those of its classes, ranges or rules. */
    fun pointLooks(): Set<Pair<Int, Float>> {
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
        val DEFAULT_LABEL_COLOR = StyleColor.White
        const val DEFAULT_SIZE = 6f
        const val DEFAULT_WIDTH = 3f
        const val DEFAULT_FILL = 0.25f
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
