package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

class JoinIndexTest {
    private fun t(s: String) = JsonPrimitive(s)
    private fun n(d: Number) = JsonPrimitive(d)

    @Test
    fun textMatchesTextOnceTrimmedAndNumbersMatchWhateverWayTheyAreWritten() {
        // 0: text 001, 1: number 1, 2: text " 1.0 ", 3: empty text, 4: nothing, 5: text 12D, 6: number -0.0, 7: text B-3
        val index = JoinIndex(listOf(t("001"), n(1), t(" 1.0 "), t("  "), JsonNull, t("12D"), n(-0.0), t("B-3"), null))
        assertEquals(0, index.first(t(" 001")), "text against text, trimmed")
        // Text "1" is not text "001": it reads as 1, the number in 1.
        assertEquals(1, index.first(t("1")))
        // The number 1: the texts 001 and " 1.0 " and the number 1 all read as 1; the first wins.
        assertEquals(0, index.first(n(1.0)))
        // " 1.0 " matches as text and 1 as a number: the first in the layer wins.
        assertEquals(1, index.first(t("1.0")))
        assertEquals(6, index.first(n(0)), "0 and -0.0 are one number")
        assertEquals(5, index.first(t("12D")), "12D matches as text")
        assertNull(index.first(n(12)), "12D is not the number 12")
        assertEquals(7, index.first(t("B-3")))
        assertNull(index.first(t("b-3")), "the case of letters counts")
        assertNull(index.first(t("")))
        assertNull(index.first(JsonNull))
        assertNull(index.first(null))
        assertNull(index.first(n(3.2e-7)))
    }

    @Test
    fun aTinyNumberWrittenAsTextMatchesTheNumber() {
        val index = JoinIndex(listOf(t("3.2E-7"), n(3.2e-7)))
        assertEquals(0, index.first(n(3.2e-7)))
        assertEquals(0, index.first(t("3.2E-7")))
        assertEquals(1, index.first(t("0.00000032")), "the same number in other digits matches the number, not the text")
    }
}
