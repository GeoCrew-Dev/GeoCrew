package org.geocrew.core.geology

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Xy

class ColumnFigureTest {
    private val width: TextWidth = { t, s, _ -> t.sumOf { if (it.code > 0x2e80) 1.0 else 0.55 } * s }
    private val words = ColumnWords("深度\n（米）", "厚度\n（米）", "地层", "层号", "层厚\n（米）", "柱状图", "岩性描述", "比例尺", "第 %1\$d 页，共 %2\$d 页", "（接上页）")

    /** Every text of [figure] with where it stands, read back out of its SVG. */
    private fun texts(figure: Figure): List<Triple<String, Double, Double>> =
        Regex("""<text x="([-0-9.]+)" y="([-0-9.]+)"[^>]*>([^<]*)</text>""").findAll(SvgPaper.of(figure, width)).map { Triple(it.groupValues[3], it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }.toList()

    private fun beds(vararg bottoms: Double, text: String? = null): List<ColumnBed> =
        (listOf(0.0) + bottoms.toList()).zipWithNext().mapIndexed { i, (a, b) -> ColumnBed(i.toLong(), "${i + 1}", a, b, if (i % 2 == 0) "灰岩" else "页岩", "D${i / 3}", text) }

    @Test
    fun bedsAreTrueToScale() {
        val page = ColumnFigure.of(beds(10.0, 12.5, 40.0), 200, "ZK1", words, width).single()
        // 1:200 makes 5 mm of a metre.
        val highs = page.patches.map { p -> p.ring.maxOf { it.y } - p.ring.minOf { it.y } }
        assertEquals(listOf(50.0, 12.5, 137.5), highs.map { Math.round(it * 1000) / 1000.0 })
        assertEquals(page.patches[0].ring.maxOf { it.y }, page.patches[1].ring.minOf { it.y }, 1e-9)
        assertEquals(listOf(0L, 1L, 2L), page.patches.map { it.ids.single() })
    }

    @Test
    fun theScaleIsTheLargestThatFitsOnePage() {
        assertEquals(10, ColumnFigure.scaleFor(beds(2.0)))
        assertEquals(200, ColumnFigure.scaleFor(beds(40.0)))
        assertEquals(500, ColumnFigure.scaleFor(beds(50.0))) // 250 mm at 1:200 leave no room for the head
        assertEquals(1, ColumnFigure.of(beds(20.0, 50.0), 500, "", words, width).size)
        assertEquals(50_000, ColumnFigure.scaleFor(beds(1e6)))
    }

    /** 60 thin beds with long words, then a bed longer than two pages: all words are there once, none on another, none past the page's foot. */
    @Test
    fun wordsNeverLieOnOneAnotherAndALongColumnGoesOverPages() {
        val said = "灰色薄层状泥质粉砂岩与页岩，水平层理发育，见植物碎片，风化后呈黄褐色，局部夹煤线，厚度不稳定，向南变薄，直至尖灭。"
        val thin = beds(*DoubleArray(60) { (it + 1) * 0.3 }, text = said)
        val all = thin + ColumnBed(99, "61", 18.0, 80.0, "花岗岩", null, said)
        val pages = ColumnFigure.of(all, 100, "P1", words, width)
        assertTrue(pages.size in 3..8, "${pages.size}")
        val seen = ArrayList<String>()
        for (page in pages) {
            val lines = texts(page).filter { it.second > 68 && it.third > 25 }.sortedBy { it.third }
            for ((a, b) in lines.zipWithNext()) assertTrue(b.third - a.third > 3.0, "$a $b")
            assertTrue(lines.all { it.third < page.height }, "within the page")
            seen += lines.map { it.first }
        }
        for (n in 1..61) assertEquals(1, seen.count { it.startsWith("$n  ") }, "$n")
        assertTrue(seen.count { it == "（接上页）" } >= 1)
        // Every metre is drawn once.
        assertEquals(80.0 * 10, pages.sumOf { p -> p.patches.sumOf { q -> q.ring.maxOf { it.y } - q.ring.minOf { it.y } } }, 0.7)
        assertTrue(texts(pages.last()).any { "共 ${pages.size} 页" in it.first })
    }

    /** At 1:200 a bed of 0.3 m is 1.5 mm: its thickness and its unit have no room beside the column, and stand with its words. */
    @Test
    fun aThinBedsThicknessAndUnitAreWithItsWords() {
        val said = texts(ColumnFigure.of(beds(0.3, 0.6, 0.9, 8.9, 9.2), 200, "", words, width).single()).map { it.first }
        assertEquals(1, said.count { it == "2  0.3 m  页岩" }, "$said")
        assertEquals(1, said.count { it == "4  页岩" }, "$said")
        assertEquals(1, said.count { it == "5  0.3 m  灰岩" }, "$said")
        // The unit too where its beds together are no thicker.
        val last = texts(ColumnFigure.of(beds(3.0, 6.0, 9.0, 9.3), 200, "", words, width).single()).map { it.first }
        assertEquals(1, last.count { it == "4  0.3 m  D1  页岩" }, "$last")
    }

    @Test
    fun awkwardBedsAreDrawnAllTheSame() {
        // Words that alone would fill a page are cut and say so; no words, no rock, no thickness to speak of, a gap.
        val odd = listOf(ColumnBed(1, "", 0.0, 0.001), ColumnBed(2, "2", 0.001, 1.0, "???", null, "长".repeat(9000)), ColumnBed(3, "3", 5.0, 6.0, null, null, ""))
        val pages = ColumnFigure.of(odd, 20, "", words, width)
        assertTrue(pages.flatMap(::texts).any { it.first.endsWith("…") })
        assertEquals(setOf(1L, 2L, 3L), pages.flatMap { p -> p.patches.flatMap { it.ids } }.toSet())
        for (size in ColumnFigure.Size.entries) ColumnFigure.of(odd, 20, "", words, width, size).forEach { f -> assertTrue(f.width > 0 && f.height > 0) }
    }

    @Test
    fun aSectionsHeightsCountFromItsFoot() {
        val page = ColumnFigure.of(beds(10.0, 40.0), 200, "", words, width, rising = true).single()
        val numbers = texts(page).filter { it.second < 8 }.mapNotNull { (t, _, y) -> t.toDoubleOrNull()?.let { it to y } }
        assertEquals(0.0, numbers.maxBy { it.second }.first)
        assertEquals(40.0, numbers.minBy { it.second }.first)
    }
}
