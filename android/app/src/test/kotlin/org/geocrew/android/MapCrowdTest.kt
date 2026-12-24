package org.geocrew.android

import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test

// Names and symbols of layers of thousands of features: only of what is in sight, and no more than there is room for.
class MapCrowdTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private val fields = """"fields": [{"name": "点名", "type": "string"}, {"name": "倾向", "type": "real"}, {"name": "倾角", "type": "real"}]"""

    // A point every 0.001 degrees, [side] by [side] from 108 E, 34 N; every tenth without a name.
    private fun grid(side: Int) = json(
        "{$fields, \"features\": [" + (0 until side * side).joinToString(",") { i ->
            """{"id": $i, "geometry": {"type": "Point", "coordinates": [${108 + i % side * 0.001}, ${34 + i / side * 0.001}]}, "properties": {"点名": ${if (i % 10 == 9) "null" else "\"S$i\""}, "倾向": ${i % 360}, "倾角": ${1 + i % 89}}}"""
        } + "]}",
    )

    private val crowdedLayer = json("""{"name": "采样点", "id": "a", "geometry": "POINT", "style": {"label": "点名", "attitude": true, "size": 6}}""")
    private val small = json("""{"name": "井", "id": "b", "geometry": "POINT", "style": {"label": "点名"}}""")
    private val collections = mapOf("采样点" to grid(100), "井" to grid(3))

    private fun crowd(layers: List<JsonObject> = listOf(crowdedLayer), all: Map<String, JsonObject> = collections, before: Crowded? = null) = Crowded(layers, all, emptyMap(), "", "", before)

    private fun JsonObject.features() = getValue("features").jsonArray.map { it.jsonObject }
    private fun fids(collection: JsonObject?) = collection?.features().orEmpty().map { fidOf(it)!!.toInt() }

    @Test
    fun aCrowdedLayerIsDrawnWithoutNamesAndSymbolsOfItsOwn() {
        val layers = listOf(crowdedLayer, small)
        assertEquals(setOf("采样点"), crowded(layers, collections))
        val quiet = quiet(layers, crowded(layers, collections))
        assertSame(small, quiet[1])
        val added = ArrayList<String>()
        mapPictures(quiet, collections, emptyMap(), { name, _ -> added += name }, 2f)
        assertEquals(8, added.count { it.startsWith("label:") }, "the small one's nine, but for the one without a name")
        assertTrue(added.none { it.startsWith("attitude:") })
        val drawn = mapFeatures(quiet, collections, emptyMap()).toList()
        assertEquals(10_009, drawn.size, "all of them are drawn")
        // By what the map draws with, and nothing of what was collected.
        assertTrue(drawn.all { f -> f.getValue("properties").jsonObject.keys.none { it in setOf("点名", "倾向", "倾角") } })
        assertSame(layers, quiet(layers, emptySet()))
    }

    @Test
    fun onlyWhatIsInSightIsNamedAndNoMoreThanFits() = runBlocking<Unit> {
        // 0.004 by 0.004 degrees at zoom 18: a degree is 512 * 2^18 / 360 = 372827 dp wide, so a point every 373 dp. All fit:
        // the 5 by 5 there and those a quarter further round, one each way.
        val close = crowd().inSight(InSight(listOf(108.0200, 34.0200, 108.0240, 34.0240), 18.0))
        val near = (19..25).flatMap { row -> (19..25).map { row * 100 + it } }
        assertEquals(near.filter { it % 10 != 9 }, fids(close.named["采样点"]))
        assertEquals(near, fids(close.marked["采样点"]))
        // The whole of it on a screen: 0.1 degrees at zoom 12 are 583 dp wide and some 700 high: a name of 13 dp type gets 65 by 21.
        val far = crowd().inSight(InSight(listOf(108.0, 34.0, 108.1, 34.1), 12.0)).named["采样点"]!!.features().size
        assertTrue(far in 250..(10 * 35), "$far names")
        assertEquals(emptyList(), fids(crowd().inSight(InSight(listOf(110.0, 34.0, 110.1, 34.1), 12.0)).named["采样点"]))
        // Hidden, or with names off: none are worked out.
        assertEquals(emptySet(), crowd(listOf(JsonObject(crowdedLayer + ("visible" to JsonPrimitive("false"))))).inSight(InSight(listOf(108.0, 34.0, 108.1, 34.1), 12.0)).named.keys)
        val plain = json("""{"name": "采样点", "geometry": "POINT", "style": {"label": ""}}""")
        assertEquals(0, crowd(listOf(plain)).inSight(InSight(listOf(108.0, 34.0, 108.1, 34.1), 12.0)).let { it.named.size + it.marked.size })
    }

    // Moved by a little, what was named and is still there is named still.
    @Test
    fun namesStayAsTheMapIsMoved() = runBlocking<Unit> {
        val c = crowd()
        fun at(x: Double) = InSight(listOf(108.02 + x, 34.02, 108.06 + x, 34.06), 13.0)
        val (here, there) = fids(c.inSight(at(0.0)).named["采样点"]) to fids(c.inSight(at(0.003)).named["采样点"])
        val both = (0 until 100 * 100).filter { it % 100 in 24..58 && it / 100 in 21..59 }.toSet()
        assertEquals(here.filter { it in both }, there.filter { it in both })
        assertTrue(here.any { it in both })
    }

    // As west 179.95, east 180.05, and as far the other way round.
    @Test
    fun acrossThe180thMeridian() = runBlocking<Unit> {
        val points = List(CROWD + 1) { i -> """{"id": $i, "geometry": {"type": "Point", "coordinates": [${if (i % 2 == 0) 179.99 else -179.99}, ${i * 0.0001 - 0.1}]}, "properties": {"点名": "P$i"}}""" }
        val all = mapOf("采样点" to json("{$fields, \"features\": [${points.joinToString(",")}]}"))
        for (box in listOf(listOf(179.95, -0.05, 180.05, 0.05), listOf(-180.05, -0.05, -179.95, 0.05))) {
            val found = fids(crowd(all = all).inSight(InSight(box, 14.0)).named["采样点"])
            assertTrue(found.any { it % 2 == 0 } && found.any { it % 2 == 1 }, "$box: $found")
        }
    }

    // A line has its name where the map can see it, not only in its middle; an area in itself.
    @Test
    fun linesAndAreasAreFoundByWhereTheirNamesGo() = runBlocking<Unit> {
        // 0.2 degrees along, 18 km: named at seven places. The others are far off.
        val lines = List(CROWD + 1) { i -> """{"id": $i, "geometry": {"type": "LineString", "coordinates": [[${108 + i}, 34.0], [${108.2 + i}, 34.0]]}, "properties": {"点名": "F$i"}}""" }.take(60) +
            List(CROWD) { i -> """{"id": ${100 + i}, "geometry": ${if (i % 2 == 0) "null" else """{"type": "LineString", "coordinates": [[1, 1]]}"""}, "properties": {"点名": "空$i"}}""" }
        val all = mapOf("断层" to json("{$fields, \"features\": [${lines.joinToString(",")}]}"))
        val layer = json("""{"name": "断层", "id": "f", "geometry": "LINESTRING", "style": {"label": "点名"}}""")
        val found = crowd(listOf(layer), all).inSight(InSight(listOf(108.0, 33.99, 108.03, 34.01), 13.0))
        assertEquals(listOf(0), fids(found.named["断层"]))
        assertEquals(7, shapeLabels(listOf(layer), found.named, emptyMap()).count())
    }

    @Test
    fun aPointsNameIsAPlaceOfItsOwnClearOfItsSymbol() = runBlocking<Unit> {
        val sight = InSight(listOf(108.0200, 34.0200, 108.0240, 34.0240), 18.0)
        val shown = crowd().inSight(sight)
        val names = pointNames(listOf(crowdedLayer), shown.named, emptyMap()).toList()
        assertEquals(shown.named["采样点"]!!.features().size, names.size)
        val p = names.first().getValue("properties").jsonObject
        assertEquals(setOf(MapLabels.PROPERTY, MapLabels.ZOOM, MapLabels.KIND, LABEL_OFFSET, OPACITY), p.keys)
        assertEquals("point", p.getValue(MapLabels.KIND).let { it as JsonPrimitive }.contentOrNull)
        // The very name and place it would have were the layer a small one.
        val as0 = mapFeatures(listOf(crowdedLayer), shown.named, emptyMap()).first().getValue("properties").jsonObject
        assertEquals(as0[MapLabels.PROPERTY] to as0[LABEL_OFFSET], p[MapLabels.PROPERTY] to p[LABEL_OFFSET])
        assertEquals(shown.marked["采样点"]!!.features().size, attitudeMarks(listOf(crowdedLayer), shown.marked).count())
    }

    @Test
    fun twoCollectionsAsOne() {
        val none = """{"type":"FeatureCollection","features":[]}"""
        fun of(vararg ids: Int) = """{"type":"FeatureCollection","features":[${ids.joinToString(",") { "{\"id\":$it}" }}]}"""
        assertEquals(of(1, 2, 3), joined(of(1, 2), of(3)))
        assertEquals(of(1), joined(of(1), none))
        assertEquals(of(1), joined(none, of(1)))
        assertEquals(none, joined(none, none))
        assertEquals(of(4), joined("", of(4)))
    }

    /** A hundred thousand points: worked out in a moment, once and then again and again as the map moves. */
    @Test
    fun aHundredThousandTakeNoTime() = runBlocking<Unit> {
        val all = mapOf("采样点" to JsonObject(grid(3) + ("features" to JsonArray(List(100_000) { i ->
            json("""{"id": $i, "geometry": {"type": "Point", "coordinates": [${108 + i % 400 * 0.0005}, ${34 + i / 400 * 0.0005}]}, "properties": {"点名": "S$i"}}""")
        }))))
        val c = crowd(all = all)
        c.inSight(InSight(listOf(108.0, 34.0, 108.2, 34.12), 11.0))
        val from = System.nanoTime()
        repeat(20) { i -> c.inSight(InSight(listOf(108.0 + i * 0.001, 34.0, 108.1, 34.1), 12.0 + i / 10.0)) }
        val each = (System.nanoTime() - from) / 20 / 1_000_000
        assertTrue(each < 250, "$each ms")
    }
}
