package org.geocrew.core.project

import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

class FieldStatsTest {
    @Test
    fun tinyNumbersKeepTheirDigitsAndALargeOffsetKeepsItsSpread() {
        assertEquals("3.2e-7", Numbers.significant(3.2e-7))
        assertEquals("1234.57", Numbers.significant(1234.5678))
        assertEquals("-0.0001", Numbers.significant(-1e-4))
        assertEquals("2.5", Numbers.significant(2.50))
        assertEquals("1.23457e15", Numbers.significant(1234567890123456.0))
        assertEquals("0", Numbers.significant(-0.0))
        // Three samples of about 3.2e-7: mean (3.1 + 3.2 + 3.3) / 3 × 1e-7.
        val tiny = FieldStats.of(listOf(JsonPrimitive(3.1e-7), JsonPrimitive(3.2e-7), JsonPrimitive(3.3e-7)))
        assertEquals("3.2e-7", Numbers.significant(tiny.mean!!))
        // 1e9 + 1, + 2, + 3: the deviations are -1, 0, 1, so sd = sqrt(2 / 2) = 1 exactly; summing squares would lose it.
        val offset = FieldStats.of(listOf(JsonPrimitive(1e9 + 1), JsonPrimitive(1e9 + 2), JsonPrimitive(1e9 + 3)))
        assertEquals(1.0, offset.sd!!, 1e-9)
        assertEquals(1e9 + 2, offset.median)
    }

    @Test
    fun blanksTextNumbersAndValuesBelowTheLimitAreCountedApart() {
        val values = listOf(
            JsonPrimitive("12.5"), JsonPrimitive("１３"), JsonPrimitive("<0.05"), JsonPrimitive("12D"), JsonPrimitive(""),
            JsonNull, null, JsonPrimitive("12.5"), JsonPrimitive(" 7 "), JsonPrimitive("NaN"),
        )
        val s = FieldStats.of(values)
        assertEquals(10, s.features)
        assertEquals(3, s.empty, "empty text, null and no value")
        // 12.5, 13 (full width), 12.5, 7: four numbers; "<0.05", "12D" and "NaN" are not.
        assertEquals(4, s.numbers)
        assertEquals(3, s.notNumbers)
        assertEquals(7.0, s.min)
        assertEquals(13.0, s.max)
        assertEquals(45.0, s.sum)
        assertEquals(11.25, s.mean)
        assertEquals(12.5, s.median, "between 12.5 and 12.5")
        // Deviations from 11.25: 1.25, 1.75, 1.25, -4.25; squares 1.5625 + 3.0625 + 1.5625 + 18.0625 = 24.25, over 3.
        assertEquals(sqrt(24.25 / 3), s.sd!!, 1e-12)
        assertEquals(6, s.distinct, "12.5, １３, <0.05, 12D, \" 7 \" as written, NaN")
        assertEquals("12.5" to 2, s.common.first())
        assertEquals(5, s.common.size)
    }

    @Test
    fun aNumberFieldsThreeAndThreePointZeroAreOneValueAndNothingGivesNoNumbers() {
        val s = FieldStats.of(listOf(JsonPrimitive(3), JsonPrimitive(3.0), JsonPrimitive(-2)))
        assertEquals(2, s.distinct)
        assertEquals(listOf("3" to 2, "-2" to 1), s.common)
        assertEquals(-2.0, s.min)
        val none = FieldStats.of(listOf(JsonNull, JsonPrimitive("砂岩")))
        assertNull(none.mean)
        assertNull(none.sd)
        assertNull(none.median)
        assertEquals(1, none.notNumbers)
        val one = FieldStats.of(listOf(JsonPrimitive(5)))
        assertNull(one.sd, "one number has no spread")
        assertEquals(5.0, one.median)
        assertEquals(0, FieldStats.of(emptyList()).features)
    }
}
