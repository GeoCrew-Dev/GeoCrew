package org.geocrew.core.geology

import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.hypot
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes.Xy

class FigureTest {
    // About as wide as a phone's font: a Chinese character as wide as it is high, a letter over half of that.
    private val width: TextWidth = { text, size, _ -> text.sumOf { (if (it.code > 0x2e80) 1.0 else 0.55) * size } }
    private val words = NetWords("N", "E", "S", "W", "Other", "Per 1% of the net, %")

    private fun data(n: Int, group: (Int) -> String? = { null }): NetData {
        val random = Random(7)
        return NetData(Readings(List(n) { Reading(it.toLong(), Planes.Plane(random.nextDouble(360.0), random.nextDouble(90.0)), null, group(it)) }, 0, 0), grouped = n > 0 && group(0) != null)
    }

    private fun parse(svg: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(svg.toByteArray()))

    @Test
    fun dashesAreAsLongAsAskedAndGoRoundCorners() {
        val found = dashes(listOf(Xy(0.0, 0.0), Xy(3.0, 0.0), Xy(3.0, 4.0)), on = 2.0, off = 1.0)
        // Along 7 mm: 0-2, 3-5, 6-7.
        assertEquals(listOf(listOf(Xy(0.0, 0.0), Xy(2.0, 0.0)), listOf(Xy(3.0, 0.0), Xy(3.0, 2.0)), listOf(Xy(3.0, 3.0), Xy(3.0, 4.0))), found.map { listOf(it.first(), it.last()) })
        // A dash that goes round the corner keeps it.
        assertEquals(3, dashes(listOf(Xy(0.0, 0.0), Xy(1.0, 0.0), Xy(1.0, 5.0)), 2.0, 1.0)[0].size)
        assertEquals(emptyList(), dashes(emptyList(), 1.0, 1.0))
    }

    @Test
    fun longTextIsBrokenIntoLinesThatFit() {
        val text = "平均产状 135°∠45°，集中系数 44.0；n = 128 Upper Devonian Xikuangshan Formation"
        val lines = wrapped(text, 3.0, 40.0, width)
        assertTrue(lines.size > 2)
        for (l in lines) assertTrue(width(l, 3.0, false) <= 40.0, l)
        assertEquals(text.replace(" ", ""), lines.joinToString("").replace(" ", ""))
        assertTrue(lines.none { it.startsWith("，") || it.startsWith("；") })
        assertEquals("锡矿…", fitted("锡矿山组灰岩", 3.0, 9.0, width))
        // One word too long for a line is cut into it, not run off it.
        for (l in wrapped("a".repeat(100), 3.0, 40.0, width)) assertTrue(width(l, 3.0, false) <= 40.0)
    }

    @Test
    fun aTapFindsTheNearestMarkAndAllThatLieOnIt() {
        val figure = Figure(10.0, 10.0, listOf(Mark(Xy(2.0, 2.0), 0.5, listOf(1)), Mark(Xy(2.0, 2.0), 0.5, listOf(2)), Mark(Xy(4.0, 2.0), 0.5, listOf(3)))) {}
        assertEquals(listOf<Long>(1, 2), figure.hit(Xy(2.6, 2.0), 1.0))
        assertEquals(listOf<Long>(3), figure.hit(Xy(3.6, 2.4), 1.0))
        assertEquals(emptyList(), figure.hit(Xy(8.0, 8.0), 1.0))
    }

    @Test
    fun aStereonetAsSvgHoldsEveryPoleAndItsWords() {
        val names = listOf("<D3x> & \"上段\"", "P1\u0001q")
        val drawn = StereonetFigure.of(
            data(40) { names[it % 2] },
            NetOptions(density = Stereonet.Density.KAMB, means = true, axes = true, grid = true, circles = true), words, width, title = "野外点", notes = listOf("等面积，下半球", "n = 40"),
        )
        val figure = drawn.figure
        val svg = parse(SvgPaper.of(figure, width))
        val texts = svg.getElementsByTagName("text").let { t -> List(t.length) { t.item(it).textContent } }
        assertTrue("<D3x> & \"上段\" (20)" in texts, "$texts")
        // A character XML has no place for is left out, and the file still reads.
        assertTrue("P1q (20)" in texts, "$texts")
        assertTrue("野外点" in texts && "n = 40" in texts)
        assertEquals(40, figure.marks.size)
        val circles = svg.getElementsByTagName("circle").length
        assertTrue(circles >= 20, "$circles")
        // Nothing of the net lies outside the sheet.
        for (m in figure.marks) assertTrue(hypot(m.at.x - 50, m.at.y - (figure.marks[0].at.y)) < 100 && m.at.y in 0.0..figure.height)
        assertTrue(drawn.levels.isNotEmpty() && drawn.levels.last() <= drawn.highest)
    }

    @Test
    fun noDirectionsAndOneAndAllTheSameStillDraw() {
        val one = NetData(Readings(listOf(Reading(1, Planes.Plane(120.0, 35.0), null, null)), 0, 0), false)
        val same = NetData(Readings(List(30) { Reading(it.toLong(), Planes.Plane(120.0, 35.0), null, null) }, 0, 0), false)
        val none = NetData(Readings(emptyList(), 3, 1), false)
        for (d in listOf(none, one, same)) for (kind in Stereonet.Density.entries) {
            val drawn = StereonetFigure.of(d, NetOptions(density = kind, means = true, axes = true, circles = true), words, width)
            parse(SvgPaper.of(drawn.figure, width))
            assertTrue("NaN" !in SvgPaper.of(drawn.figure, width))
        }
        assertEquals(100.0, StereonetFigure.of(same, NetOptions(density = Stereonet.Density.PERCENT), words, width).highest)
    }

    /** Ten thousand planes take a moment, not minutes, and can be stopped on the way. */
    @Test
    fun manyDirectionsAreDrawnInTime() {
        val many = data(10_000)
        val from = System.nanoTime()
        StereonetFigure.of(many, NetOptions(density = Stereonet.Density.KAMB, circles = true, means = true), words, width)
        val seconds = (System.nanoTime() - from) / 1e9
        assertTrue(seconds < 20, "took $seconds s")
        var looks = 0
        val stopped = runCatching { StereonetFigure.of(many, NetOptions(density = Stereonet.Density.KAMB), words, width) { if (++looks == 5) throw InterruptedException() } }
        assertTrue(stopped.exceptionOrNull() is InterruptedException)
    }
}
