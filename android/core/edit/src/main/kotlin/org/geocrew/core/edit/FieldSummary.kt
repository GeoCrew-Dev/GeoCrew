package org.geocrew.core.edit

import kotlin.math.sqrt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The numbers among a field's values: the smallest and largest, their sum,
 * mean and median, and the sample standard deviation (null for fewer than two).
 */
data class NumberSummary(
    val count: Int,
    val min: Double,
    val max: Double,
    val sum: Double,
    val mean: Double,
    val median: Double,
    val sd: Double?,
)

/**
 * A field's values over a layer, as a statistics tool shows them: how many
 * features there are and how many have no value, the numbers (for a number
 * field), how many different values there are and the most common of them,
 * each with how many features have it.
 */
data class FieldSummary(
    val features: Int,
    val empty: Int,
    val numbers: NumberSummary?,
    val distinct: Int,
    val common: List<Pair<String, Int>>,
) {
    /** As JSON, for an action's output. */
    fun toJson(): JsonObject = buildJsonObject {
        put("features", features)
        put("empty", empty)
        numbers?.let { n ->
            putJsonObject("numbers") {
                put("count", n.count)
                put("min", n.min)
                put("max", n.max)
                put("sum", n.sum)
                put("mean", n.mean)
                put("median", n.median)
                put("sd", n.sd)
            }
        }
        put("distinct", distinct)
        putJsonArray("common") {
            for ((value, count) in common) {
                addJsonObject {
                    put("value", value)
                    put("count", count)
                }
            }
        }
    }

    companion object {
        /** How many of the most common values a summary lists. */
        const val COMMON = 10

        /**
         * Sums up [values] (one per feature; null, JSON null or "" for no
         * value) of a field of [type]. Numbers are summed up only for the
         * number types; a value there that is not a number counts among the
         * values but not the numbers. Ties among the common values go by
         * first seen.
         */
        fun of(values: List<JsonElement?>, type: FieldType): FieldSummary {
            val texts = values.map { v ->
                when {
                    v == null || v is JsonNull -> null
                    v is JsonPrimitive -> v.content.takeIf { it.isNotEmpty() }
                    else -> v.toString()
                }
            }
            val counts = LinkedHashMap<String, Int>()
            for (t in texts) if (t != null) counts[t] = (counts[t] ?: 0) + 1
            val common = counts.entries.sortedByDescending { it.value }.take(COMMON).map { it.key to it.value }
            val numeric = type == FieldType.INTEGER || type == FieldType.INTEGER64 || type == FieldType.REAL
            val numbers = if (numeric) {
                values.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.doubleOrNull?.takeIf(Double::isFinite) }
                    .takeIf { it.isNotEmpty() }
                    ?.let(::summed)
            } else {
                null
            }
            return FieldSummary(values.size, texts.count { it == null }, numbers, counts.size, common)
        }

        private fun summed(numbers: List<Double>): NumberSummary {
            val sorted = numbers.sorted()
            val n = sorted.size
            val sum = sorted.sum()
            val mean = sum / n
            val median = if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
            val sd = if (n < 2) null else sqrt(sorted.sumOf { (it - mean) * (it - mean) } / (n - 1))
            return NumberSummary(n, sorted.first(), sorted.last(), sum, mean, median, sd)
        }
    }
}
