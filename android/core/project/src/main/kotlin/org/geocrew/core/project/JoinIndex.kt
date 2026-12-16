package org.geocrew.core.project

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * The values of a field of one layer, for finding the first feature whose
 * value matches one of another layer's, as a join by field does. Two values
 * match when both are text and the same once trimmed, or when either is a
 * number (not text) and the other reads as the same number ([Numbers.double],
 * so 12D does not), so 1 matches "1" and " 1.0 " but text "001" does not
 * match text "1". Empty text, nothing and anything else match nothing.
 */
class JoinIndex(values: List<JsonElement?>) {
    private val texts = HashMap<String, Int>()
    private val textNumbers = HashMap<Double, Int>()
    private val numbers = HashMap<Double, Int>()

    init {
        values.forEachIndexed { i, v ->
            val p = v as? JsonPrimitive ?: return@forEachIndexed
            if (p.isString) {
                p.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { text ->
                    texts.putIfAbsent(text, i)
                    Numbers.double(text)?.let { textNumbers.putIfAbsent(it + 0.0, i) }
                }
            } else {
                // + 0.0 makes -0.0 the same key as 0.0.
                p.doubleOrNull?.takeIf { it.isFinite() }?.let { numbers.putIfAbsent(it + 0.0, i) }
            }
        }
    }

    /** Where in the values the first that matches [value] is; null for none. */
    fun first(value: JsonElement?): Int? {
        val p = value as? JsonPrimitive ?: return null
        if (p.isString) {
            val text = p.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val number = Numbers.double(text)?.let { it + 0.0 }
            return listOfNotNull(texts[text], number?.let { numbers[it] }).minOrNull()
        }
        val number = p.doubleOrNull?.takeIf { it.isFinite() }?.let { it + 0.0 } ?: return null
        return listOfNotNull(numbers[number], textNumbers[number]).minOrNull()
    }
}
