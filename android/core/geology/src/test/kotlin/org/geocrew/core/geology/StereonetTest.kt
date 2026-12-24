package org.geocrew.core.geology

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes.Xy

/**
 * Against mplstereonet 0.6 (Joe Kington, Python), run on 2026-12-24 on the
 * same planes: sm.pole and sm.plane through each projection's transform, over
 * where it puts the rim; contouring's _exponential_kamb and _schmidt_count;
 * find_fisher_stats; fit_girdle.
 */
class StereonetTest {
    // Dip direction and dip.
    private val planes = listOf(120 to 35, 132 to 41, 118 to 28, 141 to 52, 305 to 20, 298 to 33, 287 to 15, 210 to 88).map { (d, a) -> Planes.Plane(d.toDouble(), a.toDouble()) }
    private val poles = planes.map(Planes::pole)

    private fun assertAt(expected: Pair<Double, Double>, p: Xy) {
        assertEquals(expected.first, p.x, 1e-8)
        assertEquals(expected.second, p.y, 1e-8)
    }

    @Test
    fun polesLieWhereAnotherProgramPutsThem() {
        val area = listOf(
            -0.368287886 to 0.21263111, -0.368055872 to 0.331398996, -0.302082176 to 0.160619942, -0.390147441 to 0.481791966,
            0.201163761 to -0.140856382, 0.354643275 to -0.188567174, 0.176526123 to -0.053969452, 0.491197644 to 0.850779277,
        )
        val angle = listOf(
            -0.273056761 to 0.157649394, -0.277850465 to 0.250177682, -0.22014356 to 0.117052407, -0.306940063 to 0.379039411,
            0.144438607 to -0.101137001, 0.261540992 to -0.139063812, 0.12589991 to -0.038491465, 0.482844387 to 0.836311011,
        )
        poles.forEachIndexed { i, p ->
            assertAt(area[i], Stereonet.place(p, Stereonet.Net.EQUAL_AREA))
            assertAt(angle[i], Stereonet.place(p, Stereonet.Net.EQUAL_ANGLE))
        }
    }

    @Test
    fun aPlaneIsTheCurveAnotherProgramDraws() {
        // The plane 120°∠35° at rakes of 0, 45, 90, 135 and 180 degrees from its strike to the south-west, as mplstereonet walks it.
        val area = listOf(-0.5 to -0.866025404, 0.124895666 to -0.760803053, 0.565524246 to -0.326505576, 0.721322604 to 0.272238707, 0.5 to 0.866025404)
        val angle = listOf(-0.5 to -0.866025404, 0.10534638 to -0.641718404, 0.45082429 to -0.260283525, 0.60841763 to 0.229626561, 0.5 to 0.866025404)
        for ((net, expected) in listOf(Stereonet.Net.EQUAL_AREA to area, Stereonet.Net.EQUAL_ANGLE to angle)) {
            val curve = Stereonet.greatCircle(planes[0], net, 45.0)
            assertEquals(5, curve.size)
            // Ours starts at the strike with the dip to its right, north-east.
            expected.reversed().zip(curve).forEach { (e, p) -> assertAt(e, p) }
        }
    }

    @Test
    fun aPlaceOnTheNetGoesBackToItsDirection() {
        for (net in Stereonet.Net.entries) for (p in listOf(Xy(0.3, -0.7), Xy(0.0, 0.0), Xy(-0.999, 0.01))) {
            assertAt(p.x to p.y, Stereonet.place(Stereonet.direction(p, net), net))
        }
        // Past the rim it is the other end of a line inside it.
        val v = Stereonet.direction(Xy(1.05, 0.0), Stereonet.Net.EQUAL_AREA)
        assertTrue(v[2] > 0)
        assertTrue(Stereonet.place(v, Stereonet.Net.EQUAL_AREA).x < -0.9)
    }

    @Test
    fun densitiesAreWhatAnotherProgramCounts() {
        val kamb = mapOf((300.0 to 55.0) to 5.328428171736322, (0.0 to 90.0) to 4.990668861336486, (120.0 to 70.0) to 4.419010693669331, (45.0 to 10.0) to 0.9474328300964073)
        for ((at, expected) in kamb) assertEquals(expected, Stereonet.densityAt(poles, Stereonet.line(at.first, at.second), Stereonet.Density.KAMB), 1e-4, "$at")
        val percent = mapOf((300.0 to 55.0) to 25.0, (0.0 to 90.0) to 0.0, (120.0 to 70.0) to 25.0, (45.0 to 10.0) to 0.0, (301.5 to 54.0) to 12.5)
        for ((at, expected) in percent) assertEquals(expected, Stereonet.densityAt(poles, Stereonet.line(at.first, at.second), Stereonet.Density.PERCENT), 1e-9, "$at")
    }

    /** A line near the rim counts on the other side of it too: the density there is the same at both ends. */
    @Test
    fun densityGoesRoundTheRim() {
        val level = listOf(Stereonet.line(90.0, 1.0), Stereonet.line(272.0, 2.0), Stereonet.line(268.0, 0.0))
        for (kind in Stereonet.Density.entries) {
            val east = Stereonet.densityAt(level, Stereonet.line(90.0, 0.0), kind)
            assertEquals(east, Stereonet.densityAt(level, Stereonet.line(270.0, 0.0), kind), 1e-9)
            assertTrue(east > 0)
        }
    }

