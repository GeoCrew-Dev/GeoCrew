package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.Filters

// What the editor of a condition gives, for the layer's filter and the extract tool alike.
class ConditionStateTest {
    private val fields = listOf("岩性", "深\"度", "备注")

    private fun state(start: String = "", first: String = "") = ConditionState(start, fields, setOf("深\"度"), first)

    @Test
    fun nothingComesOfItUntilEveryConditionSaysEnough() {
        val s = state()
        assertNull(s.result, "no field")
        s.conditions[0] = Filters.Condition("岩性", Filters.Op.EQUALS)
        assertNull(s.result, "no value")
        s.conditions[0] = Filters.Condition("岩性", Filters.Op.EQUALS, "灰岩")
        assertEquals("\"岩性\" = '灰岩'", s.result)
        s.add()
        assertNull(s.result, "the second says nothing yet")
        s.conditions[1] = Filters.Condition("深\"度", Filters.Op.GREATER, "十米")
        assertNull(s.result, "no number where the field holds numbers")
        s.conditions[1] = Filters.Condition("深\"度", Filters.Op.GREATER, "10")
        assertEquals("\"岩性\" = '灰岩' AND \"深\"\"度\" > 10", s.result)
        s.all = false
        assertEquals("\"岩性\" = '灰岩' OR \"深\"\"度\" > 10", s.result)
    }

    @Test
    fun aNewFilterStartsOnTheFieldItIsGivenAndOneThatIsSetAsItWas() {
        assertEquals(listOf(Filters.Condition("岩性", Filters.Op.EQUALS)), state(first = "岩性").conditions.toList())
        val set = "(\"备注\" IS NULL OR trim(\"备注\") = '') OR \"深\"\"度\" < -0.5"
        val s = state(set)
        assertEquals(false to false, s.asText to s.all)
        assertEquals(set, s.result)
    }

    @Test
    fun oneWrittenByHandIsTextAndTheEditorsOwnCanBecomeIt() {
        val hand = state("length(\"备注\") > 3")
        assertTrue(hand.asText && hand.fixedText)
        assertEquals("length(\"备注\") > 3", hand.result)
        hand.text = "1; DROP TABLE 点"
        assertNull(hand.result)
        hand.text = "  "
        assertNull(hand.result)

        val s = state()
        s.conditions[0] = Filters.Condition("备注", Filters.Op.CONTAINS, "50%")
        s.toText()
        assertEquals(true to false, s.asText to s.fixedText)
        assertEquals("\"备注\" LIKE '%50\\%%' ESCAPE '\\'", s.result)
        assertEquals(false, s.listFunctions)
        // With nothing compared yet, a function begins the text, not behind "field" = ''.
        assertEquals("", state(first = "岩性").also { it.toFunctions() }.text)
        val half = state(first = "岩性").also { it.conditions[0] = Filters.Condition("备注", Filters.Op.EMPTY); it.add(); it.toFunctions() }
        assertEquals("(\"备注\" IS NULL OR trim(\"备注\") = '')", half.text)
        val functions = state().also { it.toFunctions() }
        assertEquals(true to true, functions.asText to functions.listFunctions)
        val blank = state().also { it.toText() }
        assertNull(blank.result)
    }
}
