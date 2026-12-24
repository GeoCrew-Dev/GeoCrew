package org.geocrew.core.project

import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.ValueRange
import org.junit.Test

class FittingTest {
    private fun of(type: FieldType, value: Any?, range: ValueRange? = null, options: List<String>? = null) =
        Fitting.of(Field("字段", type, range, options), value).let { it.why ?: it.value.toString() }

    @Test
    fun aValueGoesInAsItIsOrNotAtAll() {
        assertEquals(listOf("30", "2.5", "36500123.456", "0.0005", "\"灰岩\"", "empty"), listOf(of(FieldType.STRING, 30.0).trim('"'), of(FieldType.STRING, 2.5).trim('"'), of(FieldType.STRING, 36500123.456).trim('"'), of(FieldType.STRING, 0.0005).trim('"'), of(FieldType.STRING, "灰岩"), of(FieldType.STRING, "")))
        assertEquals(listOf("2.5", "3.0", "12.5", "not_number", "not_number", "empty", "empty"), listOf(2.5, 3L, "１２．５", "<0.05", "12D", null, " ").map { of(FieldType.REAL, it) })
        assertEquals(listOf("3", "3", "not_whole", "not_whole", "not_number"), listOf(3L, 3.0, 2.5, 3_000_000_000L, "陡").map { of(FieldType.INTEGER, it) })
        assertEquals("3000000000", of(FieldType.INTEGER64, 3_000_000_000L))
        assertEquals(listOf("true", "false", "not_yes_no", "not_yes_no"), listOf(1L, 0.0, 2L, "是").map { of(FieldType.BOOLEAN, it) })
        assertEquals(listOf("\"2026-12-24\"", "\"2026-12-24\"", "not_date", "not_date", "not_date"), listOf("2026-12-24", "2026-12-24T03:00:00Z", "2026-02-30", "昨天", 20261224L).map { of(FieldType.DATE, it) })
        assertEquals(listOf("\"2026-12-24T03:00:00Z\"", "\"2026-12-24T00:00:00\"", "not_date"), listOf("2026-12-24T03:00:00Z", "2026-12-24", "2026-12-24T3").map { of(FieldType.DATETIME, it) })
    }

    /** Dates as Excel and people write them: the same days. */
    @Test
    fun aDateWrittenOtherwiseIsOneToo() {
        assertEquals(List(5) { "\"2026-01-05\"" }, listOf("2026/1/5", "2026-1-5", "2026.01.5", " 2026年1月5日", "2026/1/5 8:30").map { of(FieldType.DATE, it) })
        assertEquals(listOf("\"2026-01-05T08:30:00\"", "\"2026-01-05T00:00:00\"", "not_date", "not_date"), listOf("2026/1/5 8:30", "2026年1月5日", "2026/13/5", "26/1/5").map { of(FieldType.DATETIME, it) })
    }

    @Test
    fun whatTheFieldHasAlreadyIsNotWritten() {
        fun why(now: JsonPrimitive?, value: JsonPrimitive) = Fitting.unless(now, Fitting(value)).why
        assertEquals(listOf("same", "same", "same"), listOf(why(JsonPrimitive(5), JsonPrimitive(5.0)), why(JsonPrimitive("灰岩"), JsonPrimitive("灰岩")), why(JsonPrimitive(true), JsonPrimitive(true))))
        assertEquals(listOf(null, null, null, null), listOf(why(null, JsonPrimitive(5)), why(JsonNull, JsonPrimitive(5)), why(JsonPrimitive(9007199254740993), JsonPrimitive(9007199254740992)), why(JsonPrimitive("5.0"), JsonPrimitive("5"))))
        assertEquals("empty", Fitting.unless(JsonPrimitive(5), Fitting(null, Fitting.EMPTY)).why)
    }

    @Test
    fun aFieldsRangeAndChoicesHold() {
        val dip = ValueRange(0.0, 90.0)
        assertEquals(listOf("90.0", "out_of_range", "out_of_range"), listOf(90L, 95L, -0.1).map { of(FieldType.REAL, it, range = dip) })
        assertEquals(listOf("\"灰岩\"", "not_option"), listOf("灰岩", "灰 岩").map { of(FieldType.STRING, it, options = listOf("灰岩", "页岩")) })
    }
}
