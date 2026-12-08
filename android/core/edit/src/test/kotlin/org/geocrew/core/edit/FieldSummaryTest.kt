package org.geocrew.core.edit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class FieldSummaryTest {
    @Test
    fun aNumberFieldIsSummedUp() {
        val values = listOf(JsonPrimitive(2), JsonPrimitive(4), JsonNull, JsonPrimitive(4), JsonPrimitive(5), null, JsonPrimitive(5.5), JsonPrimitive(9))
        val s = FieldSummary.of(values, FieldType.REAL)
        assertEquals(8, s.features)
        assertEquals(2, s.empty)
        val n = checkNotNull(s.numbers)
        assertEquals(6, n.count)
        assertEquals(2.0, n.min)
        assertEquals(9.0, n.max)
        assertEquals(29.5, n.sum)
        assertEquals(29.5 / 6, n.mean, 1e-12)
        assertEquals(4.5, n.median, "between the middle two")
        // Sample standard deviation: squares about the mean over n - 1.
        val mean = 29.5 / 6
        val expected = kotlin.math.sqrt(listOf(2.0, 4.0, 4.0, 5.0, 5.5, 9.0).sumOf { (it - mean) * (it - mean) } / 5)
        assertEquals(expected, checkNotNull(n.sd), 1e-12)
        assertEquals("4" to 2, s.common.first(), "the most common value first")
        assertEquals(5, s.distinct)
    }

    @Test
    fun oneNumberHasNoSpreadAndATextFieldNoNumbers() {
        val one = checkNotNull(FieldSummary.of(listOf(JsonPrimitive(7)), FieldType.INTEGER).numbers)
        assertEquals(7.0, one.median)
        assertNull(one.sd)

        // A text field of numbers is still text; "" is no value.
        val text = FieldSummary.of(listOf(JsonPrimitive("12"), JsonPrimitive(""), JsonPrimitive("砂岩"), JsonPrimitive("砂岩")), FieldType.STRING)
        assertNull(text.numbers)
        assertEquals(1, text.empty)
        assertEquals(listOf("砂岩" to 2, "12" to 1), text.common)

        // A number field with no numbers in it has nothing to sum up.
        assertNull(FieldSummary.of(listOf(JsonNull, JsonPrimitive("x")), FieldType.REAL).numbers)
    }

    @Test
    fun theMostCommonValuesAreListedUpToTen() {
        val values = (1..15).flatMap { v -> List(v) { JsonPrimitive("v$v") } }
        val s = FieldSummary.of(values, FieldType.STRING)
        assertEquals(15, s.distinct)
        assertEquals(FieldSummary.COMMON, s.common.size)
        assertEquals("v15" to 15, s.common.first())
        assertEquals("v6" to 6, s.common.last())

        val json = s.toJson()
        assertEquals(15, json["distinct"]?.jsonPrimitive?.int)
        assertEquals("v15", json["common"]!!.jsonArray[0].jsonObject["value"]?.jsonPrimitive?.content)
        val numbers = FieldSummary.of(listOf(JsonPrimitive(1), JsonPrimitive(3)), FieldType.INTEGER).toJson()["numbers"]!!.jsonObject
        assertEquals(2.0, numbers["mean"]?.jsonPrimitive?.double)
    }
}
