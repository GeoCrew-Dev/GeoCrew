package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.geocrew.nativelib.GeoCrewNative
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// The map draws a DEM through GDAL pipelines the native library runs as tiles are drawn: these are the ones it relies on.
@RunWith(AndroidJUnit4::class)
class ReliefPipelineTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.filesDir, "relief-pipelines")

    @Before
    fun setUp() {
        NativeData.setup(context)
        dir.deleteRecursively()
        dir.mkdirs()
    }

    private fun bands(file: File): Int =
        Json.parseToJsonElement(GeoCrewNative.run(arrayOf("raster", "info", "--format", "json", file.path))).jsonObject.getValue("bands").jsonArray.size

    @Test
    fun aReliefInBandsCanBeShadedByItsHillshade() {
        val dem = File(dir, "dem.tif")
        GeoCrewNative.makeTestRaster(dem.path)
        // Colours by height in bands: heights, not percents, each band two entries of one colour, no data clear.
        val colours = File(dir, "bands.txt").apply {
            writeText("-100000.0000 49 54 149\n99.9900 49 54 149\n100.0000 255 255 191\n99999.9900 255 255 191\nnv 0 0 0 0\n")
        }
        val relief = File(dir, "relief.gdalg.json")
        GeoCrewNative.run(arrayOf("raster", "color-map", "--color-map", colours.path, "--add-alpha", "--of", "GDALG", dem.path, relief.path))
        val shade = File(dir, "shade.gdalg.json")
        GeoCrewNative.run(arrayOf("raster", "hillshade", "--of", "GDALG", "--azimuth", "315", dem.path, shade.path))
        val shaded = File(dir, "shaded.gdalg.json")
        GeoCrewNative.run(arrayOf("raster", "blend", "--of", "GDALG", "--operator", "hsv-value", "--overlay", shade.path, relief.path, shaded.path))
        assertTrue(shaded.exists(), "a pipeline that blends the two")

        // Run through, it is an image with colour and clear parts.
        val out = File(dir, "shaded.tif")
        GeoCrewNative.run(arrayOf("raster", "convert", "--of", "GTiff", shaded.path, out.path))
        assertTrue(bands(out) in 3..4, "red, green, blue and perhaps alpha")
        val plain = File(dir, "relief.tif")
        GeoCrewNative.run(arrayOf("raster", "convert", "--of", "GTiff", relief.path, plain.path))
        assertEquals(4, bands(plain), "the relief alone, with its alpha")
        // The map asks for it a tile at a time, through the two pipelines under it: the tile around 114° E, 30° N.
        assertTrue(GeoCrewNative.renderTile(shaded.path, 10, 836, 422).isNotEmpty(), "a tile of it")
    }
}
