package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class RingsTest {
    private fun g(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    @Test
    fun anAreaTurnedIntoLinesAndBackKeepsItsHoleAndTheIslandInIt() {
        // An outer ring with heights, a hole drawn the same way round as it, and an
        // island inside the hole: lines and back gives the very same shapes.
        val area = g(
            """{"type": "MultiPolygon", "coordinates": [
              [[[0, 0, 101.5], [10, 0, 102], [10, 10, 103], [0, 10, 104], [0, 0, 101.5]],
               [[2, 2], [8, 2], [8, 8], [2, 8], [2, 2]]],
              [[[4, 4], [6, 4], [6, 6], [4, 6], [4, 4]]]]}""",
        )
        val edges = Rings.edges(area)!!
        assertEquals("MultiLineString", edges.getValue("type").toString().trim('"'))
        val back = Rings.areas(edges)
        assertEquals(0, back.open)
        assertEquals(area, back.geometry)
    }

    @Test
    fun onlyClosedLinesBecomeAreas() {
        val lines = g(
            """{"type": "MultiLineString", "coordinates": [
              [[0, 0], [1, 0], [1, 1], [0, 0]],
              [[5, 5], [6, 5], [6, 6]],
              [[7, 7], [8, 8], [7, 7]],
              [[9, 9], [9.5, 9], [9.75, 9], [9, 9]]]}""",
        )
        // The open one and the one of three positions count as not closed; the one along
        // a straight line has no area and is just left out.
        val made = Rings.areas(lines)
        assertEquals(2, made.open)
        assertEquals(g("""{"type": "Polygon", "coordinates": [[[0, 0], [1, 0], [1, 1], [0, 0]]]}"""), made.geometry)
        // Two rings apart are two areas.
        val two = Rings.areas(g("""{"type": "MultiLineString", "coordinates": [[[0, 0], [1, 0], [0, 1], [0, 0]], [[3, 3], [4, 3], [3, 4], [3, 3]]]}"""))
        assertEquals("MultiPolygon", two.geometry!!.getValue("type").toString().trim('"'))
        assertNull(Rings.areas(g("""{"type": "LineString", "coordinates": [[0, 0], [1, 1]]}""")).geometry)
        assertNull(Rings.edges(g("""{"type": "Point", "coordinates": [0, 0]}""")))
    }
}
