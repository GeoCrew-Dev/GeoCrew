package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TableSearchTest {
    private val row = listOf("12", "D012", "Granite outcrop", "花岗岩")

    @Test
    fun anyColumnMatchesWhateverTheCase() {
        assertTrue(matches(row, "d012"))
        assertTrue(matches(row, "OUTCROP"))
        assertTrue(matches(row, "花岗"))
        assertTrue(matches(row, " 12 "), "trimmed")
        assertFalse(matches(row, "basalt"))
    }

    @Test
    fun fullWidthIsReadAsPlain() {
        assertTrue(matches(row, "Ｄ０１２"))
        assertTrue(matches(listOf("ＧＫ２"), "gk2"))
    }

    @Test
    fun aBlankQueryKeepsEveryRow() {
        assertTrue(matches(row, ""))
        assertTrue(matches(row, "   "))
        assertTrue(matches(emptyList(), ""))
    }

    private val columns = listOf("fid", "点号", "描述", "深度")
    private val numbers = setOf(0, 3)
    private val deep = listOf("3", "D003", "灰岩露头", "12.5")

    @Test
    fun aFieldNameAndASignLookInThatColumn() {
        assertTrue(matches(deep, "描述:灰岩", columns))
        assertFalse(matches(deep, "点号:灰岩", columns), "only in the column named")
        assertTrue(matches(deep, "点号=d003", columns), "the whole cell, whatever the case")
        assertFalse(matches(deep, "点号=D00", columns))
        assertTrue(matches(deep, "深度=12.50", columns, numbers), "the same number")
        assertFalse(matches(listOf("4", "007"), "点号=7", columns, numbers), "text is compared as text")
        assertTrue(matches(listOf("4", "007"), "点号=007", columns, numbers))
        assertTrue(matches(deep, "深度>", columns, numbers), "a condition with no value yet keeps every row")
        assertTrue(matches(deep, "深度>10", columns))
        assertTrue(matches(deep, "深度 >= 12.5", columns))
        assertFalse(matches(deep, "深度<12.5", columns))
        assertTrue(matches(deep, "深度＜２０", columns), "full-width signs and digits")
        assertFalse(matches(deep, "描述>1", columns), "text is never more than a number")
        // What a Chinese keyboard types for the signs.
        assertTrue(matches(deep, "深度》10", columns))
        assertFalse(matches(deep, "深度《10", columns))
        assertTrue(matches(deep, "深度》=12.5", columns))
        assertTrue(matches(deep, "深度≥12.5", columns))
        assertFalse(matches(deep, "深度≤12", columns))
        assertTrue(matches(listOf("5", "D005", "见《报告》", "1"), "描述:《报告》", columns), "in a value they are what they are")
    }

    @Test
    fun partsSetApartBySemicolonsMustAllHold() {
        assertTrue(matches(deep, "描述:灰岩; 深度>10", columns, numbers))
        assertFalse(matches(deep, "描述:灰岩; 深度>20", columns, numbers), "every part, not any")
        assertTrue(matches(deep, "描述:灰岩；深度＞１０", columns, numbers), "a full-width semicolon too")
        assertTrue(matches(deep, "d003; 露头", columns), "plain text parts as well")
        assertFalse(matches(deep, "d003; 玄武岩", columns))
        assertTrue(matches(deep, "描述:灰岩;", columns), "a part not typed yet keeps the rows")
        assertTrue(matches(deep, " ; ", columns))
    }

    @Test
    fun aNameThatIsNoColumnIsText() {
        assertTrue(matches(listOf("08:30"), "08:30", columns))
        assertFalse(matches(deep, "岩性:灰岩", columns))
        assertTrue(matches(listOf("岩性:灰岩"), "岩性:灰岩", columns))
    }
}
