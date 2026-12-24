package org.geocrew.core.style

import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.geocrew.core.files.NaturalOrder

/** The most values a categorized style lists; features with others keep the layer's colour. */
const val MAX_CLASSES = 100

/** The most rules a style has. */
const val MAX_RULES = 50

/** The colour a new rule begins with: the first of the palette that no rule of [rules] has, nor the rest ([other]). */
fun nextRuleColor(rules: List<StyleRule>, other: StyleColor): StyleColor {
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

// The palette in an order that puts unlike colours next to each other, for classes; no white or black.
private val CLASS_COLORS = listOf(5, 0, 9, 14, 2, 7, 12, 16, 3, 10, 1, 13, 6, 18, 4, 11, 15, 8, 17).map { PALETTE[it] }

/** A class's size as its row shows it: "×1" for the layer's own, "×1.5" for half as big again. */
fun scaleText(scale: Float?): String {
    val s = scale ?: 1f
    return "×" + if (s == s.roundToInt().toFloat()) s.roundToInt().toString() else String.format(Locale.ROOT, "%.2f", s).trimEnd('0')
}
