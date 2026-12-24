package org.geocrew.core.project

import kotlin.test.assertEquals
import org.geocrew.core.edit.FieldType
import org.junit.Test

class ColumnsTest {
    private fun type(vararg values: String) = Columns.typeOf(values.toList())

    @Test
    fun aColumnOfNumbersIsOne() {
        assertEquals(FieldType.INTEGER, type("30", "-5", "0", " 45\n", ""))
        assertEquals(FieldType.INTEGER64, type("30", "3000000000"))
        assertEquals(FieldType.REAL, type("30", "12.5", "-0.0001"))
        assertEquals(FieldType.REAL, type("1234.56789012345678"), "as Google Earth writes a height")
        assertEquals(FieldType.REAL, type("1.5E-4", "0.0"))
        assertEquals(FieldType.REAL, type("5.0", "3.75", "12"), "as a program writes them")
        assertEquals(FieldType.REAL, type("12.50", "3.25", "0"), "as a laboratory does")
    }

    @Test
    fun oneThatIsANameOrHasAnythingElseInItStaysText() {
        for (values in listOf(
            listOf("007", "12"), listOf("-01"), listOf("00.5"), listOf("13800138000"), listOf("420106199001011234"), listOf("30", "45°"), listOf("<0.05", "1"),
            listOf("1,500"), listOf("12E3"), listOf("1.0E999"), listOf("+86"), listOf("30", "未测"), listOf("1.", "2"), listOf(".5"), listOf("１２"), listOf("0x1F"), listOf("NaN"),
            listOf("12.9", "12.10"), listOf("3.1", "3.2", "3.10"), listOf("12D"), listOf("3 4"), listOf(""), emptyList(),
        )) assertEquals(FieldType.STRING, Columns.typeOf(values), values.toString())
    }
}
