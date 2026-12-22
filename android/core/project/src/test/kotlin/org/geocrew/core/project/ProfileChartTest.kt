package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.ProfileChart.Point

class ProfileChartTest {
    private fun section(vararg p: Pair<Double, Double?>) = p.mapIndexed { i, (d, h) -> Point(d, h, i) }

    @Test
    fun aProfilesFieldsAreTheLastChainagesWithNumbersAfterThem() {
        fun of(vararg f: Pair<String, Boolean>) = ProfileChart.fields(f.toList())
        assertEquals("里程_米" to "高程", of("名称" to false, "里程_米" to true, "高程" to true))
        // Points moved onto a line: how far off it they were is no height.
        assertNull(of("里程_米" to true, "离线_米" to true))
        assertNull(of("chainage_m2" to true, "off_m2" to true))
        assertEquals("chainage_m" to "off_mean", of("chainage_m" to true, "off_mean" to true))
        // Made from a layer that was a profile already: its own are numbered, after the old ones.
        assertEquals("里程_米2" to "大图", of("里程_米" to true, "高程" to true, "里程_米2" to true, "大图" to true))
        assertEquals("chainage_m" to "dem", of("chainage_m" to true, "dem" to true, "note" to false))
        assertNull(of("里程_米" to true), "points along a line, with no heights")
        assertNull(of("里程_米" to true, "备注" to false))
        assertNull(of("里程_米制" to true, "高程" to true), "another name that starts alike")
        assertNull(of())
    }

    @Test
    fun aChainageThatGoesBackStartsTheNextPartAndEqualOnesDoNot() {
        // Two parts, the first ending on two points at the same place, the second as long as the first; a point with no chainage.
        val points = section(0.0 to 1.0, 10.0 to 2.0, 20.0 to 3.0, 20.0 to 4.0, 0.0 to 5.0, Double.NaN to 6.0, 20.0 to null)
        val parts = ProfileChart.sections(points)
        assertEquals(listOf(listOf(0, 1, 2, 3), listOf(4, 6)), parts.map { part -> part.map { it.index } })
        assertEquals(emptyList(), ProfileChart.sections(emptyList()))
    }

    @Test
    fun noLineCrossesAGap() {
        val s = section(0.0 to null, 10.0 to 5.0, 20.0 to 6.0, 30.0 to null, 40.0 to Double.NaN, 50.0 to 7.0, 60.0 to null)
        assertEquals(listOf(listOf(1, 2), listOf(5)), ProfileChart.pieces(s).map { p -> p.map { it.index } })
        assertEquals(emptyList(), ProfileChart.pieces(section(0.0 to null)))
    }

    @Test
    fun tensOfThousandsOfPointsThinToAFewAColumnAndKeepEveryPeak() {
        // 40 000 points over 4 km in 500 columns, a spike and a hole one point wide each.
        val s = (0 until 40_000).map { i -> Point(i * 0.1, if (i == 12_345) 900.0 else if (i == 23_456) -50.0 else 200 + 30 * sin(i / 700.0), i) }
        val across = 500 / 4000.0
        val thin = ProfileChart.thin(s, across)
        assertTrue(thin.size <= 4 * 501, "${thin.size}")
        assertEquals(s.first(), thin.first())
        assertEquals(s.last(), thin.last())
        assertTrue(thin.any { it.index == 12_345 } && thin.any { it.index == 23_456 })
        assertEquals(thin.sortedBy { it.index }.distinct(), thin, "in order, each once")
        // Column by column the same lowest and highest as all of them, counted the slow way.
        fun ranges(points: List<Point>) = points.groupBy { (it.chainage * across).toInt() }.mapValues { (_, p) -> p.minOf { it.height!! } to p.maxOf { it.height!! } }
        assertEquals(ranges(s), ranges(thin))
        // Few points, and many at one place, stay as they are or come down to four.
        assertEquals(s.take(3), ProfileChart.thin(s.take(3), across))
        assertEquals(4, ProfileChart.thin(section(1.0 to 5.0, 1.0 to 9.0, 1.0 to 2.0, 1.0 to 6.0, 1.0 to 6.5), across).size)
    }

