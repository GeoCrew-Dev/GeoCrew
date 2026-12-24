package org.geocrew.core.geology

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes.Xy
import org.junit.Test

class OutcropsTest {
    private val around = Outcrops.Around(500.0, 10.0)
    private fun lines(direction: Double?, dip: Double, ground: (Xy) -> Double) =
        Outcrops.lines(Planes.Plane(direction, dip), ground(Xy(0.0, 0.0)), around, DoubleArray(around.places.size) { ground(around.places[it]) })

    @Test
    fun onLevelGroundABedRunsAlongItsStrike() {
        // Dipping to 90°, it strikes north: the line x = 0, from one side of the circle to the other.
        val line = lines(90.0, 35.0) { 200.0 }.single()
        assertTrue(line.all { abs(it.x) < 1e-9 })
        assertEquals(1000.0, line.maxOf { it.y } - line.minOf { it.y }, 20.0)
        // With heights 85 m apart it still goes the whole 100 m to either side, not only to the last of them.
        val wide = Outcrops.Around(100.0, 85.0)
        val all = Outcrops.lines(Planes.Plane(90.0, 35.0), 200.0, wide, DoubleArray(wide.places.size) { 200.0 }).single()
        assertEquals(200.0, all.maxOf { it.y } - all.minOf { it.y }, 1e-6)
        // An upright one runs straight on over any ground.
        assertTrue(lines(90.0, 90.0) { 200 + it.y / 3 + 50 * Math.sin(it.x / 40) }.single().all { abs(it.x) < 1e-6 })
    }

    @Test
    fun aValleyBendsItsLineTheWayTheRuleOfVsSays() {
        // A valley running north along x = 0, sides rising 1 in 5, its floor falling north 1 in 10. A bed dipping 30° south, upstream: z = y tan 30... down to the south.
        // Along the ground 200 + |x| / 5 - y / 10 = 200 + y tan 30°, so y = |x| / 5 / (tan 30° + 0.1): the sides lie downstream, the V points up the valley.
        val t = tan(Math.toRadians(30.0))
        val line = lines(180.0, 30.0) { 200 + abs(it.x) / 5 - it.y / 10 }.single()
        for (p in line) assertEquals(abs(p.x) / 5 / (t + 0.1), p.y, 0.6, "at ${p.x}")
        assertTrue(line.minOf { it.x } < -450 && line.maxOf { it.x } > 450)
        // One dipping north steeper than the floor falls: y = -|x| / 5 / (tan 30° - 0.1), the V down the valley.
        for (p in lines(0.0, 30.0) { 200 + abs(it.x) / 5 - it.y / 10 }.single()) assertEquals(-abs(p.x) / 5 / (t - 0.1), p.y, 0.6, "at ${p.x}")
    }

    @Test
    fun levelBedsFollowTheContourAndMissingHeightsBreakTheLine() {
        // On a cone the contour through a place 100 m from its top is a circle of 100 m round the top.
        val ring = lines(null, 0.0) { 900 - hypot(it.x - 100, it.y) }.single()
        assertEquals(ring.first(), ring.last())
        for (p in ring) assertEquals(100.0, hypot(p.x - 100, p.y), 0.3)
        // No heights between y = 100 and 200: the line stops there and goes on after.
        val broken = lines(90.0, 35.0) { if (it.y in 100.0..200.0) Double.NaN else 200.0 }
        assertEquals(2, broken.size)
        assertTrue(broken.flatten().none { it.y > 90.001 && it.y < 209.999 })
    }

    @Test
    fun threePlacesGiveTheirPlane() {
        // z = 100 - x tan 40°: down to the east.
        val t = tan(Math.toRadians(40.0))
        fun at(x: Double, y: Double, z: Double = 100 - x * t) = doubleArrayOf(x, y, z)
        val three = assertNotNull(PlaneThrough.of(listOf(at(0.0, 0.0), at(80.0, 10.0), at(20.0, 90.0))))
        assertEquals(90.0, three.plane.dipDirection!!, 1e-6)
        assertEquals(40.0, three.plane.dip, 1e-6)
        assertEquals(0.0, three.off, 1e-9)
        // A textbook's kind of three boreholes: A (0, 0, 100), B (300, 0, 40), C (0, 400, 60). Slopes -0.2 east and -0.1 north:
        // tan dip = sqrt(0.05), 12.604°, to atan2(0.2, 0.1) = 63.435°.
        val holes = assertNotNull(PlaneThrough.of(listOf(doubleArrayOf(0.0, 0.0, 100.0), doubleArrayOf(300.0, 0.0, 40.0), doubleArrayOf(0.0, 400.0, 60.0)))).plane
        assertEquals(Math.toDegrees(Math.atan(sqrt(0.05))), holes.dip, 1e-9)
        assertEquals(63.4349488, holes.dipDirection!!, 1e-6)
        // Upright, level, and a fourth off the plane of the others by a metre each way.
        assertEquals(90.0, assertNotNull(PlaneThrough.of(listOf(at(0.0, 0.0, 0.0), at(0.0, 50.0, 0.0), at(0.0, 20.0, 40.0)))).plane.dip, 1e-9)
        assertNull(assertNotNull(PlaneThrough.of(listOf(at(0.0, 0.0, 5.0), at(9.0, 0.0, 5.0), at(0.0, 9.0, 5.0)))).plane.dipDirection)
        val four = assertNotNull(PlaneThrough.of(listOf(at(0.0, 0.0, 1.0), at(100.0, 0.0, -1.0), at(100.0, 100.0, 1.0), at(0.0, 100.0, -1.0))))
        assertEquals(0.0, four.plane.dip, 1e-9)
        assertEquals(1.0, four.off, 1e-9)
    }

    @Test
    fun placesInALineGiveNone() {
        assertNull(PlaneThrough.of(listOf(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(100.0, 0.0, 10.0))))
        assertNull(PlaneThrough.of(listOf(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(100.0, 0.5, 10.0), doubleArrayOf(200.0, 0.0, 20.0))))
        assertNull(PlaneThrough.of(List(4) { doubleArrayOf(3.0, 4.0, 5.0) }))
    }
}
