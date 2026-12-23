package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class CirclingTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun point(fid: Long, x: Double, y: Double) = """{"type": "Feature", "id": $fid, "geometry": {"type": "Point", "coordinates": [$x, $y]}, "properties": {}}"""

    private val square = listOf(0.0 to 0.0, 2.0 to 0.0, 2.0 to 2.0, 0.0 to 2.0)

    /** What is hidden (a whole layer, or by a layer's filter) is not picked: the user does not see it in the ring. */
    @Test
    fun aRingTakesWhatShowsInItLayerByLayer() {
        val layers = listOf(
            json("""{"name": "泉点", "visible": true}"""), json("""{"name": "藏起来的", "visible": false}"""),
            json("""{"name": "外面的", "visible": true}"""), json("""{"name": "界线", "visible": true}"""), json("""{"name": "太大", "visible": true}"""),
        )
        val collections = mapOf(
            "泉点" to json(
                """{"features": [${point(3, 1.0, 1.0)}, ${point(4, 5.0, 1.0)}, ${point(-2, 0.5, 0.5)}, {"type": "Feature", "id": 9, "geometry": null, "properties": {}}],
                    "hidden": [${point(7, 1.0, 1.0)}]}""",
            ),
            "藏起来的" to json("""{"features": [${point(1, 1.0, 1.0)}]}"""),
            "外面的" to json("""{"features": [${point(1, 9.0, 1.0)}]}"""),
            "界线" to json("""{"features": [{"type": "Feature", "id": 12, "geometry": {"type": "LineString", "coordinates": [[-1, 1], [3, 1]]}, "properties": {}}]}"""),
        )
        assertEquals(listOf("泉点" to setOf(3L, -2L), "界线" to setOf(12L)), circled(layers, collections, square))
        assertEquals(emptyList(), circled(layers, collections, square.take(2)), "no ring yet")
        assertEquals(emptyList(), circled(layers, emptyMap(), square))
    }
}
