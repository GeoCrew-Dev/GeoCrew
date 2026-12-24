package org.geocrew.core.geology

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes.Xy

class CutSectionTest {
    // East 100, then north 50.
    private val bent = CutLine(listOf(Xy(0.0, 0.0), Xy(100.0, 0.0), Xy(100.0, 0.0), Xy(100.0, 50.0)))
    private val straight = CutLine(listOf(Xy(0.0, 0.0), Xy(100.0, 0.0)))

    @Test
    fun aLineKnowsItsWayAndItsPlaces() {
        assertEquals(150.0, bent.length)
        assertEquals(3, bent.points.size)
        assertEquals(90.0, bent.azimuth(20.0), 1e-9)
        assertEquals(0.0, bent.azimuth(100.0), 1e-9)
        assertEquals(0.0, bent.azimuth(150.0), 1e-9)
        assertEquals(Xy(100.0, 25.0), bent.at(125.0))
    }

    @Test
    fun whatComesAcrossIsMetOnce() {
        assertEquals(listOf(30.0), straight.crossings(listOf(Xy(30.0, -5.0), Xy(30.0, 0.0), Xy(35.0, 9.0))))
        // Over the bend itself, and there and back.
        assertEquals(listOf(100.0), bent.crossings(listOf(Xy(90.0, 10.0), Xy(110.0, -10.0))))
        assertEquals(listOf(20.0, 40.0), straight.crossings(listOf(Xy(20.0, 5.0), Xy(20.0, -5.0), Xy(40.0, -5.0), Xy(40.0, 5.0))))
        assertTrue(straight.crossings(listOf(Xy(10.0, 0.0), Xy(50.0, 0.0))).isEmpty())
        assertTrue(straight.crossings(listOf(Xy(10.0, 1.0), Xy(50.0, 4.0))).isEmpty())
    }

    @Test
    fun anAreaWithAHoleIsTwoStretches() {
        fun box(a: Double, b: Double, half: Double) = listOf(Xy(a, -half), Xy(b, -half), Xy(b, half), Xy(a, half), Xy(a, -half))
        assertEquals(listOf(10.0..30.0, 40.0..60.0), straight.inside(listOf(box(10.0, 60.0, 9.0), box(30.0, 40.0, 3.0))))
        // The whole line inside, over its bend: one stretch.
        assertEquals(listOf(0.0..150.0), bent.inside(listOf(box(-10.0, 200.0, 80.0))))
        // An edge along the line.
        assertEquals(1, straight.inside(listOf(listOf(Xy(20.0, 0.0), Xy(50.0, 0.0), Xy(50.0, 10.0), Xy(20.0, 10.0)))).size + straight.inside(listOf(listOf(Xy(20.0, 0.0), Xy(50.0, 0.0), Xy(50.0, -10.0), Xy(20.0, -10.0)))).size)
    }

    @Test
    fun anAttitudeIsTakenAlongItsStrike() {
        // Beds that strike north-east, measured 20 north of the line: they reach it 20 further west.
        val (at, away) = assertNotNull(straight.taken(Xy(50.0, 20.0), 45.0, 100.0))
        assertEquals(30.0, at, 1e-9)
        assertEquals(20 * Math.sqrt(2.0), away, 1e-9)
        assertEquals(50.0, straight.taken(Xy(50.0, 20.0), null, 100.0)!!.first, 1e-9)
        assertNull(straight.taken(Xy(50.0, 20.0), 45.0, 28.0))
        assertNull(straight.taken(Xy(50.0, 20.0), 90.0, 1000.0))
    }

    private fun section(ground: List<Pair<Double, Double?>>, vararg units: Triple<String, Double, Double>, attitudes: List<CutAttitude> = emptyList(), faults: List<CutBoundary> = emptyList()) =
        CutSection.of(straight, ground, units.mapIndexed { i, (n, a, b) -> CutUnit(n, n, a, b, i + 1L) }, faults, attitudes)

