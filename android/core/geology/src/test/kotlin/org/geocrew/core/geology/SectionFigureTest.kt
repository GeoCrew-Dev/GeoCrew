package org.geocrew.core.geology

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.geocrew.core.project.Planes.Plane
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Xy

class SectionFigureTest {
    private val width: TextWidth = { t, s, _ -> t.length * 0.6 * s }
    private val words = SectionWords("高程（米）", "相对高差（米）", "比例尺", "剖面方向") { "${it.dipDirection}/${it.dip}" }

    private fun way(plane: Plane, azimuth: Double, slope: Double) = SectionFigure.into(plane, azimuth, slope).let { Math.toDegrees(Math.atan2(it.y, it.x)) }

    /** Angles down from the right, by hand: the apparent dip is atan(tan δ cos β), and a bed runs into the ground, not into the air. */
    @Test
    fun bedsRunIntoTheGroundAtTheirApparentDip() {
        assertEquals(30.0, way(Plane(90.0, 30.0), 90.0, 0.0), 1e-9)
        assertEquals(150.0, way(Plane(270.0, 30.0), 90.0, 0.0), 1e-9)
        // tan 45 × cos 60 = 0.5.
        assertEquals(Math.toDegrees(Math.atan(0.5)), way(Plane(150.0, 45.0), 90.0, 0.0), 1e-9)
        assertEquals(90.0, way(Plane(90.0, 90.0), 90.0, 20.0), 1e-9)
        assertEquals(90.0, abs(way(Plane(0.0, 90.0), 90.0, 0.0)), 1e-6)
        // Down a slope of 40° the way the beds dip 10°, they lie in the hill behind: up to the left.
        assertEquals(-170.0, way(Plane(90.0, 10.0), 90.0, -40.0), 1e-9)
        // Level beds going up: ahead, into the hill.
        assertEquals(0.0, way(Plane(null, 0.0), 90.0, 25.0), 1e-9)
    }

    private val legs = listOf(SectionLeg(1, "0-1", 70.0, 15.0, 40.0, 1203.0), SectionLeg(2, "1-2", 75.0, -30.0, 30.0), SectionLeg(3, "2-3", 60.0, 5.0, 50.0), SectionLeg(4, "3-4", 95.0, 25.0, 45.0))
    private val beds = listOf(
        SectionBed(1, "1", "0-1", 12.0, "页岩", null, Plane(65.0, 32.0)), SectionBed(2, "2", "0-1", 15.0, "灰岩", null, null), SectionBed(3, "3", "1-2", 5.0, "砂岩", null, Plane(68.0, 30.0)),
        SectionBed(4, "4", "1-2", 28.0, "???", null, Plane(65.0, 35.0)), SectionBed(5, "5", "2-3", 25.0, "白云岩", null, Plane(63.0, 38.0)), SectionBed(6, "6", "2-3", 26.0, "煤", null, null),
        SectionBed(7, "7", "3-4", 20.0, "砾岩", null, Plane(240.0, 80.0)), SectionBed(8, "8", "3-4", null, null, null, Plane(70.0, 90.0)),
    )

    @Test
    fun theGroundIsTrueToScaleBothWaysAndBedsDoNotLieOnOneAnother() {
        val s = MeasuredSection.of(legs, beds).first!!
        for (size in SectionFigure.Size.entries) for (unfolded in listOf(false, true)) {
            val scale = SectionFigure.scaleFor(s, unfolded, size)
            val f = SectionFigure.of(s, scale, unfolded, words, width, size)
            assertEquals(size.width, f.width, "$size $unfolded")
            val rings = f.patches.map { it.ring }
            // From the first bed's beginning to the last one's end, on the ground.
            val from = rings.first().first()
            val to = f.patches.last().ring.let { it[it.size / 2 - 1] }
            val end = s.stations.last()
            val across = if (unfolded) end.along else hypot(end.east, end.north)
            assertEquals(across * 1000 / scale, to.x - from.x, 1e-6)
            assertEquals(end.up * 1000 / scale, from.y - to.y, 1e-6)
            // Neighbours share their side, and the middle of one lies in no other.
            for ((a, b) in rings.zipWithNext()) assertTrue(hypot(a[a.size / 2].x - b.last().x, a[a.size / 2].y - b.last().y) < 1e-6)
            for ((i, r) in rings.withIndex()) {
                val m = Xy((r.first().x + r[r.size / 2].x) / 2, (r.first().y + r[r.size / 2].y) / 2)
                assertTrue(rings.withIndex().none { (j, o) -> j != i && Shapes.inAreas(m, listOf(listOf(o))) }, "$size $unfolded bed ${i + 1}")
            }
            val svg = SvgPaper.of(f, width)
            assertTrue("1:$scale" in svg && "高程（米）" in svg && ("剖面方向" in svg) == !unfolded)
        }
        assertTrue(SectionFigure.scaleFor(s, false) in SectionFigure.SCALES)
    }

    @Test
    fun awkwardSectionsAreDrawnAllTheSame() {
        // No beds; beds without an attitude; a cliff; back to where it began; a very long one.
        val sections = listOf(
            MeasuredSection.of(legs, emptyList()), MeasuredSection.of(legs, beds.map { SectionBed(it.id, it.name, it.leg, it.at, it.rock, null, null) }),
            MeasuredSection.of(listOf(SectionLeg(1, "0-1", 10.0, 90.0, 80.0)), listOf(SectionBed(1, "1", "0-1", 30.0, "砂岩", null, Plane(10.0, 5.0)))),
            MeasuredSection.of(listOf(SectionLeg(1, "0-1", 10.0, 0.0, 80.0), SectionLeg(2, "1-2", 190.0, 0.0, 80.0)), listOf(SectionBed(1, "1", "1-2", 30.0, "砂岩", null, Plane(10.0, 50.0)))),
            MeasuredSection.of(listOf(SectionLeg(1, "0-1", 10.0, 1.0, 900_000.0)), emptyList()),
        )
        for ((i, s) in sections.withIndex()) for (unfolded in listOf(false, true)) for (size in SectionFigure.Size.entries) {
            val section = s.first!!
            val svg = SvgPaper.of(SectionFigure.of(section, SectionFigure.scaleFor(section, unfolded, size), unfolded, words, width, size), width)
            assertTrue("NaN" !in svg && "Infinity" !in svg, "$i $unfolded $size")
        }
        assertEquals(true, sections[3].first!!.doubles)
    }
}
