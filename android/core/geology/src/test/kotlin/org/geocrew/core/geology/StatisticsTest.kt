package org.geocrew.core.geology

import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Against numpy 2 and scipy on 2026-12-24: mean, std(ddof=1), percentile, histogram, norm.ppf, pearsonr, and matplotlib's boxplot_stats. */
class StatisticsTest {
    private val values = listOf(0.12, 0.35, 0.28, 0.4, 0.31, 0.22, 0.55, 0.61, 0.19, 0.44, 3.8, 0.37, 0.29, 0.5)
    private val width: TextWidth = { text, size, _ -> text.sumOf { (if (it.code > 0x2e80) 1.0 else 0.55) * size } }
    private val words = StatWords("Count", "At or below, %", "Mean", "Mean + 2 SD", "Other")

    private fun samples(xs: List<Double>, ys: List<Double> = xs, group: (Int) -> String? = { null }) = xs.indices.map { Sample(it.toLong(), xs[it], ys[it], group(it)) }

    private fun assertDraws(figure: Figure) {
        val svg = SvgPaper.of(figure, width)
        assertTrue("NaN" !in svg && "Infinity" !in svg)
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(svg.byteInputStream())
        for (m in figure.marks) assertTrue(m.at.x in 0.0..figure.width && m.at.y in 0.0..figure.height)
    }

    @Test
    fun theFiguresAreWhatNumpyGives() {
        val s = Summary(values)
        assertEquals(0.6021428571428571, s.mean, 1e-12)
        assertEquals(0.930634015244269, s.sd!!, 1e-12)
        assertEquals(listOf(0.28250000000000003, 0.36, 0.485), listOf(0.25, 0.5, 0.75).map(s::quantile))
        assertEquals(0.12 to 0.61, s.whiskers)
        assertEquals(0.6021428571428571 + 2 * 0.930634015244269, s.high!!, 1e-12)
        assertEquals(0.27489855732313184, Summary(values.map(Math::log10)).high!!, 1e-12)
        // 2 IQR / ∛14 is 0.168: 0.2 as a round number.
        assertEquals(0.2, s.classWidth())
        for ((p, z) in listOf(0.0001 to -3.7190164854556804, 0.01 to -2.3263478740408408, 0.3 to -0.5244005127080409, 0.5 to 0.0, 0.975 to 1.959963984540054, 0.9999 to 3.719016485455709)) {
            assertEquals(z, Distribution.normalQuantile(p), 1e-8, "$p")
        }
        assertEquals(0.2740640409982668, Distribution.correlation(samples(values, values.indices.map { Math.pow(it.toDouble(), 1.5) }))!!, 1e-9)
    }

    @Test
    fun aHistogramCountsEachValueOnceInRoundClasses() {
        val h = Histogram(samples(values), 0.2)
        assertEquals(listOf(2, 6, 4, 1), h.classes.take(4).map { it.size })
        assertEquals(14, h.classes.sumOf { it.size })
        // 3.8 begins its class; 0.6 is no 0.6000000000000001.
        assertEquals(20, h.classes.size)
        assertEquals(listOf<Long>(10), h.classes.last().map { it.id })
        assertEquals(listOf(0.0, 0.2, 0.4, 0.6), (0..3).map(h::edge))
        // Below 0 too, and a value far off makes no thousand classes.
        val below = Histogram(samples(listOf(-3.0, -0.5, 0.0, 2.0)), 1.0)
        assertEquals(listOf(1, 0, 1, 1, 0, 1), below.classes.map { it.size })
        assertEquals(-3.0, below.edge(0))
        val far = values + 1e9
        assertTrue(Histogram(samples(far), Summary(far).classWidth()).classes.size <= Summary.MOST_CLASSES + 1)
    }

    @Test
    fun oneNumberAndNumbersAllAlikeHaveNothingStandingOut() {
        for (alike in listOf(listOf(5.0), List(20) { 5.0 }, List(3) { 0.0 }, List(3) { -7.5 })) {
            val s = Summary(alike)
            assertNull(s.high)
            assertDraws(StatisticsFigures.histogram(samples(alike), s.classWidth(), false, "x", words, width))
            assertDraws(StatisticsFigures.cumulative(samples(alike), false, "x", words, width))
            assertDraws(StatisticsFigures.boxes(samples(alike), false, "x", words, width))
            assertDraws(StatisticsFigures.scatter(samples(alike), false, "x", "y", words, width))
        }
        assertNull(Distribution.correlation(samples(listOf(1.0, 1.0, 1.0), listOf(1.0, 2.0, 3.0))))
    }

    @Test
    fun allFourDrawWithLogarithmsGroupsAndLongNames() {
        val group = { i: Int -> if (i % 5 == 0) null else "第${i % 11}组 " + "很长的名字".repeat(6) }
        for (log in listOf(false, true)) {
            val xs = (values + values.map { it * 1000 } + values.map { it / 50 }).map { if (log) Math.log10(it) else it }
            val s = samples(xs, xs.reversed(), group)
            val figures = listOf(
                StatisticsFigures.histogram(s, Summary(xs).classWidth(), log, "砷 As（mg/kg）", words, width, "土样", listOf("n = 42")),
                StatisticsFigures.cumulative(s, log, "As", words, width), StatisticsFigures.boxes(s, log, "As", words, width), StatisticsFigures.scatter(s, log, "As", "Pb", words, width),
            )
            figures.forEach(::assertDraws)
            // A bar holds the features of its class.
            assertEquals(42, figures[0].patches.sumOf { it.ids.size })
            assertEquals(42, figures[1].marks.size)
        }
    }

    @Test
    fun whatIsNoNumberIsLeftOutAndCounted() {
        val rows = listOf("""{"As":1.5,"Pb":20}""", """{"As":"<0.05","Pb":20}""", """{"As":null,"Pb":20}""", """{"As":"１２．５","Pb":" 3 "}""", """{"As":0,"Pb":1}""", """{"As":4,"Pb":""}""")
            .mapIndexed { i, p -> Json.parseToJsonElement("""{"type":"Feature","id":$i,"properties":$p}""").jsonObject as JsonObject }
        val one = Samples.of(rows, "As")
        assertEquals(listOf(1.5, 12.5, 0.0, 4.0), one.items.map { it.x })
        assertEquals(listOf(1, 1, 0), listOf(one.blank, one.wrong, one.notPositive))
        val two = Samples.of(rows, "As", "Pb", log = true)
        assertEquals(listOf<Long>(0, 3), two.items.map { it.id })
        assertEquals(Math.log10(3.0), two.items[1].y, 1e-12)
        assertEquals(listOf(2, 1, 1), listOf(two.blank, two.wrong, two.notPositive))
    }
}