    @Test
    fun aSmallBodyDrawnOnALargeUnitIsNotLostUnderIt() {
        // No hole was cut in the granite for the dyke, nor for the lens; neighbours drawn a hair over each other are not worth a word.
        val s = section(listOf(0.0 to 10.0, 100.0 to 10.0), Triple("花岗岩", 0.0, 80.0), Triple("岩脉", 20.0, 22.0), Triple("砂岩", 79.995, 100.0))
        assertEquals(listOf("花岗岩 0.0", "岩脉 20.0", "花岗岩 22.0", "砂岩 79.995"), s.units.map { "${it.name} ${it.from}" })
        assertEquals(listOf(Triple(20.0, 22.0, listOf("花岗岩"))), s.problems.map { Triple(it.from, it.to, it.hidden) })
        // An area far off is told so by its extent.
        assertEquals(emptyList(), straight.inside(listOf(listOf(Xy(5000.0, 5000.0), Xy(6000.0, 5000.0), Xy(6000.0, 6000.0), Xy(5000.0, 5000.0)))))
    }

    @Test
    fun whatIsMissingOrTwiceIsSaid() {
        val s = section(listOf(0.0 to 10.0, 50.0 to 20.0, 60.0 to null, 70.0 to null, 80.0 to 30.0, 100.0 to 0.0), Triple("灰岩", 0.0, 40.0), Triple("砂岩", 30.0, 60.0), Triple("页岩", 70.0, 100.0))
        assertEquals(
            listOf(Triple("TWO_UNITS", 30.0, 40.0), Triple("NO_HEIGHT", 50.0, 80.0), Triple("NO_UNIT", 60.0, 70.0)),
            s.problems.map { Triple(it.kind.name, it.from, it.to) },
        )
        // Of two, the shorter is drawn, and the other named as hidden.
        assertEquals(listOf(0.0 to 30.0, 30.0 to 60.0, 70.0 to 100.0), s.units.map { it.from to it.to })
        assertEquals(listOf("灰岩"), s.problems.first().hidden)
        assertEquals(15.0, s.height(25.0))
        assertNull(s.height(55.0))
        assertEquals(15.0, s.height(90.0))
        assertNull(s.height(101.0))
    }

    private val words = CutWords("高程（米）", "水平", "垂直", "方向", "A" to "A′") { "${it.dipDirection?.toInt()}∠${it.dip.toInt()}" }
    private val measure = { t: String, size: Double, _: Boolean -> t.length * size * 0.8 }
    private fun svg(f: Figure) = SvgPaper(f.width, f.height, measure).also { f.draw(it) }.text()

    @Test
    fun theFigureHasTheGroundTheUnitsAndTrueNumbers() {
        val level = listOf(0.0 to 100.0, 100.0 to 100.0)
        val beds = CutAttitude(50.0, 3.0, Planes.Plane(90.0, 30.0), 7)
        val s = section(level, Triple("灰岩", 0.0, 50.0), Triple("砂岩", 50.0, 100.0), attitudes = listOf(beds), faults = listOf(CutBoundary("F1", 80.0, Planes.Plane(270.0, 60.0), 9)))
        val f = assertNotNull(CutFigure.of(s, 500, 5, words, measure))
        val text = svg(f)
        for (t in listOf("90∠30", "F1", "灰岩", "砂岩", "A′", "水平 1:500", "垂直 1:100", "方向 90° →")) assertTrue(t in text, t)
        // The line between the two dips to the right, five times as steep: tan is 5 tan 30.
        val second = f.patches[1].ring
        val (top, foot) = second.first() to second.last()
        assertEquals(5 * Math.tan(Math.toRadians(30.0)), (foot.y - top.y) / (foot.x - top.x), 1e-6)
        assertEquals(1L, f.patchAt(Xy((f.patches[0].ring[0].x + top.x) / 2, top.y + 2.0))?.ids?.single())
        assertNull(CutFigure.of(section(listOf(0.0 to null, 100.0 to null)), 500, 1, words, measure))
    }

    @Test
    fun aPageHoldsTheWholeLine() {
        for (length in listOf(3.0, 80.0, 1234.0, 60_000.0, 900_000.0)) for (size in SectionFigure.Size.entries) {
            val line = CutLine(listOf(Xy(0.0, 0.0), Xy(length, 0.0)))
            val f = assertNotNull(CutFigure.of(CutSection.of(line, listOf(0.0 to 0.0, length to length / 20), emptyList(), emptyList(), emptyList()), CutFigure.scaleFor(length, size), 1, words, measure, size))
            assertEquals(size.width, f.width, "$length $size")
        }
    }
}
