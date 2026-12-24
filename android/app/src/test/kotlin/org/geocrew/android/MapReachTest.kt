package org.geocrew.android

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds

/** Where the map can go: MapLibre takes a latitude past a pole, or no number, for a fault that ends the app. */
class MapReachTest {
    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    private fun raster(extent: String) = RasterInfo(id = "r", name = "全球", file = File("/全球.tif"), missing = false, visible = true, opacity = 1f, info = json("""{"extent": $extent}"""))

    @Test
    fun aRasterHalfAPixelPastThePolesEndsAtThem() {
        // As grids of heights of the whole world are, the middle of a pixel at each pole: 1 arc minute, half of it past.
        val (west, south, east, north) = raster("[-180.00833, -90.00833, 180.00833, 90.00833]").extent!!
        assertEquals(listOf(-180.00833, -90.0, 180.00833, 90.0), listOf(west, south, east, north))
        LatLngBounds.from(north, east, south, west)
        assertEquals(listOf(114.0, 30.0, 114.3, 30.2), raster("[114.0, 30.0, 114.3, 30.2]").extent)
        assertNull(raster("[114.0, 30.0]").extent)
        assertNull(raster("null").extent)
    }

    @Test
    fun positionsOffTheEarthAreLeftOut() {
        val line = json("""{"geometry": {"type": "LineString", "coordinates": [[114, 30], [500123.4, 3380456.7], [114.5, -90.5], [115, 31]]}}""")
        assertEquals(listOf(LatLng(30.0, 114.0), LatLng(31.0, 115.0)), positionsOf(line))
        assertEquals(emptyList(), positionsOf(json("""{"geometry": null}""")))
    }

    // A grey picture has one band as heights do: drawn from only when there is nothing better, and named above the map then.
    @Test
    fun contoursAreOfTheHeightsRatherThanOfAGreyPicture() {
        fun raster(name: String, type: String, visible: Boolean = true) = RasterInfo(
            id = name, name = name, file = File("/$name.tif"), missing = false, visible = visible, opacity = 1f, info = json("""{"extent": [114, 30, 115, 31], "bands": [{"type": "$type"}]}"""),
        )
        val view = listOf(114.2, 30.2, 114.4, 30.4)
        val picture = raster("全色", "Byte")
        assertEquals("DEM", heightsIn(listOf(picture, raster("DEM", "Int16")), view)?.name)
        assertEquals("上面的", heightsIn(listOf(raster("上面的", "Float32"), picture, raster("DEM", "Int16")), view)?.name)
        assertEquals("DEM", heightsIn(listOf(picture, raster("DEM", "Int16", visible = false)), view)?.name)
        assertEquals("全色", heightsIn(listOf(picture), view)?.name)
        assertNull(heightsIn(listOf(raster("DEM", "Int16")), listOf(100.0, 30.0, 101.0, 31.0)))
    }
}
