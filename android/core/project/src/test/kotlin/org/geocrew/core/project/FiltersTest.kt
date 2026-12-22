package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import org.geocrew.core.project.Filters.Condition
import org.geocrew.core.project.Filters.Op
import org.geocrew.core.project.Filters.Simple

// The simple editor writes one SQLite expression and reads back exactly what it wrote; the expected SQL is written out by hand.
class FiltersTest {
    private val numbers = setOf("深度", "流量")

    @Test
    fun eachConditionIsWrittenAsSqlite() {
        fun one(c: Condition) = Filters.sql(Simple(listOf(c)), numbers::contains)
        assertEquals("\"岩性\" = '灰岩'", one(Condition("岩性", Op.EQUALS, "灰岩")))
        assertEquals("\"深度\" = 12", one(Condition("深度", Op.EQUALS, "12.0")), "a number in a number field, as a number")
        assertEquals("\"点号\" = '12'", one(Condition("点号", Op.EQUALS, "12")), "a number in a text field stays text: D-numbers like 012 keep their zeros")
        assertEquals("(\"岩性\" IS NULL OR \"岩性\" <> '灰岩')", one(Condition("岩性", Op.NOT_EQUALS, "灰岩")))
        assertEquals("\"描述\" LIKE '%灰%' ESCAPE '\\'", one(Condition("描述", Op.CONTAINS, "灰")))
        assertEquals("\"深度\" > 0.0001", one(Condition("深度", Op.GREATER, "0.00010")))
        assertEquals("\"深度\" < -3", one(Condition("深度", Op.LESS, "－３")), "full-width digits are read as the number")
        assertEquals("(CAST(trim(\"样号\") AS REAL) = trim(\"样号\") AND CAST(trim(\"样号\") AS REAL) > 10)", one(Condition("样号", Op.GREATER, "10")))
        assertEquals("\"样号\" > 'B'", one(Condition("样号", Op.GREATER, "B")))
        assertEquals("(\"描述\" IS NULL OR trim(\"描述\") = '')", one(Condition("描述", Op.EMPTY)))
    }

    @Test
    fun awkwardTextIsQuotedSoItCannotEndTheExpression() {
        val c = Condition("a\"b", Op.CONTAINS, "it's 50%_\\x")
        val sql = Filters.sql(Simple(listOf(c)))
        assertEquals("\"a\"\"b\" LIKE '%it''s 50\\%\\_\\\\x%' ESCAPE '\\'", sql)
        assertEquals(Simple(listOf(c)), Filters.parse(sql))
        val equals = Condition("备注", Op.EQUALS, "'); DROP TABLE x; --")
        assertEquals("\"备注\" = '''); DROP TABLE x; --'", Filters.sql(Simple(listOf(equals))))
        assertEquals("\"深度\" = '12D'", Filters.sql(Simple(listOf(Condition("深度", Op.EQUALS, "12D"))), numbers::contains), "12D is no number")
    }

    @Test
    fun whatTheEditorWroteReadsBack() {
        val cases = listOf(
            Simple(listOf(Condition("岩性", Op.EQUALS, "灰岩"), Condition("深度", Op.GREATER, "10"), Condition("描述", Op.EMPTY)), all = true),
            Simple(listOf(Condition("岩性", Op.NOT_EQUALS, ""), Condition("流量", Op.LESS, "0.5"), Condition("描述", Op.CONTAINS, "AND 1=1")), all = false),
            Simple(listOf(Condition("样号", Op.GREATER, "-7"))),
            Simple(listOf(Condition("名 字", Op.NOT_EQUALS, "x\"y"))),
        )
        for (c in cases) assertEquals(c, Filters.parse(Filters.sql(c, numbers::contains)), Filters.sql(c, numbers::contains))
    }

    @Test
    fun anyOtherExpressionStaysText() {
        assertNull(Filters.parse("深度 > 10"), "a name without quotes was not written by the editor")
        assertNull(Filters.parse("\"岩性\" = '灰岩' AND \"深度\" > 1 OR \"深度\" < 0"), "AND and OR together")
        assertNull(Filters.parse("(\"甲\" IS NULL OR \"乙\" <> 'x')"), "a not-equals of two fields is not the editor's")
        assertNull(Filters.parse("\"深度\" > 10 AND"), "nothing after AND")
        assertNull(Filters.parse("length(\"描述\") > 3"))
        assertNull(Filters.parse(""))
        assertEquals(Simple(listOf(Condition("深度", Op.GREATER, "10"))), Filters.parse("  \"深度\" > 10 "), "spaces round it do not count")
        assertFailsWith<IllegalArgumentException> { Filters.sql(Simple(emptyList())) }
    }

    @Test
    fun theNamesInDoubleQuotesAreReadAsSqliteReadsThem() {
        // Each expected list worked out by hand from SQLite's quoting: "" in a name is one ", '' in a text is one ',
        // and a " inside a text in single quotes is part of the text, not a name.
        assertEquals(listOf("深度", "名 字"), Filters.quotedNames("\"深度\" > 1 AND \"名 字\" = 'a\"b'"))
        assertEquals(listOf("x\"y"), Filters.quotedNames("\"x\"\"y\" = 'it''s'"))
        assertEquals(listOf("岩性"), Filters.quotedNames("'\"不是名字\"' = \"岩性\""))
        assertEquals(listOf("", "a"), Filters.quotedNames("\"\" = 1 OR \"a\" IS NULL"), "an empty name is still a name")
        assertEquals(listOf("没关上"), Filters.quotedNames("\"没关上"))
        assertEquals(emptyList<String>(), Filters.quotedNames("深度 > 1 AND 'x' = 'x'"))
        assertEquals(emptyList<String>(), Filters.quotedNames(""))
    }

