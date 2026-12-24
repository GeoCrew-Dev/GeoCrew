package org.geocrew.core.style

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.put

/**
 * How a line, or an area's edge, runs: unbroken, or in [pattern] of strokes
 * and gaps in turn, as times the line's width, so that a wider line has
 * longer strokes. [key] names it in a style.
 */
enum class LineKind(val key: String, val pattern: List<Float>) {
    SOLID("solid", emptyList()),
    DASH("dash", listOf(4f, 2f)),
    DOT("dot", listOf(1f, 1.5f)),
    DASH_DOT("dash_dot", listOf(5f, 2f, 1f, 2f)),
    ;

    companion object {
        /** The kind a style names [key]; null for none, or for one this app does not know. */
        fun of(key: String?): LineKind? = entries.firstOrNull { it.key == key }
    }
}

/**
 * What a class, a range or a rule draws its features in besides its colour,
 * where it is not as its layer: a point's [size] and [shape], a line's
 * [width] and [line], and the [stroke] round a point or an area, the
 * [pattern] an area is filled with (a rock's, by its id) and the [mark]s
 * along a line, on its left with [markLeft]. Null is as the layer; [NONE] is
 * no pattern or no marks where the layer has some. Sizes are in dp and win
 * over a class's older scale.
 */
data class Look(
    val size: Float? = null, val width: Float? = null, val shape: PointShape? = null, val line: LineKind? = null, val stroke: StyleColor? = null,
    val pattern: String? = null, val mark: String? = null, val markLeft: Boolean? = null,
) {
    /** This look's members, put with its class's in a style. */
    internal fun put(into: JsonObjectBuilder) {
        size?.let { into.put("size", it.exact()) }
        width?.let { into.put("width", it.exact()) }
        shape?.let { into.put("shape", it.key) }
        line?.let { into.put("line", it.key) }
        stroke?.let { into.put("stroke", colorHex(it)) }
        pattern?.let { into.put("pattern", it) }
        mark?.let { into.put("mark", it) }
        markLeft?.let { into.put("mark_left", it) }
    }

    companion object {
        /** As the layer in everything. */
        val PLAIN = Look()

        /** The pattern or the marks of a class that has none though its layer does. */
        const val NONE = "none"

        /** The sizes and widths a style takes, in dp. */
        val SIZES = 1f..30f
        val WIDTHS = 0.5f..20f

        internal fun of(o: JsonObject?): Look {
            fun text(key: String) = (o?.get(key) as? JsonPrimitive)?.contentOrNull
            fun number(key: String, range: ClosedFloatingPointRange<Float>) = (o?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.floatOrNull?.takeIf { it in range }
            return Look(
                number("size", SIZES), number("width", WIDTHS),
                PointShape.entries.firstOrNull { it.key == text("shape") }, LineKind.of(text("line")), text("stroke")?.let(::colorOf),
                patternOf(text("pattern")), text("mark")?.takeIf { it == NONE || LineMark.of(it) != null }, (o?.get("mark_left") as? JsonPrimitive)?.booleanOrNull,
            )
        }
    }
}

// As it is read: 7.3 rather than 7.300000190734863.
internal fun Float.exact(): Double = toString().toDouble()

/** What one feature is drawn in, its class, range or rule and its layer put together. [stroke] is null for the usual one: white round a point, the area's own colour round an area. */
data class Drawn(
    val color: StyleColor, val size: Float, val width: Float, val shape: PointShape, val line: LineKind, val stroke: StyleColor?,
    /** The id of the pattern an area is filled with; null for none. */
    val pattern: String? = null,
    /** What stands along a line, on its left with [markLeft]; null for nothing. */
    val mark: LineMark? = null,
    val markLeft: Boolean = false,
)

/**
 * The pattern an area is filled with, as a style names it: the id of one of
 * the rocks' (core:geology's RockPatterns), or of one a newer version has. Whoever
 * draws leaves out one it does not know. Null for none, or for what is no id.
 */
fun patternOf(text: String?): String? = text?.takeIf(PATTERN::matches)

private val PATTERN = Regex("[a-z][a-z0-9-]{0,39}")
