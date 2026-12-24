package org.geocrew.core.project

import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.Shapes.Xy

class NearestTest {
    private fun g(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    @Test
    fun theNearestIsMeasuredToALinesSegmentsAndIsNoughtInsideAnArea() {
        val shapes = listOf(
            // A line off the grid: from (0.3, 0.7) to (10.3, 5.7).
            g("""{"type": "LineString", "coordinates": [[0.3, 0.7], [10.3, 5.7]]}"""),
            // A square with a hole: 20..30 × 0..10, hole 24..26 × 4..6.
            g("""{"type": "Polygon", "coordinates": [[[20, 0], [30, 0], [30, 10], [20, 10], [20, 0]], [[24, 4], [26, 4], [26, 6], [24, 6], [24, 4]]]}"""),
            null,
            g("""{"type": "Point", "coordinates": [1e6, -1e6]}"""),
        )
        val near = Nearest(shapes)
        // From (5, 0): the foot on the line by hand, |(5 − 0.3, 0 − 0.7) × (10, 5)| / |(10, 5)| = |4.7·5 − (−0.7)·10| / √125 = 30.5 / √125.
        val (i, d) = near.of(Xy(5.0, 0.0))!!
        assertEquals(0, i)
        assertEquals(30.5 / sqrt(125.0), d, 1e-12)
        // Inside the square: 0. In its hole: to the hole's nearest edge, 0.5 from (25, 5.5) up to y = 6.
        assertEquals(1 to 0.0, near.of(Xy(21.0, 9.0)))
        assertEquals(1, near.of(Xy(25.0, 5.5))!!.first)
        assertEquals(0.5, near.of(Xy(25.0, 5.5))!!.second, 1e-12)
        // Past the line's end, to its end point.
        assertEquals(sqrt(0.3 * 0.3 + 1.7 * 1.7), near.of(Xy(0.0, -1.0))!!.second, 1e-12)
        // The far point is never measured: its box is much farther than the nearest found.
        near.of(Xy(5.0, 0.0))
        assertEquals(1, near.measured, "only the line: the square's box is 15 off and the point's 1.4 million, both past 2.7")
        assertNull(Nearest(listOf(null, g("""{"type": "Point", "coordinates": []}"""))).of(Xy(0.0, 0.0)))
    }

    /** From one shape to another by their closest places, against the least over ten thousand places on each edge; and what is itself left out. */
    @Test
    fun aShapeIsMeasuredFromItsClosestPlace() {
        val area = """{"type": "Polygon", "coordinates": [[[20, 0], [30, 0], [30, 10], [20, 10], [20, 0]], [[24, 4], [27, 4], [27, 7], [24, 7], [24, 4]]]}"""
        val bent = """{"type": "LineString", "coordinates": [[0, 0], [10, 1], [4, 9]]}"""
        val near = Nearest(listOf(g(bent), g(area)))
        fun to(s: String, skip: Int = Nearest.NONE) = near.of(g(s), skip)
        // Crossing it far from any corner, or lying in the area, or the area lying in it: no distance.
        assertEquals(0 to 0.0, to("""{"type": "LineString", "coordinates": [[5, -20], [5, 20]]}"""))
        assertEquals(1 to 0.0, to("""{"type": "LineString", "coordinates": [[21, 1], [22, 2]]}"""))
        assertEquals(1 to 0.0, to("""{"type": "Polygon", "coordinates": [[[15, -5], [35, -5], [35, 15], [15, 15], [15, -5]]]}"""))
        // In the hole: 0.5 to its edge. Of two parts the nearer.
        assertEquals(0.5, to("""{"type": "LineString", "coordinates": [[25, 4.5], [25.5, 6]]}""")!!.second, 1e-12)
        assertEquals(1 to 2.0, to("""{"type": "MultiPoint", "coordinates": [[100, 100], [32, 5]]}"""))
        // By their places: the corner (12, 6) of this one to the edge from (10, 1) to (4, 9), whose nearest place lies on it.
        val other = listOf(Xy(12.0, 6.0), Xy(14.0, 14.0), Xy(13.0, 15.0))
        fun places(line: List<Xy>) = line.zipWithNext().flatMap { (a, b) -> List(2001) { t -> Xy(a.x + (b.x - a.x) * t / 2000, a.y + (b.y - a.y) * t / 2000) } }
        val mine = listOf(Xy(0.0, 0.0), Xy(10.0, 1.0), Xy(4.0, 9.0))
        val least = places(other).filter { it.y < 7 }.minOf { p -> places(mine).minOf { q -> kotlin.math.hypot(p.x - q.x, p.y - q.y) } }
        val (i, d) = to("""{"type": "LineString", "coordinates": [[12, 6], [14, 14], [13, 15]]}""")!!
        assertEquals(0, i)
        assertEquals(least, d, 1e-5)
        // Itself left out, the nearest other one; alone, none.
        assertEquals(1, to(bent, skip = 0)!!.first)
        assertEquals(10.0, to(bent, skip = 0)!!.second, 1e-12)
        assertNull(Nearest(listOf(g(bent))).of(g(bent), 0))
        assertNull(near.of(null))
    }

    @Test
    fun onATieTheFirstGiven() {
        val shapes = listOf(
            g("""{"type": "Point", "coordinates": [3, 0]}"""),
            g("""{"type": "Point", "coordinates": [-3, 0]}"""),
            g("""{"type": "Point", "coordinates": [0, 3]}"""),
        )
        assertEquals(0 to 3.0, Nearest(shapes).of(Xy(0.0, 0.0)))
        assertEquals(0 to 3.0, Nearest(shapes.drop(1) + shapes.take(1)).of(Xy(0.0, 0.0)), "now the one at −3 comes first")
    }
}
