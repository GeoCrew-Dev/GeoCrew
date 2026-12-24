package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

// What the map draws of the layer list when rasters and basemaps lie among the layers (ADR 0017).
class MapStackTest {
    private fun stack(vararg rows: String) = MapStack.of(rows.map(TopNode::Single))

    @Test
    fun aRasterAmongTheLayersPartsThemInTwoBands() {
        val stack = MapStack.of(
            listOf(TopNode.Single(layerKey("点")), TopNode.Single(rasterKey("影像")), TopNode.Group(GroupInfo("g", "组", false, true, listOf(layerKey("线"), rasterKey("晕渲"), layerKey("面")))), TopNode.Single(basemapKey("img"))),
        )
        assertEquals(listOf(0, 1, 2, 0), listOf("点", "线", "面", "没有").map(stack::band))
        assertEquals(0..2, stack.bands)
        assertEquals(listOf("a", "a~1", "a~2", "b", "b~1", "b~2"), stack.ids("a", "b").toList())
        // As every project was before: all layers over everything else, in the band that needs no mark.
        val before = stack(layerKey("点"), layerKey("面"), rasterKey("影像"), basemapKey("cia"), basemapKey("img"))
        assertEquals(listOf(0, 0) to 0..0, listOf("点", "面").map(before::band) to before.bands)
        assertEquals(1, stack(basemapKey("img"), layerKey("点")).band("点"), "under a basemap moved on top")
        assertEquals(0..0, MapStack.EMPTY.bands)
    }

    @Test
    fun whatARasterHidesIsNotPicked() {
        val stack = stack(layerKey("点"), rasterKey("地质图"), layerKey("钻孔"), basemapKey("img"), layerKey("面"))
        fun raster(visible: Boolean = true, opacity: Float = 1f) =
            listOf(RasterInfo("r", "地质图", java.io.File("a.tif"), false, visible, opacity, Json.parseToJsonElement("""{"extent": [110.0, 30.0, 111.0, 31.0]}""").jsonObject))
        assertEquals(listOf(0), stack.seen(raster(), 110.5, 30.5))
        assertEquals(listOf(0, 1, 2), stack.seen(raster(), 112.0, 30.5), "beside it")
        assertEquals(listOf(0, 1, 2), stack.seen(raster(opacity = 0.6f), 110.5, 30.5), "seen through it")
        assertEquals(listOf(0, 1, 2), stack.seen(raster(visible = false), 110.5, 30.5))
        assertEquals(listOf(0), MapStack.EMPTY.seen(raster(), 110.5, 30.5))
    }

    @Test
    fun whatIsDrawnOfALowerLayerSaysItsBand() {
        val layers = Json.parseToJsonElement("""[{"name": "点", "id": "a", "geometry": "POINT", "made": 0}, {"name": "线", "id": "b", "geometry": "LINESTRING", "made": 1, "style": {"label": "名称"}}]""").jsonArray.map { it.jsonObject }
        fun collection(geometry: String) = Json.parseToJsonElement("""{"fields": [{"name": "名称", "type": "string"}], "features": [{"type": "Feature", "id": 1, "geometry": $geometry, "properties": {"名称": "F1"}}]}""").jsonObject
        val collections = mapOf("点" to collection("""{"type": "Point", "coordinates": [1, 2]}"""), "线" to collection("""{"type": "LineString", "coordinates": [[1, 2], [3, 4]]}"""))
        fun band(f: JsonObject) = ((f["properties"] as JsonObject)[BAND] as? JsonPrimitive)?.contentOrNull
        val stack = stack(layerKey("点"), rasterKey("影像"), layerKey("线"))
        assertEquals(listOf("1", null), mapFeatures(layers, collections, emptyMap(), stack).map(::band).toList(), "the lower one first")
        // A line so long has its name on it more than once.
        assertEquals(setOf<String?>("1"), shapeLabels(layers, collections, emptyMap(), stack).map(::band).toSet())
        assertEquals(listOf<String?>(null, null), mapFeatures(layers, collections, emptyMap()).map(::band).toList())
    }
}