    @Test
    fun ticksAreRoundNumbersWithinTheEndsAndNoMoreThanAsked() {
        assertEquals(listOf(0.0, 500.0, 1000.0, 1500.0, 2000.0), ProfileChart.ticks(0.0, 2345.0, 5))
        assertEquals(listOf(420.0, 440.0, 460.0), ProfileChart.ticks(411.0, 478.0, 5))
        assertEquals(listOf(-0.2, 0.0, 0.2), ProfileChart.ticks(-0.3, 0.3, 4).map { Math.round(it * 1e9) / 1e9 })
        assertEquals(listOf(7.0), ProfileChart.ticks(7.0, 7.0, 5))
        assertEquals(emptyList(), ProfileChart.ticks(1.0, Double.NaN, 5))
        // Whatever the ends: within them, evenly apart, at most as many as asked, and more than none for two or more.
        for ((from, to) in listOf(0.0 to 1e-7, 8848.1 to 8848.9, -431.0 to 9000.0, 1e6 to 1e6 + 3, 0.0 to 99_999.0, 3.0 to 3.2)) for (most in 2..9) {
            val t = ProfileChart.ticks(from, to, most)
            assertTrue(t.size in 1..most, "$from $to $most: $t")
            assertTrue(t.all { it >= from - 1e-6 * (to - from) && it <= to + 1e-6 * (to - from) }, "$from $to $most: $t")
            if (t.size > 2) t.zipWithNext { a, b -> b - a }.let { gaps -> assertTrue(gaps.all { abs(it - gaps[0]) < 1e-3 * gaps[0] }) }
        }
        assertEquals(0, ProfileChart.decimals(0.0, 2345.0, 5))
        assertEquals(1, ProfileChart.decimals(8848.1, 8848.9, 5))
        assertEquals(0, ProfileChart.decimals(5.0, 5.0, 5))
    }

    @Test
    fun aChartFillsTheWidthAndDrawsHeightsAsManyTimesLargerAsAskedOrAsFits() {
        // 1000 m long, 200 to 300 m high, in 1000 by 400 pixels: a pixel a metre along; 110 m with room fits 400 pixels 2 times over, not 5.
        val s = section(0.0 to 200.0, 400.0 to 300.0, 1000.0 to 250.0)
        val auto = assertNotNull(ProfileChart.frame(s, 1000.0, 400.0))
        assertEquals(2.0, auto.exaggeration, 1e-9)
        assertEquals(1.0, auto.across, 1e-9)
        assertEquals(0.0 to 1000.0, auto.x(0.0) to auto.x(1000.0))
        // The middle of the heights in the middle of the chart: 250 m at 200 pixels, 300 m 100 pixels above it.
        assertEquals(200.0, auto.y(250.0), 1e-9)
        assertEquals(100.0, auto.y(300.0), 1e-9)
        assertEquals(350.0, auto.top, 1e-9)
        // Ten times would take 1100 pixels: drawn 400/1100 as large, and the chart 363.6 pixels wide.
        val ten = assertNotNull(ProfileChart.frame(s, 1000.0, 400.0, 10.0))
        assertEquals(10.0, ten.exaggeration, 1e-9)
        assertEquals(1000 * 400 / 1100.0, ten.x(1000.0), 1e-6)
        for (h in listOf(200.0, 300.0)) assertTrue(ten.y(h) in 0.0..400.0)
        // A cliff taller than the line is long keeps its shape, not squashed.
        val cliff = assertNotNull(ProfileChart.frame(section(0.0 to 0.0, 10.0 to 800.0), 1000.0, 400.0))
        assertEquals(1.0, cliff.exaggeration, 1e-9)
        assertTrue(cliff.y(800.0) >= 0 && cliff.y(0.0) <= 400)
    }

    @Test
    fun levelLinesSinglePlacesAndPartsThatStartLaterStillHaveAChart() {
        val level = assertNotNull(ProfileChart.frame(section(0.0 to 88.5, 500.0 to 88.5), 1000.0, 400.0))
        assertEquals(1.0, level.exaggeration, 1e-9)
        assertEquals(200.0, level.y(88.5), 1e-9)
        val one = assertNotNull(ProfileChart.frame(section(120.0 to 7.0), 1000.0, 400.0))
        assertEquals(0.0, one.x(120.0), 1e-9)
        assertEquals(200.0, one.y(7.0), 1e-9)
        // All at one chainage, and a part that a filter left without its start.
        assertNotNull(ProfileChart.frame(section(5.0 to 1.0, 5.0 to 2.0), 1000.0, 400.0))
        assertEquals(0.0, assertNotNull(ProfileChart.frame(section(300.0 to 1.0, 900.0 to 2.0), 600.0, 400.0)).x(300.0), 1e-9)
        assertNull(ProfileChart.frame(section(0.0 to null, 10.0 to null), 1000.0, 400.0))
        assertNull(ProfileChart.frame(section(0.0 to 1.0), 0.0, 400.0))
        assertNull(ProfileChart.frame(emptyList(), 100.0, 100.0))
    }

    @Test
    fun theNearestPointIsFoundAlsoPastTheEnds() {
        val s = section(0.0 to 1.0, 10.0 to null, 30.0 to 3.0)
        assertEquals(listOf(0, 1, 1, 2), listOf(-50.0, 6.0, 19.0, 500.0).map { ProfileChart.nearest(s, it) })
        assertEquals(-1, ProfileChart.nearest(emptyList(), 3.0))
    }
}
