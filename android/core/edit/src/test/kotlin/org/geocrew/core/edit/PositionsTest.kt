package org.geocrew.core.edit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

class PositionsTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun JsonObject.coordinates(): JsonArray = getValue("coordinates").jsonArray

    @Test
    fun aPackedLineReadsAsTheJsonItWas() {
        val plain = json("""{"type":"LineString","coordinates":[[114.25,30.5,12.0],[114.26,30.51,13.5],[114.27,30.52,-1.25]]}""")
        val packed = Positions.pack(plain)
        assertNotNull(Positions.of(packed.coordinates()))
        assertNull(Positions.of(plain.coordinates()))
        assertEquals(plain.toString(), packed.toString())
        // Equal either way round, packed or not, with one hash.
        assertEquals(plain, packed)
        assertEquals(packed, plain)
        assertEquals(packed, Positions.pack(plain))
        assertEquals(plain.hashCode(), packed.hashCode())
        assertNotEquals(packed, Positions.pack(json("""{"type":"LineString","coordinates":[[114.25,30.5,12.0],[114.26,30.51,13.5],[114.27,30.52,-1.0]]}""")))
        assertNotEquals(packed, Positions.pack(json("""{"type":"LineString","coordinates":[[114.25,30.5],[114.26,30.51],[114.27,30.52]]}""")))
        val line = packed.coordinates()
        assertEquals(3, line.size)
        assertEquals("[114.26,30.51,13.5]", line[1].toString())
        assertEquals(listOf(line[1], line[2]), line.subList(1, 3))
        assertFailsWith<IndexOutOfBoundsException> { line[3] }
    }

    @Test
    fun ringsPartsAndCollectionsArePackedEachByItself() {
        val area = json(
            """{"type":"MultiPolygon","coordinates":[[[[0.0,0.0],[9.0,0.0],[9.0,9.0],[0.0,0.0]],[[1.0,1.0],[2.0,1.0],[2.0,2.0],[1.0,1.0]]],[[[20.0,0.0],[29.0,0.0],[29.0,9.0],[20.0,0.0]]]]}""",
        )
        val packed = Positions.pack(area)
        assertEquals(area.toString(), packed.toString())
        for (part in packed.coordinates()) for (ring in part.jsonArray) assertNotNull(Positions.of(ring.jsonArray))
        val mixed = json("""{"type":"GeometryCollection","geometries":[{"type":"Point","coordinates":[1.5,2.5]},{"type":"LineString","coordinates":[[1.5,2.5],[3.5,4.5]]}]}""")
        val members = Positions.pack(mixed).getValue("geometries").jsonArray
        assertEquals(mixed.toString(), Positions.pack(mixed).toString())
        assertNull(Positions.of(members[0].jsonObject.coordinates()))
        assertNotNull(Positions.of(members[1].jsonObject.coordinates()))
    }

    @Test
    fun whatIsNoPlainListOfPositionsStaysAsItIs() {
        for (text in listOf(
            """{"type":"Point","coordinates":[114.25,30.5]}""",
            """{"type":"LineString","coordinates":[]}""",
            """{"type":"GeometryCollection","geometries":[]}""",
            // One position with a height and one without, one that is not a number, and one too big for one.
            """{"type":"LineString","coordinates":[[1,2],[3,4,5]]}""",
            """{"type":"LineString","coordinates":[[1,2],[3,null]]}""",
            """{"type":"LineString","coordinates":[[1,2],[3,"4"]]}""",
            """{"type":"LineString","coordinates":[[1,2],[3,1e999]]}""",
            """{"type":"LineString","coordinates":[[1],[2]]}""",
            """{"type":"LineString"}""",
        )) {
            assertEquals(text, Positions.pack(json(text)).toString())
        }
        val point = json("""{"type":"Point","coordinates":[114.25,30.5]}""")
        assertSame(point, Positions.pack(point))
        // A whole number comes back as Kotlin writes a double.
        assertEquals("""[[1.0,2.0],[3.0,4.0]]""", Positions.pack(json("""{"coordinates":[[1,2],[3,4]]}""")).coordinates().toString())
    }

    @Test
    fun movingChangesTheXAndTheYAndKeepsTheHeights() {
        val line = Positions.pack(json("""{"coordinates":[[1.0,2.0,30.0],[3.0,4.0,40.0]]}""")).coordinates()
        val positions = assertNotNull(Positions.of(line))
        assertEquals(3.0 to 4.0, positions.x(1) to positions.y(1))
        val moved = positions.movedTo(doubleArrayOf(0.0, 0.0, 10.5, 20.5, 30.5, 40.5), from = 2)
        assertEquals("[[10.5,20.5,30.0],[30.5,40.5,40.0]]", JsonArray(moved).toString())
        assertEquals("[[1.0,2.0,30.0],[3.0,4.0,40.0]]", line.toString(), "the ones it was made from stay")
    }

    @Test
    fun aLayersFeaturesArePackedAsTheyAreRead() {
        val text = """[{"fid":1,"geometry":{"type":"LineString","coordinates":[[1.5,2.5],[3.5,4.5]]},"properties":{"名称":"断层 \"F1\"","长":2}},""" +
            """{"fid":7,"geometry":null,"properties":{"名称":null,"长":null}}]"""
        val features = packedFeatures(text)
        assertEquals(listOf(1L, 7L), features.map { it.fid })
        assertNotNull(Positions.of(features[0].geometry!!.coordinates()))
        assertNull(features[1].geometry)
        assertEquals("""{"名称":"断层 \"F1\"","长":2}""", features[0].properties.toString())
        assertEquals(emptyList(), packedFeatures("[]"))
        // The same as packing them after.
        assertEquals(features, Json.decodeFromString<List<Feature>>(text).map(Feature::packed))
    }

    @Test
    fun theTextOfACollectionIsAsToStringGivesIt() {
        val line = Positions.pack(json("""{"type":"LineString","coordinates":[[1.5,2.5],[3.5,4.5]]}"""))
        val features = listOf(line, json("""{"a\"b":"断层\n","n":null,"t":true,"x":-1.5e-7,"none":{},"nothing":[]}"""))
        val all = JsonObject(mapOf("type" to JsonPrimitive("FeatureCollection"), "features" to JsonArray(features)))
        assertEquals(all.toString(), features.asSequence().toGeoJson())
        assertEquals("""{"type":"FeatureCollection","features":[]}""", emptySequence<JsonObject>().toGeoJson())
    }
}
