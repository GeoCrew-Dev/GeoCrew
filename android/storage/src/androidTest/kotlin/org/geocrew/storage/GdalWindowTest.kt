package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.geocrew.nativelib.GeoCrewNative
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// What the GDAL in the app can do to hand over a block of a raster's pixels at once: the ways [readWindow] could go, and why it goes the one it does.
@RunWith(AndroidJUnit4::class)
class GdalWindowTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.filesDir, "gdal-window")

    @Before
    fun setUp() {
        NativeData.setup(context)
        dir.deleteRecursively()
        dir.mkdirs()
        // Five by four, one with no data at column 2, line 1.
        File(dir, "d.asc").writeText(
            "ncols 5\nnrows 4\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" +
                "0 1.5 2 3 4\n10 11 -9999 13 14\n20 21 22 23 24\n30 31 32 33 34\n",
        )
    }

    // The five by four pixels as a GeoTIFF laid out by [transform].
    private fun tif(name: String, transform: String): File {
        val vrt = File(dir, "$name.vrt").apply {
            writeText(
                """<VRTDataset rasterXSize="5" rasterYSize="4"><SRS>EPSG:4326</SRS><GeoTransform>$transform</GeoTransform><VRTRasterBand dataType="Float32" band="1">""" +
                    """<NoDataValue>-9999</NoDataValue><Offset>100</Offset><Scale>0.1</Scale><SimpleSource><SourceFilename relativeToVRT="1">d.asc</SourceFilename>""" +
                    """<SourceBand>1</SourceBand></SimpleSource></VRTRasterBand></VRTDataset>""",
            )
        }
        return File(dir, "$name.tif").also { GeoCrewNative.run(arrayOf("raster", "convert", "--of", "GTiff", vrt.path, it.path)) }
    }

    private val transforms = mapOf(
        "north up" to "116, 0.001, 0, 40, 0, -0.001",
        "turned" to "116, 0.0008, 0.0003, 40, 0.0003, -0.0008",
        "south up" to "116, 0.001, 0, 40, 0, 0.001",
    )

    // Columns 1 to 3 of lines 1 and 2, as stored.
    private val block = listOf(11.0, -9999.0, 13.0, 21.0, 22.0, 23.0)

    @Test
    fun clipWritesABlockByItsColumnsAndLinesHoweverTheRasterLies() {
        for ((name, transform) in transforms) {
            val out = File(dir, "$name clip.img")
            GeoCrewNative.run(arrayOf("raster", "clip", "--window", "1,1,3,2", "--of", "ENVI", tif(name, transform).path, out.path))
            // ENVI is the numbers alone, in the raster's own type: here floats of four bytes, the least byte first.
            val read = ByteBuffer.wrap(out.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            assertEquals(block, List(read.remaining()) { read.get(it).toDouble() }, name)
        }
    }

    @Test
    fun aVrtOfTheBlockWritesItInOneTypeWhateverTheRasters() {
        for ((name, transform) in transforms) {
            val vrt = File(dir, "$name block.vrt").apply {
                writeText(
                    """<VRTDataset rasterXSize="3" rasterYSize="2"><VRTRasterBand dataType="Float64" band="1"><SimpleSource>""" +
                        """<SourceFilename relativeToVRT="0">${tif(name, transform).path}</SourceFilename><SourceBand>1</SourceBand>""" +
                        """<SrcRect xOff="1" yOff="1" xSize="3" ySize="2"/><DstRect xOff="0" yOff="0" xSize="3" ySize="2"/>""" +
                        """</SimpleSource></VRTRasterBand></VRTDataset>""",
                )
            }
            val out = File(dir, "$name block.img")
            GeoCrewNative.run(arrayOf("raster", "convert", "--of", "ENVI", vrt.path, out.path))
            val read = ByteBuffer.wrap(out.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asDoubleBuffer()
            assertEquals(block, List(read.remaining()) { read.get(it) }, name)
        }
    }

    @Test
    fun aTextGridTurnsASouthUpRasterOverAndConvertTakesNoWindow() {
        val out = File(dir, "south.asc")
        GeoCrewNative.run(arrayOf("raster", "clip", "--window", "1,1,3,2", "--of", "AAIGrid", tif("south", transforms.getValue("south up")).path, out.path))
        val rows = out.readLines().takeLast(2).map { row -> row.trim().split(" ").map(String::toDouble) }
        assertEquals(block.chunked(3).reversed(), rows, "the lower line first: not the file's own order")
        assertFailsWith<RuntimeException> {
            GeoCrewNative.run(arrayOf("raster", "convert", "--window", "1,1,3,2", "--of", "ENVI", out.path, File(dir, "x.img").path))
        }
    }
}
