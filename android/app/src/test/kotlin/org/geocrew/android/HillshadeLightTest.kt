package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class HillshadeLightTest {
    @Test
    fun aHillshadeIsLitFromAllSidesOrFromOne() {
        assertEquals(
            listOf("raster", "hillshade", "--of", "GDALG", "--variant", "multidirectional", "dem.tif", "made.json"),
            hillshadeArgs(LIGHT_ALL, "dem.tif", "made.json").toList(),
        )
        assertEquals(
            listOf("raster", "hillshade", "--of", "GDALG", "--azimuth", "315", "dem.tif", "made.json"),
            hillshadeArgs("nw", "dem.tif", "made.json").toList(),
            "from the northwest, as GDAL lights it by default",
        )
        assertEquals("90", hillshadeArgs("e", "a", "b")[5])
        assertEquals("multidirectional", hillshadeArgs("upwards", "a", "b")[5], "a light it does not know is all sides")
    }

    @Test
    fun theLightComesWithTheProjectsRasters() {
        val about = Json.parseToJsonElement(
            """{"rasters": [{"id": "a", "name": "DEM", "path": "/x/dem.tif", "render": "hillshade", "light": "ne"},
                {"id": "b", "name": "旧的", "path": "/x/old.tif", "render": "hillshade"}]}""",
        ).jsonObject
        assertEquals(listOf("ne", LIGHT_ALL), listedRasters(about).map { it.light })
    }
}
