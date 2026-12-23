package org.geocrew.android

import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.storage.Workspace
import org.junit.Test

class MapFeaturesTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private val layers = listOf(
        json("""{"name": "野外点", "geometry": "POINT", "opacity": "0.4"}"""),
        json("""{"name": "藏起来的", "geometry": "POINT", "visible": "false"}"""),
    )
    private val other = json("""{"type": "Point", "coordinates": [115.0, 31.0]}""")
    private val collections = mapOf(
        "野外点" to json(
            """{"features": [
                {"id": 1, "geometry": {"type": "Point", "coordinates": [114.5, 30.5]}, "properties": {}},
                {"id": 2, "geometry": null, "properties": {}},
                {"id": 3, "geometry": {"type": "Point", "coordinates": [-179.99999, 0.000001]}, "properties": {}},
                "不是要素"
            ]}""",
        ),
        "藏起来的" to json("""{"features": [{"id": 1, "geometry": {"type": "Point", "coordinates": [1, 1]}, "properties": {}}]}"""),
    )
    // Fid 1 and 2 are in conflict, 3 is not; the hidden layer's fid 1 is too, and shows nothing.
    private val conflicts = mapOf("野外点" to mapOf(1L to listOf(other), 2L to listOf(other)), "藏起来的" to mapOf(1L to listOf(other)))

    @Test
    fun aConflictMarkStandsOverEachPointInConflictAndNoneForTheRest() {
        val marks = conflictMarks(layers, collections, conflicts)
        // Only fid 1: fid 2 has no place to put a mark, fid 3 no conflict, the other layer is hidden.
        assertEquals(1, marks.size)
        val mark = marks.single()
        assertEquals(listOf(114.5, 30.5), mark["geometry"]!!.jsonObject["coordinates"]!!.jsonArray.map { it.jsonPrimitive.content.toDouble() })
        val properties = mark["properties"]!!.jsonObject
        assertEquals(CONFLICT_MARK, properties[MapLabels.PROPERTY]!!.jsonPrimitive.content)
        assertEquals(0.4, properties[OPACITY]!!.jsonPrimitive.content.toDouble())
        // Clear of the point: as far up as the point's radius, and two more.
        val size = styleOf(layers[0], layerColor(madeIndex(layers[0]))).size
        assertEquals(listOf(0.0, -(size + 2.0)), properties[MARK_OFFSET]!!.jsonArray.map { it.jsonPrimitive.content.toDouble() })
    }

    // A layer's filter leaves features off the map, not out of the layer: a new point is numbered after them too.
    @Test
    fun aFeatureTheFilterLeavesOutIsStillFound() {
        val layer = json("""{"features": [{"id": 1, "properties": {"点名": "D001"}}], "hidden": [{"id": 7, "properties": {"点名": "D002"}}, "不是要素"]}""")
        assertEquals(listOf(1L, 7L), allFeatures(layer).map { fidOf(it) })
        assertEquals("D002", featureOf(layer, 7)!!["properties"]!!.jsonObject["点名"]!!.jsonPrimitive.content)
        assertEquals(null, featureOf(layer, 2))
        assertEquals(listOf(false, true, false), listOf(1L, 7L, 2L).map { isFilteredOut(layer, it) })
        assertEquals(emptyList<JsonObject>(), allFeatures(null))
        assertEquals(false, isFilteredOut(json("""{"features": []}"""), 1))
    }

    /** A layer to be drawn only closer in is off the map until then, with its names; the others stay as they are. */
    @Test
    fun aLayerCanWaitUntilTheMapIsZoomedIn() {
        val far = json("""{"name": "井", "geometry": "POINT", "visible": "true"}""")
        val near = json("""{"name": "样品", "geometry": "POINT", "visible": "true", "style": {"zoom": 11.0}}""")
        val off = json("""{"name": "关着的", "geometry": "POINT", "visible": "false", "style": {"zoom": 14}}""")
        val layers = listOf(near, far, off)
        val all = layers.associate { it["name"]!!.jsonPrimitive.content to json("""{"features": [{"id": 1, "geometry": {"type": "Point", "coordinates": [114, 30]}, "properties": {}}]}""") }
        fun drawn(zoom: Int) = mapFeatures(atZoom(layers, zoom), all, emptyMap()).count()
        assertEquals(listOf(1, 1, 2, 2), listOf(3, 10, 11, 20).map(::drawn), "what is switched off stays off")
        assertSame(far, atZoom(layers, 3)[1])
        // Worked out anew only as a layer's zoom is passed.
        assertEquals(listOf(0, 0, 11, 11, 14, 14), listOf(3, 10, 11, 13, 14, 20).map { lastChange(layers, it) })
        assertEquals(0, lastChange(emptyList(), 9))
    }

    // Nothing changed: the very same is held, and the map is not drawn again.
    @Test
    fun whatIsHeldStaysWhileEachLayerIsTheSameOne() {
        val held = heldNow(emptyMap(), collections)
        assertEquals(collections.keys, held.keys)
        assertSame(held, heldNow(held, LinkedHashMap(held)))
        // Equal is not the same: comparing them would go through every vertex.
        val copy = held.mapValues { (_, layer) -> JsonObject(layer.toMap()) }
        assertNotSame(held, heldNow(held, copy))
        assertNotEquals(held, heldNow(held, copy))
        val point = "野外点" to held.getValue("野外点")
        assertNotSame(held, heldNow(held, mapOf(point)), "a layer gone")
        assertNotSame(held, heldNow(held, mapOf("藏起来的" to held.getValue("藏起来的"), point)), "in another order")
        assertNotSame(held, heldNow(held, mapOf(point, "改了名" to held.getValue("藏起来的"))), "under another name")

        // An answer of "unchanged" brings what an edit elsewhere changes, and leaves the features as they are.
        val had = JsonObject(held.getValue("野外点") + ("projectModified" to JsonPrimitive(false)))
        assertSame(had, Workspace.current(had, json("""{"unchanged": true, "projectModified": false}""")))
        val now = Workspace.current(had, json("""{"unchanged": true, "projectModified": true}"""))
        assertSame(had["features"], now["features"])
        assertEquals(setOf("features", "projectModified"), now.keys)
        assertEquals(JsonPrimitive(true), now["projectModified"])
        val given = json("""{"features": []}""")
        assertSame(given, Workspace.current(had, given))
    }

    @Test
    fun theOtherPlaceOfAConflictIsDrawnWithALineToItFromAPointThatHasOne() {
        val places = conflictPlaces(layers, collections, conflicts)
        // Fid 1: its other place and the line to it; fid 2, with no geometry of its own: the other place, no line.
        assertEquals(listOf("Point", "LineString", "Point"), places.map { it["geometry"]!!.jsonObject["type"]!!.jsonPrimitive.content })
        assertEquals(other, places[0]["geometry"])
        assertEquals(
            listOf(listOf(114.5, 30.5), listOf(115.0, 31.0)),
            (places[1]["geometry"]!!.jsonObject["coordinates"] as JsonArray).map { p -> p.jsonArray.map { it.jsonPrimitive.content.toDouble() } },
        )
        assertEquals(JsonPrimitive(0.4), places[1]["properties"]!!.jsonObject[OPACITY])
        assertEquals(emptyList<JsonObject>(), conflictPlaces(layers, collections, emptyMap()))
    }
}
