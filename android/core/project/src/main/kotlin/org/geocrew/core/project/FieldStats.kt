package org.geocrew.core.project

import kotlin.math.sqrt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the values of one field of a layer come to: how many features, how
 * many with no value, the numbers among the values (a number field's, or
 * text that is a plain number, [Numbers.double]: "<0.05" and "12D" are not)
 * with their least, greatest, sum, mean, median and sample standard
 * deviation, how many different values there are and the [COMMON] most
 * common, each with its count (ties in the order they first come).
 */
data class FieldStats(
    val features: Int,
    val empty: Int,
    val numbers: Int,
    val notNumbers: Int,
    val min: Double?,
    val max: Double?,
    val sum: Double?,
    val mean: Double?,
    val median: Double?,
    val sd: Double?,
    val distinct: Int,
    val common: List<Pair<String, Int>>,
) {
    companion object {
        /** How many of the most common values are given. */
        const val COMMON = 5

        /** The stats of [values], one a feature: null, JSON null or empty text is no value; the [top] most common values. */
        fun of(values: List<JsonElement?>, top: Int = COMMON): FieldStats {
            val texts = values.map { v -> (v as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.takeIf { it.isNotBlank() } }
            val given = texts.filterNotNull()
            val numbers = values.zip(texts).mapNotNull { (v, t) ->
                t ?: return@mapNotNull null
                if (v is JsonPrimitive && !v.isString) t.toDoubleOrNull()?.takeIf { it.isFinite() } else Numbers.double(t)
            }
            val n = numbers.size
            // Two passes: the mean first, then the spread about it, so a large offset (1e9 + 1, 1e9 + 2 ...) loses no digits.
            val mean = if (n == 0) null else numbers.sumOf { it } / n
            val sd = if (n < 2 || mean == null) null else sqrt(numbers.sumOf { (it - mean) * (it - mean) } / (n - 1))
            val sorted = numbers.sorted()
            val median = when {
                n == 0 -> null
                n % 2 == 1 -> sorted[n / 2]
                else -> (sorted[n / 2 - 1] + sorted[n / 2]) / 2
            }
            // As written for text; a number field's 3 and 3.0 are one value.
            val keys = values.zip(texts).mapNotNull { (v, t) ->
                t ?: return@mapNotNull null
                if (v is JsonPrimitive && !v.isString) t.toDoubleOrNull()?.let { Numbers.significant(it, 15) } ?: t else t
            }
            val counts = LinkedHashMap<String, Int>()
            for (k in keys) counts[k] = (counts[k] ?: 0) + 1
            val common = counts.entries.sortedByDescending { it.value }.take(top).map { it.key to it.value }
            return FieldStats(
                features = values.size, empty = values.size - given.size, numbers = n, notNumbers = given.size - n,
                min = sorted.firstOrNull(), max = sorted.lastOrNull(), sum = if (n == 0) null else numbers.sumOf { it },
                mean = mean, median = median, sd = sd, distinct = counts.size, common = common,
            )
        }
    }
}
