package org.geocrew.core.project

import java.text.Collator
import java.time.Instant
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class TableViewTest {
    private fun column(vararg cells: String) = TableLines.Companion.Column { cells[it] }

    private fun order(n: Int, vararg sorts: Pair<TableLines.Companion.Column, Boolean>, group: TableLines.Companion.Column? = null) =
        TableLines.of(IntArray(n) { it }, sorts.toList(), group, Collator.getInstance(Locale.CHINA))

    @Test
    fun oneColumnAfterTheOtherAndEmptyOnesLast() {
        val rock = column("灰岩", "", "砂岩", "灰岩", "砂岩", "灰岩")
        val depth = column("10", "1", "9", "9.5", "", "2e1")
        assertContentEquals(intArrayOf(3, 0, 5, 2, 4, 1), order(6, rock to true, depth to true).rows)
        // The other way round: what is empty is last all the same.
        assertContentEquals(intArrayOf(2, 4, 5, 0, 3, 1), order(6, rock to false, depth to false).rows)
        assertContentEquals(intArrayOf(5, 0, 3, 2, 1, 4), order(6, depth to false).rows)
    }

    @Test
    fun oneThatIsNoNumberMakesAColumnTextAndEqualRowsStayAsTheyWere() {
        assertContentEquals(intArrayOf(1, 0, 2), order(3, column("9", "10", "约 9") to true).rows)
        assertContentEquals(intArrayOf(0, 1, 2, 3), order(4, column("1", "1.0", "1", "01") to false).rows)
        assertContentEquals(intArrayOf(0, 1), order(2).rows)
        assertContentEquals(intArrayOf(), order(0, column() to true).rows)
    }

    @Test
    fun timesGoByWhenTheyAreNotByHowTheyAreWritten() {
        val at = listOf("2026-12-01T10:00:30Z", "2026-02-01T10:00:00Z", null, "2026-12-01T10:00:10Z").map { it?.let(Instant::parse) }
        val shown = listOf("12/1/26, 10:00", "2/1/26, 10:00", "", "12/1/26, 10:00")
        val c = TableLines.Companion.Column({ at[it] }) { shown[it] }
        assertContentEquals(intArrayOf(1, 3, 0, 2), order(4, c to true).rows)
        // Grouped, it is what is shown that makes a group; the headings go by when they are.
        val lines = order(4, group = c)
        assertEquals(listOf("2/1/26, 10:00" to 1, "12/1/26, 10:00" to 2, "" to 1), lines.groups.map { it.text to it.size })
    }

    @Test
    fun groupsHoldTheirRowsAndCloseOneByOne() {
        val rock = column("砂岩", "灰岩", "", "砂岩", "灰岩", "砂岩")
        val depth = column("3", "2", "1", "1", "5", "2")
        val lines = order(6, depth to true, group = rock)
        assertEquals(listOf("灰岩" to 2, "砂岩" to 3, "" to 1), lines.groups.map { it.text to it.size })
        assertContentEquals(intArrayOf(1, 4, 3, 5, 0, 2), lines.rows)
        assertContentEquals(intArrayOf(-1, 0, 1, -2, 2, 3, 4, -3, 5), lines.lines(emptySet(), totals = false))
        assertContentEquals(intArrayOf(-1, -4, 0, 1, -2, -5, -3, -6, 5), lines.lines(setOf("砂岩"), totals = true))
        // Sorted down by the column grouped by, the headings go down too.
        assertEquals(listOf("砂岩", "灰岩", ""), order(6, rock to false, group = rock).groups.map { it.text })
        // 1 and 1.0 are the same size, but two headings, not five in turn.
        assertEquals(listOf("1" to 3, "1.0" to 2), order(5, group = column("1", "1.0", "1", "1.0", "1")).groups.map { it.text to it.size })
    }

    @Test
    fun sumsAreThoseOfTheNumbersAsWritten() {
        // By hand: 0.1 ten times is 1, not 0.9999999999999999.
        assertEquals(TableTotal(10, "1", "0.1"), TableTotal.of(List(10) { "0.1" }))
        assertEquals(TableTotal(3, "10", "3.33"), TableTotal.of(listOf("3", "3", "4", "", "约 5", "12D")))
        assertEquals(TableTotal(2, "73000247.012", "36500123.506"), TableTotal.of(listOf("36500123.456", "36500123.556")))
        assertEquals(TableTotal(2, "0", "0"), TableTotal.of(listOf("-1.50", "1.5")))
        assertEquals(TableTotal(2, "18014398509481985", "9007199254740992.5").count, TableTotal.of(listOf("9007199254740993", "9007199254740992"))?.count)
        assertEquals("1e300", TableTotal.of(listOf("1e300", "1"))?.sum)
        assertNull(TableTotal.of(listOf("", "没有")))
        assertFalse(TableTotal.adds("倾向") || TableTotal.adds(" Strike ") || TableTotal.adds("方位角"))
        assertTrue(TableTotal.adds("倾角") && TableTotal.adds("Au"))
    }

    @Test
    fun findingIsLiteral() {
        assertEquals("石灰岩、石灰岩", TableReplace("灰岩", "石灰岩").of("灰岩、灰岩"))
        assertNull(TableReplace("灰岩", "石灰岩", whole = true).of("灰岩、灰岩"))
        assertEquals("石灰岩", TableReplace("灰岩", "石灰岩", whole = true).of("灰岩"))
        assertEquals("1a5", TableReplace(".", "a").of("1.5"))
        assertEquals("\$1\\", TableReplace("x", "\$1\\").of("x"))
        assertNull(TableReplace("gk", "ZK").of("GK2"))
        assertEquals("ZK2", TableReplace("gk", "ZK", sameCase = false).of("GK2"))
        assertEquals("", TableReplace("m", "", whole = true).of("m"))
    }

    @Test
    fun aLookIsKeptAndWhatIsGoneCountsForNothing() {
        val look = TableLook(listOf("点名", "没了"), setOf("备注", "也没了"), mapOf("描述" to 300, "点名" to 5000), true, "岩性", listOf(TableSort("深度", false), TableSort("点名")))
        val back = TableLook.of(Json.parseToJsonElement(look.json().toString()))
        assertEquals(look.copy(widths = mapOf("描述" to 300, "点名" to 600)), back)
        assertEquals(TableLook(listOf("点名", "没了"), setOf("备注", "也没了"), mapOf("描述" to 300, "点名" to 5000), true, "岩石", listOf(TableSort("深度", false), TableSort("点名"))), look.renamed("岩性", "岩石"))
        assertEquals(listOf(2, 0, 1), back.places(listOf("fid", "岩性", "点名", "备注")))
        assertEquals(TableLook(), TableLook.of(Json.parseToJsonElement("""{"pinned": 3, "widths": [], "sorts": [{}], "later": 1}""")))
        assertEquals(listOf(0), TableLook(hidden = setOf("fid")).places(listOf("fid")), "a table without a column shows nothing to bring one back by")
    }

    @Test
    fun aTapSortsByOneColumnAndTurnsRoundOneOfSeveral() {
        val up = TableLook().tapped("a")
        assertEquals(listOf(TableSort("a")), up.sorts)
        assertEquals(listOf(TableSort("a", false)), up.tapped("a").sorts)
        assertEquals(emptyList(), up.tapped("a").tapped("a").sorts)
        val two = up.then("b", false)
        assertEquals(listOf(TableSort("a"), TableSort("b", false)), two.sorts)
        assertEquals(listOf(TableSort("a", false), TableSort("b", false)), two.tapped("a").sorts)
        assertEquals(listOf(TableSort("a")), two.tapped("b").sorts)
        assertEquals(listOf(TableSort("c")), two.tapped("c").sorts)
    }

    @Test
    fun aCellWithATabOrALineBreakStaysOneCell() {
        assertEquals(listOf("a\tb", "\"x\ty\"\t\"1\"\"\n2\"\t5\" pipe\t\"\"\"q\"\"\""), tableText(sequenceOf(listOf("a", "b"), listOf("x\ty", "1\"\n2", "5\" pipe", "\"q\""))).toList())
    }

    @Test
    fun aHundredThousandRowsAreSortedAndGroupedAtOnce() {
        val n = 100_000
        val names = Array(n) { "D" + (it * 7919L % n).toString().padStart(6, '0') }
        val depths = Array(n) { ((it * 104_729L % 9973) / 10.0).toString() }
        val rocks = Array(n) { listOf("灰岩", "砂岩", "泥岩", "花岗岩")[it * 31 % 4] }
        val start = System.nanoTime()
        val lines = TableLines.of(IntArray(n) { it }, listOf(TableLines.Companion.Column { depths[it] } to false, TableLines.Companion.Column { names[it] } to true), TableLines.Companion.Column { rocks[it] })
        val total = TableTotal.of(depths.asIterable())
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(4, lines.groups.size)
        assertEquals(n, total?.count)
        val first = lines.rows.take(100)
        for ((a, b) in first.zipWithNext()) assertTrue(depths[a].toDouble() > depths[b].toDouble() || depths[a] == depths[b] && names[a] < names[b])
        assertTrue(ms < 5_000, "$ms ms")
    }
}