    // Each result written out by hand, from SQLite's quoting.
    @Test
    fun aRenamedFieldIsRenamedInTheFilterWhereItIsQuoted() {
        fun check(expected: String, sql: String, from: String = "深度", to: String = "埋深") = assertEquals(expected, Filters.renamed(sql, from, to), sql)
        check("\"埋深\" > 1 AND \"埋深\" < 9", "\"深度\" > 1 AND \"深度\" < 9")
        check("\"备注\" = '\"深度\"' OR \"埋深\" > 1", "\"备注\" = '\"深度\"' OR \"深度\" > 1") // in a text: a piece of it
        check("\"备注\" = 'it''s \"深度\"'", "\"备注\" = 'it''s \"深度\"'")
        check("\"深度2\" > 1 AND \"孔 深度\" > 1", "\"深度2\" > 1 AND \"孔 深度\" > 1") // names that only hold it
        check("深度 > 1 AND [深度] > 1 AND \"埋深\" > 1", "深度 > 1 AND [深度] > 1 AND \"深度\" > 1") // not in double quotes: left
        check("\"Gold \"\"g/t\"\"\" > 1", "\"Au \"\"ppm\"\"\" > 1", "Au \"ppm\"", "Gold \"g/t\"")
        check("\"Gold\" > 1 AND \"Gold\" < 5", "\"AU\" > 1 AND \"au\" < 5", "Au", "Gold")
        check("\"au\" > 1", "\"Au\" > 1", "Au", "au") // a change of case alone
        check("\"深度", "\"深度") // left open: no expression, left as it is
        check("", "")
        // Back again, it is the filter it was; what the editor wrote, the editor reads, with the new name.
        val made = Filters.sql(Simple(listOf(Condition("深度", Op.GREATER, "10"), Condition("描述", Op.EQUALS, "\"深度\""))))
        val now = Filters.renamed(made, "深度", "a\"b")
        assertEquals(Simple(listOf(Condition("a\"b", Op.GREATER, "10"), Condition("描述", Op.EQUALS, "\"深度\""))), Filters.parse(now))
        assertEquals(made, Filters.renamed(now, "a\"b", "深度"))
    }

    @Test
    fun aFieldNamedWithoutDoubleQuotesIsNoticed() {
        for (sql in listOf("深度 > 1", "\"描述\" = 'x' AND (深度>1)", "[深度] > 1", "`深度` > 1", "abs(深度) > 1", "t.深度 IN (1, 2)")) {
            assertEquals(true, Filters.bareName(sql, "深度"), sql)
            assertEquals(true, Filters.uses(sql, "深度"), sql)
        }
        for (sql in listOf("\"深度\" > 1", "\"描述\" = '深度'", "孔深度 > 1", "深度_米 > 1", "深度2 > 1", "'[深度]' = \"描述\"", "")) assertEquals(false, Filters.bareName(sql, "深度"), sql)
        assertEquals(true, Filters.bareName("AU > 1", "Au"))
        assertEquals(false, Filters.bareName("length(\"描述\") > 3 AND lower (\"描述\") = 'a'", "length"), "a function")
        assertEquals(false, Filters.bareName("\"描述\" IS NULL OR \"描述\" > 12", "or"), "a word of SQL's")
        assertEquals(false, Filters.bareName("\"描述\" > 12", "12"), "a number")
        assertEquals(true, Filters.uses("\"深度\" > 1", "深度"))
        assertEquals(false, Filters.uses("\"描述\" = '\"深度\"' AND \"深度2\" > 1", "深度"))
    }

    @Test
    fun aFilterThatAsksForTheTimeOrForChanceMayChangeByItself() {
        for (sql in listOf(
            "\"日期\" > date('now', '-7 days')", "\"日期\" >= CURRENT_DATE", "random() % 2", "Date ( \"日期\" ) > '2026'", "strftime('%Y') = '2026'",
            "fid IN (SELECT base_id FROM t)", "total_changes() > 1",
        )) assertEquals(true, Filters.changing(sql), sql)
        for (sql in listOf("\"深度\" > 10", "\"日期\" = '2026-12-22'", "\"Update\" IS NULL", "\"known\" LIKE '%snow%'", "trim(\"Runtime\") = ''", "")) {
            assertEquals(false, Filters.changing(sql), sql)
        }
    }

    @Test
    fun aConditionWithNothingToCompareIsNotComplete() {
        fun complete(op: Filters.Op, value: String, numeric: Boolean = false) = Filters.complete(Filters.Condition("深度", op, value), numeric)
        for (op in Filters.Op.entries) assertEquals(op == Filters.Op.EMPTY, complete(op, " "), op.name)
        assertEquals(false, Filters.complete(Filters.Condition("", Filters.Op.EMPTY), false), "no field")
        assertEquals(true, complete(Filters.Op.GREATER, "D005"))
        assertEquals(false, complete(Filters.Op.GREATER, "深", numeric = true))
        assertEquals(false, complete(Filters.Op.EQUALS, "<0.05", numeric = true))
        assertEquals(true, complete(Filters.Op.LESS, "-1.5", numeric = true))
        assertEquals(true, complete(Filters.Op.CONTAINS, "2", numeric = true))
    }
}
