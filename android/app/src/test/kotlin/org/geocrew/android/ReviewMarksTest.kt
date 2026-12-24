package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// The marks of returned features on the map (protocol v1 15).
class ReviewMarksTest {
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun eachReturnedFeatureOnTheMapHasAMark() {
        val points = """{"features": [{"type": "Feature", "id": 1, "geometry": {"type": "Point", "coordinates": [108.75, 34]}},
            {"type": "Feature", "id": 2, "geometry": {"type": "Point", "coordinates": [108.76, 34]}}, {"type": "Feature", "id": 3, "geometry": null}]}"""
        fun returned(layer: String, fid: Int, mine: Boolean) = json("""{"layer": "$layer", "fid": $fid, "mine": $mine, "state": "returned"}""")
        val drawn = mutableListOf<String>()
        val marks = reviewGeoJson(
            // One with no place, one that is not on this phone (or filtered out), and one of a layer not read yet: no mark, and no harm.
            listOf(returned("露头", 1, true), returned("露头", 2, false), returned("露头", 3, true), returned("露头", 9, true), returned("样品", 1, true)),
            mapOf("露头" to json(points)), { name, _ -> drawn += name }, 1f,
        ).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(listOf(108.75, 108.76), marks.map { it.getValue("geometry").jsonObject.getValue("coordinates").jsonArray[0].jsonPrimitive.content.toDouble() })
        // One's own to complete look different from others'.
        assertEquals(2, marks.map { it.getValue("properties").jsonObject.getValue("_mark").jsonPrimitive.content }.toSet().size)
        assertEquals(2, drawn.toSet().size)
    }
}
