package org.geocrew.android

import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test

// The map's text, worked out off the main thread once the pictures it names are in the map.
class MapTextsTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private val layers = listOf(
        json("""{"name": "产状点", "id": "a/1", "geometry": "POINT", "style": {"attitude": true, "label": "点名"}}"""),
        json("""{"name": "断层", "id": "b", "geometry": "LINESTRING", "style": {"label": "名称"}}"""),
        json("""{"name": "地层", "id": "c", "geometry": "POLYGON"}"""),
        json("""{"name": "藏起来的", "id": "d", "geometry": "POINT", "visible": "false", "style": {"label": "点名"}}"""),
        json("""{"name": "没读到的", "id": "e", "geometry": "POINT"}"""),
    )
    private val text = """{"name": "点名", "type": "string"}, {"name": "名称", "type": "string"}, {"name": "倾向", "type": "real"}, {"name": "倾角", "type": "real"}"""
    private val collections = mapOf(
        // One with no name, one with no place, a level bed, one whose dip is no number, a name of two lines.
        "产状点" to json(
            """{"fields": [$text], "features": [
                {"id": 1, "geometry": {"type": "Point", "coordinates": [114.5, 30.5]}, "properties": {"点名": "D001", "倾向": 270, "倾角": 35}},
                {"id": 2, "geometry": {"type": "Point", "coordinates": [114.6, 30.5]}, "properties": {"点名": null, "倾向": null, "倾角": 0}},
                {"id": 3, "geometry": null, "properties": {"点名": "D003", "倾向": 10, "倾角": 20}},
                {"id": 4, "geometry": {"type": "Point", "coordinates": [114.7, 30.5]}, "properties": {"点名": "泉\n水", "倾角": "陡"}}]}""",
        ),
        "断层" to json(
            """{"fields": [$text], "features": [
                {"id": 1, "geometry": {"type": "LineString", "coordinates": [[114.5, 30.5], [114.9, 30.7], [114.6, 30.9]]}, "properties": {"名称": "F1"}},
                {"id": 2, "geometry": {"type": "LineString", "coordinates": [[114.5, 30.5]]}, "properties": {"名称": "F2"}}]}""",
        ),
        "地层" to json(
            """{"fields": [$text], "features": [
                {"id": 7, "geometry": {"type": "Polygon", "coordinates": [[[114, 30], [115, 30], [115, 31], [114, 30]]]}, "properties": {}}]}""",
        ),
        "藏起来的" to json("""{"fields": [$text], "features": [{"id": 1, "geometry": {"type": "Point", "coordinates": [1, 1]}, "properties": {"点名": "不该有"}}]}"""),
    )
    private val editors = mapOf("地层" to mapOf(7L to "张三"), "产状点" to mapOf(2L to "李四"))

    private fun features(geoJson: String): List<JsonObject> = json(geoJson).getValue("features").jsonArray.map { it.jsonObject }

    private fun label(f: JsonObject): String? = (f.getValue("properties").jsonObject[MapLabels.PROPERTY] as? JsonPrimitive)?.contentOrNull

    @Test
    fun everyPictureTheTextNamesIsPutInTheMapFirst() = runBlocking<Unit> {
        val added = ArrayList<String>()
        mapPictures(layers, collections, editors, { name, _ -> added += name }, 2f)
        val texts = mapTexts(layers, collections, editors, emptyMap())
        val named = listOf(texts.features, texts.shapeLabels, texts.attitudes).flatMap(::features).mapNotNull(::label)
        assertTrue(added.containsAll(named), "$named, of $added")
        assertTrue(added.none { "不该有" in it }, "nothing for a hidden layer")

        // Worked out by hand: six shapes drawn, those at the bottom of the list first; three points named (one by who edited it).
        assertEquals(listOf("c/7", "b/1", "b/2", "a/1/1", "a/1/2", "a/1/3", "a/1/4"), features(texts.features).map { (it["id"] as JsonPrimitive).content })
        assertEquals(listOf(false, false, false, true, true, true, true), features(texts.features).map { label(it) != null })
        // The line is some 80 km long: named seven times; the area once, by who edited it; a line of one vertex has no middle.
        assertEquals(listOf("张三") + List(7) { "F1" }, features(texts.shapeLabels).map { label(it)!!.substringAfterLast(':').trim() })
        // A dip of 35 toward 270, and the level bed; the one with no place has no symbol.
        assertEquals(listOf("270:35", "level"), features(texts.attitudes).map { label(it)!!.removePrefix("attitude:").substringBeforeLast(':') })
        assertEquals("""{"type":"FeatureCollection","features":[]}""", texts.conflictMarks)
    }

    // The map may still show the layers as they were before one came on top of them.
    @Test
    fun aTapFindsItsLayerWhereverItIsInTheListNow() {
        val id = (features(runBlocking { mapTexts(layers, collections, editors, emptyMap()) }.features)[4]["id"] as JsonPrimitive).content
        val now = listOf(json("""{"name": "新的", "id": "n"}""")) + layers
        val (layer, fid) = namedOnMap(id, now)!!
        assertEquals("产状点" to 2L, (layer["name"] as JsonPrimitive).content to fid)
        assertNull(namedOnMap(id, layers.drop(1)), "the layer has gone")
        assertNull(namedOnMap("a/1/", layers))
        assertNull(namedOnMap("", layers))
    }

    // Features that come one at a time, saying so: [at] the one that is asked for as the change comes.
    private class Counted(override val size: Int, private val read: AtomicInteger, private val at: Int, private val change: () -> Unit) : AbstractList<JsonElement>() {
        override fun get(index: Int): JsonElement {
            read.incrementAndGet()
            if (index == at) change()
            return Json.parseToJsonElement("""{"id": $index, "geometry": null, "properties": {}}""")
        }
    }

    @Test
    fun aTextNoLongerWantedIsNotFinishedAndGoesNowhere() = runBlocking<Unit> {
        val one = listOf(layers.last())
        val job = Job()
        val read = AtomicInteger()
        val old = async(Dispatchers.Default + job) {
            mapTexts(one, mapOf("没读到的" to JsonObject(mapOf("features" to JsonArray(Counted(100_000, read, 500) { job.cancel() })))), emptyMap(), emptyMap())
        }
        assertFailsWith<CancellationException> { old.await() }
        assertTrue(read.get() in 501..502, "stopped at the next feature, not after ${read.get()}")
        // Wanted, it is the whole of it.
        val whole = mapTexts(one, mapOf("没读到的" to JsonObject(mapOf("features" to JsonArray(Counted(1_000, read, -1) {})))), emptyMap(), emptyMap())
        assertEquals(1_000, features(whole.features).size)
    }
}
