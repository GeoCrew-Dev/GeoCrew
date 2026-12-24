package org.geocrew.core.project

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Test

class CallsTest {
    private fun apart(sql: String) = Calls.of(sql).let { c -> c.text { "#$it" } to c.calls.map { call -> call.function.name to call.args { "#$it" } } }

    @Test
    fun callsAreTakenOutInnermostFirst() {
        assertEquals("#0 > 100 AND \"岩性\" = '灰岩'" to listOf("line_length" to emptyList<String>()), apart("line_length() > 100 AND \"岩性\" = '灰岩'"))
        assertEquals(
            "round(#2, 1) + #3" to listOf("area" to emptyList(), "power" to listOf("\"半径\"", " 2"), "sqrt" to listOf("#0 / #1"), "pi" to emptyList()),
            apart("round(SQRT(area ( ) / Power(\"半径\", 2)), 1) + pi()"),
        )
        assertEquals("(#0)" to listOf("regex_match" to listOf("replace(\"a(,\", ',', '(')", " 'x(y,z)'")), apart("(regex_match(replace(\"a(,\", ',', '('), 'x(y,z)'))"))
    }

    @Test
    fun whatOnlyLooksLikeACallIsNone() {
        // In a text, a field's name in either kind of quotes, a longer name, a function of SQLite's, and a word with no bracket.
        for (sql in listOf("'area()' = \"area()\"", "[x()] > `y()`", "my_area(1)", "length(\"描述\")", "area > 5", "'it''s area()'", "\"a\"\"x()\"", "'open area()")) {
            assertEquals(sql to emptyList(), apart(sql), sql)
        }
    }

    @Test
    fun aCallWrittenWrongSaysHow() {
        fun problem(sql: String) = assertFailsWith<BadFunction>(sql) { Calls.of(sql) }.message!!
        assertTrue("area" in problem("area(1)") && "not 1" in problem("area(1)"))
        assertTrue("2 to 3" in problem("regex_extract(\"a\")"))
        assertTrue("closing" in problem("sqrt(area()"))
        assertTrue("SELECT" in problem("(SELECT max(\"a\") FROM t) > area()"))
        assertEquals(0, Calls.of("(SELECT max(\"a\") FROM t) > 5").calls.size, "SELECT alone is SQLite's own business")
    }

    @Test
    fun theLayersLookedAtAreFoundAndRenamed() {
        val sql = "in_area('工作区') AND distance_to_layer( 'O''Neil, 断层' ) < 5 AND \"名\" = '工作区' AND 'in_area(''工作区'')' <> ''"
        assertEquals(setOf("工作区", "O'Neil, 断层"), Calls.layers(sql))
        assertEquals(sql.replaceFirst("'工作区'", "'新'"), Calls.layerRenamed(sql, "工作区", "新"))
        assertEquals(sql.replace("'O''Neil, 断层'", "'甲''乙'"), Calls.layerRenamed(sql, "O'Neil, 断层", "甲'乙"))
        assertEquals(emptySet(), Calls.layers("in_area(\"字段\")"))
    }
}
