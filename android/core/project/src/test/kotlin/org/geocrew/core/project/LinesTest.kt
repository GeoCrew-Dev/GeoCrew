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
}
