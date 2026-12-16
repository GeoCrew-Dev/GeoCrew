package org.geocrew.core.project

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PartsTest {
    private fun g(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun aMultiPolygonComesApartIntoAreasThatKeepTheirHolesAndHeights() {
        // Two areas, the first with a hole, heights on one; an empty third area; one far away.
        val parts = Parts.single(
            g(
                """{"type": "MultiPolygon", "coordinates": [
                [[[0, 0, 5], [10, 0, 5], [10, 10, 5], [0, 0, 5]], [[1, 1, 5], [2, 1, 5], [2, 2, 5], [1, 1, 5]]],
                [],
                [[[1e7, 1e7], [1e7, 1.0000001e7], [1.0000001e7, 1e7], [1e7, 1e7]]]]}""",
            ),
        )
        assertEquals(2, parts.size, "the empty area is dropped")
        assertEquals(g("""{"type": "Polygon", "coordinates": [[[0, 0, 5], [10, 0, 5], [10, 10, 5], [0, 0, 5]], [[1, 1, 5], [2, 1, 5], [2, 2, 5], [1, 1, 5]]]}"""), parts[0])
        assertEquals(g("""{"type": "Polygon", "coordinates": [[[1e7, 1e7], [1e7, 1.0000001e7], [1.0000001e7, 1e7], [1e7, 1e7]]]}"""), parts[1])
    }

    @Test
    fun linesPointsAndCollectionsComeApartAndEmptyShapesGiveNothing() {
        assertEquals(
            listOf(g("""{"type": "LineString", "coordinates": [[0, 0], [1, 1]]}"""), g("""{"type": "LineString", "coordinates": [[5, 5], [6, 5]]}""")),
            Parts.single(g("""{"type": "MultiLineString", "coordinates": [[[0, 0], [1, 1]], [], [[5, 5], [6, 5]]]}""")),
        )
        assertEquals(3, Parts.single(g("""{"type": "MultiPoint", "coordinates": [[0, 0], [0, 0], [3e-9, 1]]}""")).size, "two points on one spot are still two parts")
        val single = g("""{"type": "Point", "coordinates": [114.0, 30.0]}""")
        assertEquals(listOf(single), Parts.single(single))
        val collection = Parts.single(
            g("""{"type": "GeometryCollection", "geometries": [{"type": "MultiPoint", "coordinates": [[1, 2], [3, 4]]}, {"type": "Polygon", "coordinates": []}, null]}"""),
        )
        assertEquals(listOf("Point", "Point"), collection.map { it["type"].toString().trim('"') })
        assertTrue(Parts.single(null).isEmpty())
        assertTrue(Parts.single(g("""{"type": "MultiPolygon", "coordinates": []}""")).isEmpty())
        assertTrue(Parts.single(g("""{"type": "Point", "coordinates": []}""")).isEmpty())
        assertEquals("POLYGON", Parts.singleType("MultiPolygon"))
        assertEquals("POINT", Parts.singleType("POINT"))
        assertEquals("GEOMETRY", Parts.singleType(null))
    }
}
