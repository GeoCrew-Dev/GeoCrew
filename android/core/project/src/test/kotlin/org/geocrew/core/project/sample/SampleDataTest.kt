package org.geocrew.core.project.sample

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class SampleDataTest {
    private val both = listOf(SampleData(true), SampleData(false))

    private fun JsonObject.features() = getValue("features").jsonArray.map { it.jsonObject }
    private fun JsonObject.coordinates() = getValue("geometry").jsonObject.getValue("coordinates").jsonArray
    private fun JsonArray.xy() = this[0].jsonPrimitive.double to this[1].jsonPrimitive.double

    @Test
    fun holdsPointsLinesAreasAndAttitudesInEitherLanguage() {
        for (s in both) {
            assertEquals(listOf(12, 2, 2, 3), listOf(s.outcrops, s.springs, s.lines, s.units).map { it.geoJson.features().size })
        }
        assertEquals(both[0].outcrops.geoJson.features().map { it.coordinates() }, both[1].outcrops.geoJson.features().map { it.coordinates() })
        for (f in both[0].outcrops.geoJson.features()) {
            val p = f.getValue("properties").jsonObject
            assertTrue(p.getValue("倾向").jsonPrimitive.double in 0.0..<360.0 && p.getValue("倾角").jsonPrimitive.double in 0.0..90.0)
        }
    }

    // Counted by hand from the geometry itself: is each outcrop in the one unit of its own rock?
    @Test
    fun everyOutcropStandsInTheUnitOfItsRock() {
        val s = both[0]
        for (o in s.outcrops.geoJson.features()) {
            val (x, y) = o.coordinates().xy()
            val inside = s.units.geoJson.features().filter { u ->
                val ring = u.coordinates()[0].jsonArray.map { it.jsonArray.xy() }
                ring.zipWithNext().count { (a, b) -> (a.second > y) != (b.second > y) && x < a.first + (y - a.second) / (b.second - a.second) * (b.first - a.first) } % 2 == 1
            }
            assertEquals(o.getValue("properties").jsonObject["岩性"], inside.single().getValue("properties").jsonObject["岩性"], "$x, $y")
        }
    }

    @Test
    fun theHeightsCoverEverythingAndAreHeights() {
        val heights = ByteBuffer.wrap(SampleData.heights()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { b -> FloatArray(b.remaining()).also(b::get) }
        assertEquals(SampleData.COLUMNS * SampleData.ROWS, heights.size)
        assertTrue(heights.all { it in 700f..1300f }, "${heights.min()} to ${heights.max()}")
        assertTrue(heights.max() - heights.min() > 200)
        for (l in listOf(both[0].outcrops, both[0].units)) for (f in l.geoJson.features()) for ((x, y) in places(f.coordinates())) {
            assertTrue(x > SampleData.WEST && x < SampleData.WEST + SampleData.COLUMNS * SampleData.PIXEL && y < SampleData.NORTH && y > SampleData.NORTH - SampleData.ROWS * SampleData.PIXEL)
        }
    }

    private fun places(a: JsonArray): List<Pair<Double, Double>> = if (a[0] is JsonArray) a.flatMap { places(it.jsonArray) } else listOf(a.xy())

    @Test
    fun theListTicksItself() {
        fun of(action: String, params: String) = FirstStep.of(action, Json.parseToJsonElement(params).jsonObject)
        assertEquals(setOf(FirstStep.POINT), of("feature.add", """{"layer": "露头", "geometry": {"type": "Point", "coordinates": [1, 2]}}"""))
        assertEquals(setOf(FirstStep.LINE), of("feature.add", """{"geometry": {"type": "MultiLineString"}, "attachments": []}"""))
        assertEquals(setOf(FirstStep.POINT, FirstStep.PHOTO), of("feature.add", """{"geometry": {"type": "Point"}, "attachments": [{"type": "audio/mp4"}, {"type": "image/jpeg"}]}"""))
        // A sound is no photo, and a feature's photo taken off is none taken.
        assertEquals(emptySet(), of("feature.attachments.set", """{"attachments": [{"type": "audio/mp4"}]}"""))
        // Nor is a sound added to a point of the sample that has the picture drawn for it.
        assertEquals(emptySet(), of("feature.attachments.set", """{"attachments": [{"type": "image/jpeg", "name": "灰岩.jpg"}, {"type": "audio/mp4", "name": "1.m4a"}]}"""))
        assertEquals(setOf(FirstStep.PHOTO), of("feature.attachments.set", """{"attachments": [{"type": "image/jpeg", "name": "灰岩.jpg"}, {"type": "image/jpeg", "name": "IMG_1.jpg"}]}"""))
        assertEquals(emptySet(), of("feature.add", """{"geometry": null}"""))
        assertEquals(setOf(FirstStep.EXPORT), of("project.export", """{"format": "kml"}"""))
        assertEquals(emptySet(), of("layer.features", "{}"))
    }

    @Test
    fun theSampleIsKnownByItsId() {
        val ids = mapOf("测区" to "a", "示例工程" to "s", "练手" to "t", "坏的" to null)
        fun among(ids: Map<String, String?>) = FirstStep.sampleAmong(ids.keys.toList(), "示例工程", "s") { ids[it] }
        assertEquals("示例工程", among(ids))
        // Renamed; then another project was given its old name; then deleted.
        assertEquals("练手", among(ids - "示例工程" + ("练手" to "s")))
        assertEquals("练手", among(ids + ("示例工程" to "x") + ("练手" to "s")))
        assertEquals(null, among(ids - "示例工程"))
        // A copy has its id too.
        assertEquals("示例工程", among(mapOf("副本" to "s") + ids))
    }
}
