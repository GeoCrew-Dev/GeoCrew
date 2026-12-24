package org.geocrew.core.style

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// How many ranges a graduated style makes: at least, at most, and to begin with; and its ramp to begin with.
const val MIN_RANGES = 2
const val MAX_RANGES = 9
const val DEFAULT_RANGES = 5
private val RAMP_START = StyleColor(0xFFFFF59D)
private val RAMP_END = StyleColor(0xFFC62828)

/** The range of [ranges] that [value] falls in, by its place; null for none. */
fun rangeOf(ranges: List<StyleRange>, value: Double): Int? = ranges.indices.firstOrNull { i ->
    val r = ranges[i]
    value >= r.from && (value < r.to || (i == ranges.lastIndex && value <= r.to))
}

/** How the bounds of a number field's ranges are chosen: worked out from the values, or typed by hand (MANUAL). */
enum class BreakMethod { EQUAL, QUANTILE, NATURAL, MANUAL }

/** The colour at [t] (0 to 1) along [ramp], its colours spread evenly from one end to the other. */
fun rampColor(ramp: List<StyleColor>, t: Float): StyleColor {
    if (ramp.size == 1) return ramp.single()
    val x = t.coerceIn(0f, 1f) * (ramp.size - 1)
    val i = x.toInt().coerceAtMost(ramp.size - 2)
    return lerp(ramp[i], ramp[i + 1], x - i)
}

/** [ranges] coloured along [ramp] again, from its first colour to its last; their bounds kept. */
fun recolored(ranges: List<StyleRange>, ramp: List<StyleColor>): List<StyleRange> =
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
fun manualRanges(texts: List<String>, ramp: List<StyleColor>): List<StyleRange>? {
    if (texts.size !in MIN_RANGES + 1..MAX_RANGES + 1) return null
    val bounds = texts.map { t -> t.trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null }
    if (bounds.zipWithNext().any { (a, b) -> b <= a }) return null
    return recolored(bounds.zipWithNext().map { (a, b) -> StyleRange(a, b, StyleColor.Unspecified) }, ramp)
}

/** Ready-made colour ramps: blue to red, green through yellow to red, white to black, and the layer's own colour from light to dark. */
enum class RampPreset { BLUE_RED, GREEN_YELLOW_RED, WHITE_BLACK, SHADES }

/** The colours of [preset], lightest or first to last; SHADES goes from a light to a dark shade of [base]. */
fun presetRamp(preset: RampPreset, base: StyleColor): List<StyleColor> = when (preset) {
    RampPreset.BLUE_RED -> listOf(StyleColor(0xFF2C7BB6), StyleColor(0xFFD7191C))
    RampPreset.GREEN_YELLOW_RED -> listOf(StyleColor(0xFF1A9641), StyleColor(0xFFFFEB3B), StyleColor(0xFFD7191C))
    RampPreset.WHITE_BLACK -> listOf(StyleColor(0xFFF5F5F5), StyleColor(0xFF212121))
    RampPreset.SHADES -> base.copy(alpha = 1f).let { listOf(lerp(it, StyleColor.White, 0.8f), lerp(it, StyleColor.Black, 0.35f)) }
}

/** The ramp saved [ranges] were coloured along: the ready-made one that gives their colours ([base] for its shades), else from their first colour to their last. */
fun rampOf(ranges: List<StyleRange>, base: StyleColor): List<StyleColor> {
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
fun rangesFor(features: JsonArray, field: String, count: Int, method: BreakMethod, start: StyleColor, end: StyleColor): List<StyleRange> =
    rangesFor(features, field, count, method, listOf(start, end))

/** [count] ranges as [rangesFor] makes them, coloured along [ramp]; MANUAL makes them of equal width, for the user to change. */
fun rangesFor(features: JsonArray, field: String, count: Int, method: BreakMethod, ramp: List<StyleColor>): List<StyleRange> {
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
    return recolored(sides.map { (a, b) -> StyleRange(a, b, StyleColor.Unspecified) }, ramp)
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

/** A range's bound as people read it: up to six significant digits, no trailing zeros, never in exponent form. */
fun boundText(value: Double): String = BigDecimal(value).round(MathContext(BOUND_DIGITS)).stripTrailingZeros().toPlainString()

// How many significant digits a range's bound is shown with.
private const val BOUND_DIGITS = 6
