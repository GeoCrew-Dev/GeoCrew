package org.geocrew.core.project

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Xy

class HullsTest {
    private fun area(ring: List<Xy>): Double {
        var s = 0.0
        for (i in 0 until ring.size - 1) s += (ring[i].x - ring[0].x) * (ring[i + 1].y - ring[0].y) - (ring[i + 1].x - ring[0].x) * (ring[i].y - ring[0].y)
        return abs(s) / 2
    }

    @Test
    fun theHullKeepsOnlyCornersFarFromZero() {
        // A 10 m square in a zone's metres, with a point inside, one on an edge and a corner twice.
        val x = 500000.0
        val y = 3300000.0
        val points = listOf(Xy(x, y), Xy(x + 10, y), Xy(x + 10, y + 10), Xy(x, y + 10), Xy(x + 5, y + 5), Xy(x + 5, y), Xy(x, y))
        val ring = Hulls.convex(points)!!
        assertEquals(5, ring.size, "four corners, closed")
        assertEquals(ring.first(), ring.last())
        assertEquals(100.0, area(ring), 1e-6)
        assertEquals(listOf(Xy(x, y), Xy(x + 10, y), Xy(x + 10, y + 10), Xy(x, y + 10), Xy(x, y)), Hulls.box(points))
    }

    @Test
    fun theSmallestRectangleLiesAlongAnEdgeAtWhateverAngle() {
        // A 4 by 2 rectangle turned 30°, with points inside: its box along the axes is larger; the
        // smallest rectangle is the rectangle itself, area 8.
        val a = PI / 6
        fun at(u: Double, v: Double) = Xy(u * cos(a) - v * sin(a) + 1000, u * sin(a) + v * cos(a) - 2000)
        val points = listOf(at(0.0, 0.0), at(4.0, 0.0), at(4.0, 2.0), at(0.0, 2.0), at(1.0, 1.0), at(3.5, 0.2))
        val ring = Hulls.rotated(points)!!
        assertEquals(8.0, area(ring), 1e-9)
        for (corner in listOf(at(0.0, 0.0), at(4.0, 0.0), at(4.0, 2.0), at(0.0, 2.0))) {
            assertTrue(ring.any { abs(it.x - corner.x) < 1e-9 && abs(it.y - corner.y) < 1e-9 }, "$corner")
        }
        assertTrue(area(Hulls.box(points)!!) > 8.0)
    }

    @Test
    fun theSmallestCircleGoesThroughTwoOrThreeOfThePoints() {
        // An equilateral triangle of side 2: centre (1, √3/3), radius 2/√3.
        val c = Hulls.smallestCircle(listOf(Xy(0.0, 0.0), Xy(2.0, 0.0), Xy(1.0, sqrt(3.0))))!!
        assertEquals(1.0, c.centre.x, 1e-12)
        assertEquals(sqrt(3.0) / 3, c.centre.y, 1e-12)
        assertEquals(2 / sqrt(3.0), c.radius, 1e-12)
        // A flat triangle: the circle on its long side holds the third point; not the one through all three.
        val flat = Hulls.smallestCircle(listOf(Xy(0.0, 0.0), Xy(2.0, 0.5), Xy(4.0, 0.0)))!!
        assertEquals(Xy(2.0, 0.0), flat.centre)
        assertEquals(2.0, flat.radius, 1e-12)
        // Points on one line: the circle on the two ends, but no box, hull or rectangle.
        val line = listOf(Xy(0.0, 0.0), Xy(1.0, 1.0), Xy(3.0, 3.0))
        assertEquals(sqrt(18.0) / 2, Hulls.smallestCircle(line)!!.radius, 1e-12)
        assertNull(Hulls.box(line))
        assertNull(Hulls.convex(line))
        assertNull(Hulls.rotated(line))
        assertNull(Hulls.smallestCircle(listOf(Xy(5.0, 5.0), Xy(5.0, 5.0))))
        val ring = Hulls.ring(Hulls.Circle(Xy(10.0, 0.0), 2.0), 4)
        assertEquals(5, ring.size)
        assertEquals(12.0, ring[0].x, 1e-12)
        assertEquals(2.0, ring[1].y, 1e-12)
    }
}

class MoveTest {
    @Test
    fun aMoveTurnsClockwiseScalesAboutItsPointAndKeepsTheHeight() {
        // Turned 90° clockwise about (100, 100): a point 10 m east of it goes 10 m south; twice as large, 20 m.
        val m = Move(east = 5.0, north = -3.0, degrees = 90.0, scale = 2.0, about = Xy(100.0, 100.0))
        val p = m.at(110.0, 100.0)
        assertEquals(100.0 + 5.0, p.x, 1e-12)
        assertEquals(100.0 - 20.0 - 3.0, p.y, 1e-12)
        val g = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"type": "LineString", "coordinates": [[100, 110, 55.5], ["x", 1]]}""",
        ) as kotlinx.serialization.json.JsonObject
        val moved = m.of(g)!!
        // 10 m north turns to 10 m east, times two: (120, 100), then moved.
        assertEquals(
            """[[125.0,97.0,55.5],["x",1]]""",
            moved.getValue("coordinates").toString(),
            "the height kept; a position that is not numbers as it was",
        )
        assertNull(m.of(null))
    }
}
