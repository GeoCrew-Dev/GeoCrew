package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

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

    @Test
    fun twoClosedLinesSideBySideAreTwoAreasWhicheverSideTheyShare() {
        // A large square and small ones that share part of its left side and of its bottom, each drawn starting along it.
        for (small in listOf("[[0, 2], [0, 5], [-3, 5], [-3, 2], [0, 2]]", "[[2, 0], [5, 0], [5, -3], [2, -3], [2, 0]]", "[[10, 2], [10, 5], [13, 5], [13, 2], [10, 2]]")) {
            val lines = Json.parseToJsonElement("""{"type": "MultiLineString", "coordinates": [[[0, 0], [10, 0], [10, 10], [0, 10], [0, 0]], $small]}""").jsonObject
            val made = Rings.areas(lines).geometry!!
            assertEquals("MultiPolygon", made["type"]!!.jsonPrimitive.content, "beside it, not a hole in it: $small")
            assertEquals(listOf(1, 1), Shapes.areas(made).map { it.size })
        }
    }
}
