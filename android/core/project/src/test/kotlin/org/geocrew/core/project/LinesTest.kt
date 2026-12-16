package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.project.Shapes.Xy

class LinesTest {
    private fun g(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    private fun coordinates(g: JsonObject?): List<List<Double>> =
        g!!.getValue("coordinates").jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }

    @Test
    fun anOpenLineIsCutAtItsCornersAndKeepsItsEnds() {
        // Worked by hand: a quarter and three quarters along each of the two segments.
        val once = Lines.smooth(g("""{"type": "LineString", "coordinates": [[0, 0], [1, 0], [1, 1]]}"""), 1)
        assertEquals(
            listOf(listOf(0.0, 0.0), listOf(0.25, 0.0), listOf(0.75, 0.0), listOf(1.0, 0.25), listOf(1.0, 0.75), listOf(1.0, 1.0)),
            coordinates(once),
        )
        // Two points: nothing to cut.
        val two = g("""{"type": "LineString", "coordinates": [[114.00013, 30.00027], [114.00213, 30.00027]]}""")
        assertEquals(coordinates(two), coordinates(Lines.smooth(two, 3)))
        // A point stays as it is.
        val point = g("""{"type": "Point", "coordinates": [1, 2]}""")
        assertEquals(point, Lines.smooth(point, 2))
    }

    @Test
    fun aSmoothedAreaKeepsItsHoleAsAHole() {
        val area = g(
            """{"type": "Polygon", "coordinates": [
                [[114.3001, 30.6002], [114.3014, 30.6002], [114.3014, 30.6015], [114.3001, 30.6015], [114.3001, 30.6002]],
                [[114.3005, 30.6006], [114.3010, 30.6006], [114.3010, 30.6011], [114.3005, 30.6011], [114.3005, 30.6006]]]}""",
        )
        val smooth = Lines.smooth(area, 2)!!
        val rings = Shapes.areas(smooth).single()
        assertEquals(2, rings.size, "the hole is still there")
        assertTrue(rings.all { it.first() == it.last() }, "both rings closed")
        assertEquals(4 * 4 + 1, rings[0].size, "each time doubles the corners")
        assertFalse(Shapes.inArea(Xy(114.30075, 30.60085), smooth), "the middle of the hole is still out")
        assertTrue(Shapes.inArea(Xy(114.3003, 30.6008), smooth))
    }

    @Test
    fun pointsGoInOnTheSegmentInTheLinesOwnCoordinatesWithItsHeight() {
        // 0.002 degrees of longitude, said by its metric twin to be 250.7 m: two points put in, a third and two thirds along.
        val own = g("""{"type": "LineString", "coordinates": [[114.00013, 30.00027, 100], [114.00213, 30.00087, 160]]}""")
        val metric = g("""{"type": "LineString", "coordinates": [[0, 0], [250.7, 0]]}""")
        val made = coordinates(Lines.densify(own, metric, 100.0))
        assertEquals(4, made.size)
        assertEquals(114.00013 + 0.002 / 3, made[1][0], 1e-12)
        assertEquals(30.00027 + 0.0006 / 3, made[1][1], 1e-12)
        assertEquals(120.0, made[1][2], 1e-9, "the height along too")
        assertEquals(140.0, made[2][2], 1e-9)
        assertEquals(listOf(114.00213, 30.00087, 160.0), made[3], "the line's own end kept")
        // Exactly three pieces of 100 m: two points; one of 100 m or less: none.
        assertEquals(2L, Lines.between(doubleArrayOf(0.0, 0.0), doubleArrayOf(0.0, 300.0), 100.0))
        assertEquals(0L, Lines.between(doubleArrayOf(0.0, 0.0), doubleArrayOf(100.0, 0.0), 100.0))
        assertEquals(0L, Lines.between(doubleArrayOf(0.0, 0.0), doubleArrayOf(1e-9, 0.0), 0.001))
        assertEquals(11L, Lines.added(g("""{"type": "LineString", "coordinates": [[0, 0], [250.7, 0], [250.7, 1000]]}"""), 100.0))
    }