    @Test
    fun meansAndAxesAreWhatAnotherProgramFinds() {
        val limb = NetGroup(null, 0, planes.take(4).mapIndexed { i, p -> Reading(i.toLong(), p, null, null) })
        val mean = assertNotNull(limb.meanPlane)
        // The mean pole plunges 51.39244979° toward 309.44058742°.
        assertEquals(90 - 51.39244979122841, mean.plane.dip, 1e-6)
        assertEquals(309.44058742183364 - 180, mean.plane.dipDirection!!, 1e-6)
        assertEquals(43.99798548884785, mean.k!!, 1e-6)
        assertEquals(14.006368603367632, mean.alpha95!!, 1e-6)
        // Lines with those poles' directions have the same mean, as a line.
        val lines = NetGroup(null, 0, planes.take(4).mapIndexed { i, p -> Reading(i.toLong(), null, Planes.lineOf(Planes.pole(p)), null) })
        assertEquals(51.39244979122841, lines.line!!.plunge, 1e-6)
        assertEquals(309.44058742183364, lines.line!!.trend, 1e-6)
        val fold = NetGroup(null, 0, planes.take(7).mapIndexed { i, p -> Reading(i.toLong(), p, null, null) })
        assertEquals(217.0778859451841, fold.axis.first!!.trend, 1e-5)
        assertEquals(2.419658695739926, fold.axis.first!!.plunge, 1e-5)
        // One limb alone has no axis, and says so.
        val alike = NetGroup(null, 0, listOf(120 to 35, 121 to 36, 119 to 34, 120 to 36).map { (d, a) -> Reading(1, Planes.Plane(d.toDouble(), a.toDouble()), null, null) })
        assertNull(alike.axis.first)
        assertEquals(Planes.NoAxis.ONE_LIMB, alike.axis.second)
    }

    @Test
    fun levelAndUprightPlanesHaveTheirPlaces() {
        for (net in Stereonet.Net.entries) {
            assertAt(0.0 to 0.0, Stereonet.place(Planes.pole(Planes.Plane(null, 0.0)), net))
            // A level plane goes round half the rim, an upright one straight across.
            for (p in Stereonet.greatCircle(Planes.Plane(null, 0.0), net)) assertEquals(1.0, hypot(p.x, p.y), 1e-9)
            for (p in Stereonet.greatCircle(Planes.Plane(90.0, 90.0), net)) assertEquals(0.0, p.x, 1e-9)
        }
    }

    @Test
    fun aCircleOfEqualValueComesOutRoundAndClosed() {
        // The distance from the middle, on a grid 0.1 apart: the line at 0.75 is a circle of that radius.
        val side = 21
        val grid = ValueGrid(-1.0, -1.0, 0.1, side, side, DoubleArray(side * side) { i -> hypot(-1 + (i % side) * 0.1, -1 + (i / side) * 0.1) })
        val lines = Isolines.at(grid, 0.75)
        assertEquals(1, lines.size)
        assertEquals(lines[0].first(), lines[0].last())
        for (p in lines[0]) assertEquals(0.75, hypot(p.x, p.y), 0.005)
        // Of one that goes out of a circle, what is inside, up to it.
        val cut = Isolines.withinCircle(listOf(Xy(-2.0, 0.5), Xy(2.0, 0.5)), 1.0).single()
        assertEquals(-Math.sqrt(0.75), cut.first().x, 1e-6)
        assertEquals(Math.sqrt(0.75), cut.last().x, 1e-6)
        val twice = Isolines.withinCircle(listOf(Xy(0.0, 0.0), Xy(2.0, 0.0), Xy(2.0, 0.2), Xy(0.0, 0.2)), 1.0)
        assertEquals(listOf(Xy(0.0, 0.0) to Xy(1.0, 0.0)), twice.take(1).map { it.first() to it.last() })
        assertEquals(2, twice.size)
        assertEquals(emptyList(), Isolines.withinCircle(listOf(Xy(-2.0, 1.5), Xy(2.0, 1.5)), 1.0))
    }

    @Test
    fun levelsAreRoundAndFew() {
        assertEquals(listOf(5.0, 10.0, 15.0, 20.0, 25.0), Isolines.levels(25.0, 1.0))
        assertEquals(listOf(2.0, 4.0), Isolines.levels(5.3, 2.0))
        assertEquals(emptyList(), Isolines.levels(0.5, 1.0))
        assertEquals(listOf(1.0, 2.0, 3.0), Isolines.levels(3.9, 1.0))
        assertEquals(listOf(0.1, 0.2, 0.3), Rounds.multiples(0.05, 0.35, 0.1))
    }

    @Test
    fun aMeanBetweenTwoLimbsStandsForNeither() {
        fun none(vararg planes: Pair<Int, Int>) = NetData(Readings(planes.mapIndexed { i, (d, a) -> Reading(i.toLong(), Planes.Plane(d.toDouble(), a.toDouble()), null, null) }, 0, 0), false).groups.single().meanIsNone
        // k is over 5 here: each limb's beds lie close together, and 30° off the upright mean.
        assertTrue(none(90 to 60, 92 to 58, 270 to 60, 268 to 62))
        assertTrue(none(90 to 30, 90 to 32, 270 to 30, 270 to 31))
        assertEquals(false, none(120 to 35, 132 to 41, 118 to 28, 141 to 52))
        // Upright beds that dip a little either way are of one set.
        assertEquals(false, none(90 to 85, 270 to 86, 91 to 88, 269 to 83))
        assertEquals(60.0, Planes.between(Planes.Plane(90.0, 60.0), Planes.Plane(270.0, 60.0)), 1e-9)
    }
}
