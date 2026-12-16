package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class VerticesTest {
    private fun g(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private fun p(vararg v: Double) = JsonArray(v.map { JsonPrimitive(it) })
    private fun plain(points: List<JsonArray>) = points.map { a -> a.map { it.jsonPrimitive.double } }

    @Test
    fun verticesComeInDrawingOrderARingsClosingPointOnce() {
        val area = g(
            """{"type": "Polygon", "coordinates": [
              [[0, 0, 5], [4, 0, 6], [4, 4, 7], [0, 0, 5]],
              [[1, 1], [2, 1], [1, 2], [1, 1]]]}""",
        )
        assertEquals(
            listOf(listOf(0.0, 0.0, 5.0), listOf(4.0, 0.0, 6.0), listOf(4.0, 4.0, 7.0), listOf(1.0, 1.0), listOf(2.0, 1.0), listOf(1.0, 2.0)),
            plain(Vertices.vertices(area, endsOnly = false)),
        )
        // A ring starts and ends at one point: once.
        assertEquals(listOf(listOf(0.0, 0.0, 5.0), listOf(1.0, 1.0)), plain(Vertices.vertices(area, endsOnly = true)))
        // A line that comes back to where it started is a line, not a ring: both ends, the same point twice.
        val loop = g("""{"type": "MultiLineString", "coordinates": [[[0, 0], [1, 0], [0, 0]], [[9, 9]], [[3, "x"], [5, 5], [6, 6]]]}""")
        assertEquals(
            listOf(listOf(0.0, 0.0), listOf(0.0, 0.0), listOf(9.0, 9.0), listOf(5.0, 5.0), listOf(6.0, 6.0)),
            plain(Vertices.vertices(loop, endsOnly = true)),
            "the position written as text is no position",
        )
        assertEquals(emptyList(), Vertices.vertices(null, endsOnly = false))
    }

    @Test
    fun stopsJoinByGroupAndOrderNumbersBeforeTexts() {
        val stops = listOf(
            Vertices.Stop("甲", JsonPrimitive("10"), 0, listOf(p(10.0, 0.0))),
            Vertices.Stop("乙", JsonPrimitive(1), 1, listOf(p(0.0, 5.0))),
            Vertices.Stop("甲", JsonPrimitive(9), 2, listOf(p(9.0, 0.0))),
            Vertices.Stop("甲", JsonPrimitive("b"), 3, listOf(p(20.0, 0.0))),
            // 9.0 ties 9: by place in the layer, after it; and the same point as the one before is not repeated.
            Vertices.Stop("甲", JsonPrimitive(9.0), 4, listOf(p(9.0, 0.0), p(9.5, 0.0))),
            Vertices.Stop("甲", JsonPrimitive("a"), 5, listOf(p(15.0, 0.0))),
        )
        val made = Vertices.chains(stops)
        assertEquals(listOf("甲", "乙"), made.map { it.first })
        // 9 and 9.0, then "10" (a number written as text), then the texts a and b.
        assertEquals(
            listOf(listOf(9.0, 0.0), listOf(9.5, 0.0), listOf(10.0, 0.0), listOf(15.0, 0.0), listOf(20.0, 0.0)),
            plain(made[0].second),
        )
        assertEquals(1, made[1].second.size)
        // No order: by place in the layer.
        val plainOrder = Vertices.chains(listOf(Vertices.Stop(null, null, 0, listOf(p(1.0, 1.0))), Vertices.Stop(null, null, 1, listOf(p(0.0, 0.0)))))
        assertEquals(listOf(listOf(1.0, 1.0), listOf(0.0, 0.0)), plain(plainOrder.single().second))
    }
}