    @Test
    fun aLineWhoseMetricTwinDoesNotMatchStaysAsItIs() {
        val own = g("""{"type": "MultiLineString", "coordinates": [[[0, 0], [1, 0]], [[5, 5], [6, 6], [7, 7]]]}""")
        val metric = g("""{"type": "MultiLineString", "coordinates": [[[0, 0], [1000, 0]], [[0, 0], [1000, 0]]]}""")
        val made = Lines.densify(own, metric, 300.0)!!.getValue("coordinates").jsonArray
        assertEquals(5, made[0].jsonArray.size, "the first part densified: three points put in")
        assertEquals(3, made[1].jsonArray.size, "the second part's twin has two points, not three")
        // A huge line by a tiny length: counted, not made.
        assertEquals(9_999_999_999L, Lines.added(g("""{"type": "LineString", "coordinates": [[0, 0], [10000000, 0]]}"""), 0.001))
    }

    // Each pass of Chaikin's corner cutting puts a point a quarter and three quarters along each segment, by hand:
    // (0,0) (4,0) (4,4) gives (0,0) (1,0) (3,0) (4,1) (4,3) (4,4).
    @Test
    fun smoothingCutsEachCornerAQuarterAlongBothSegments() {
        val got = Lines.smoothed(listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(4.0, 0.0), doubleArrayOf(4.0, 4.0)), 1, closed = false)
        assertEquals(listOf(listOf(0.0, 0.0), listOf(1.0, 0.0), listOf(3.0, 0.0), listOf(4.0, 1.0), listOf(4.0, 3.0), listOf(4.0, 4.0)), got.map { it.toList() })
    }

    // A 4 × 4 square cut once loses a 1 × 1 / 2 triangle at each corner: 16 − 4 × 0.5 = 14 by the shoelace formula, and the ring stays closed.
    @Test
    fun smoothingARingKeepsItClosedAndCutsEveryCornerItsStartToo() {
        val square = listOf(0.0 to 0.0, 4.0 to 0.0, 4.0 to 4.0, 0.0 to 4.0, 0.0 to 0.0).map { doubleArrayOf(it.first, it.second) }
        val got = Lines.smoothed(square, 1, closed = true)
        assertEquals(9, got.size)
        assertEquals(got.first().toList(), got.last().toList())
        assertEquals(listOf(1.0, 0.0), got.first().toList(), "the corner at the start is cut too")
        val shoelace = got.zipWithNext().sumOf { (a, b) -> a[0] * b[1] - b[0] * a[1] } / 2
        assertEquals(14.0, shoelace, 1e-12)
    }

    // Ugly: an outlier a thousand kilometres off, a nanometre step, a repeated point and a point with a height among flat ones.
    // An open line of n points becomes 2(n − 1) + 2 points each pass: 5 → 10 → 20.
    @Test
    fun smoothingAnUglyLineKeepsItsEndsAndEveryPointOnItsSegment() {
        val line = listOf(
            doubleArrayOf(0.0, 0.0), doubleArrayOf(1e-9, 0.0), doubleArrayOf(1e-9, 0.0),
            doubleArrayOf(1e6, 1e6, 250.0), doubleArrayOf(1e6 + 1, 1e6),
        )
        val once = Lines.smoothed(line, 1, closed = false)
        assertEquals(10, once.size)
        assertEquals(20, Lines.smoothed(line, 2, closed = false).size)
        assertEquals(listOf(0.0, 0.0), once.first().toList())
        assertEquals(listOf(1e6 + 1, 1e6), once.last().toList())
        assertTrue(once.all { p -> p.all { it.isFinite() } }, "the repeated point gives no NaN")
        assertEquals(listOf(2.5e-10, 0.0), once[1].toList())
        // From the repeated point to the outlier: a quarter of the way is 250 km east and north; the height is dropped, as one end has none.
        assertEquals(1e-9 + (1e6 - 1e-9) / 4, once[5][0], 1e-6)
        assertEquals(2, once[5].size)
    }

    @Test
    fun aLineTooShortToSmoothOrNoPassLeavesItAsItIs() {
        val two = listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(1.0, 1.0))
        assertEquals(two.map { it.toList() }, Lines.smoothed(two, 3, closed = false).map { it.toList() })
        val flat = listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(1.0, 0.0), doubleArrayOf(0.0, 0.0))
        assertEquals(flat.map { it.toList() }, Lines.smoothed(flat, 2, closed = true).map { it.toList() }, "two corners make no ring")
        val square = listOf(0.0 to 0.0, 4.0 to 0.0, 4.0 to 4.0, 0.0 to 4.0, 0.0 to 0.0).map { doubleArrayOf(it.first, it.second) }
        assertEquals(square.map { it.toList() }, Lines.smoothed(square, 0, closed = true).map { it.toList() })
        assertEquals(emptyList(), Lines.smoothed(emptyList(), 2, closed = false))
    }
}
