package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.PixelRuns
import org.geocrew.nativelib.GeoCrewNative
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Blocks of a raster read at once against its pixels read one by one, and against the numbers it was made from.
@RunWith(AndroidJUnit4::class)
class RasterBlocksTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.filesDir, "raster-blocks")

    @Before
    fun setUp() {
        NativeData.setup(context)
        dir.deleteRecursively()
        dir.mkdirs()
    }

    private val up = "400000, 30, 0, 4400000, 0, -30"
    private val turned = "400000, 24, 7.5, 4400000, 7.5, -24"
    private val southUp = "400000, 30, 0, 4300000, 0, 30"

    /**
     * A GeoTIFF [width] by [height] of [type] laid out by [transform], each pixel's number as [stored] gives it (the
     * number of no data is -9999), with a scale and offset when given.
     */
    private fun raster(
        name: String, type: String, width: Int, height: Int, transform: String, scale: Double? = null, offset: Double? = null, stored: (Int, Int) -> Double,
    ): Project.Raster {
        val size = if (type == "Int16") 2 else 4
        val bytes = ByteBuffer.allocate(size * width * height).order(ByteOrder.LITTLE_ENDIAN)
        for (l in 0 until height) for (c in 0 until width) stored(c, l).let { if (type == "Int16") bytes.putShort(it.toInt().toShort()) else bytes.putFloat(it.toFloat()) }
        File(dir, "$name.raw").writeBytes(bytes.array())
        val vrt = File(dir, "$name.vrt").apply {
            writeText(
                """<VRTDataset rasterXSize="$width" rasterYSize="$height"><SRS>EPSG:32650</SRS><GeoTransform>$transform</GeoTransform>""" +
                    """<VRTRasterBand dataType="$type" band="1" subClass="VRTRawRasterBand"><NoDataValue>-9999</NoDataValue>""" +
                    (offset?.let { "<Offset>$it</Offset>" } ?: "") + (scale?.let { "<Scale>$it</Scale>" } ?: "") +
                    """<SourceFilename relativeToVRT="1">$name.raw</SourceFilename><ImageOffset>0</ImageOffset><PixelOffset>$size</PixelOffset>""" +
                    """<LineOffset>${size * width}</LineOffset><ByteOrder>LSB</ByteOrder></VRTRasterBand></VRTDataset>""",
            )
        }
        val tif = File(dir, "$name & \"co\".tif") // a name XML has to spell out
        GeoCrewNative.run(arrayOf("raster", "convert", "--of", "GTiff", vrt.path, tif.path))
        return Project.Raster(name, name, tif, JsonObject(emptyMap()), Project.Display(), "")
    }

    private fun leftovers() = File(System.getProperty("java.io.tmpdir")!!).list().orEmpty().filter { it.startsWith("geocrew-block") }

    @Test
    fun aBlockHoldsWhatReadingItsPixelsOneByOneGivesWhateverTheRaster() {
        // Untidy numbers: a spike, no data scattered about and along an edge, steps smaller than a float's last digits.
        val gap = { c: Int, l: Int -> (c * 7 + l * 13) % 11 == 0 || c == 22 }
        val whole = { c: Int, l: Int -> if (gap(c, l)) -9999.0 else if (c == 5 && l == 6) 32000.0 else 10.0 * c - 3.0 * l }
        val real = { c: Int, l: Int -> if (gap(c, l)) -9999.0 else if (c == 5 && l == 6) 1e30 else 100.1 + c / 3.0 - l * 1e-5 }
        val rasters = listOf(
            raster("整数", "Int16", 23, 17, up, stored = whole),
            raster("分米", "Int16", 23, 17, up, scale = 0.1, offset = 100.0, stored = whole),
            raster("小数", "Float32", 23, 17, up, stored = real),
            raster("转过", "Float32", 23, 17, turned, scale = -2.0, offset = 0.5, stored = real),
            raster("南在上", "Int16", 23, 17, southUp, stored = whole),
        )
        for (r in rasters) {
            val grid = rasterGrid(r)
            for ((c0, l0, w, h) in listOf(listOf(0, 0, 23, 17), listOf(3, 4, 7, 5), listOf(22, 16, 1, 1), listOf(5, 6, 1, 1), listOf(0, 9, 23, 1))) {
                val block = readWindow(r, grid, c0, l0, w, h)
                val pixels = (l0 until l0 + h).flatMap { l -> (c0 until c0 + w).map { c -> c to l } }
                assertEquals(singleReads(r, grid, pixels), pixels.map { (c, l) -> block[c, l].takeUnless { it.isNaN() } }, "${r.name} $c0 $l0 $w $h")
            }
        }
        // And what was put in: decimetres above 100 m, worked out here.
        val block = readWindow(rasters[1], rasterGrid(rasters[1]), 0, 0, 23, 17)
        assertEquals((10.0 * 9 - 3.0 * 2) * 0.1 + 100, block[9, 2], 1e-9)
        assertTrue(block[0, 0].isNaN(), "no data")
        assertEquals(emptyList(), leftovers())
    }

    @Test
    fun aBlockOffTheRasterOrTooLargeOrOfAFileThatIsGoneIsRefusedAndLeavesNoFiles() {
        val r = raster("小", "Int16", 23, 17, up) { c, l -> (c + l).toDouble() }
        val grid = rasterGrid(r)
        for ((c, l, w, h) in listOf(listOf(-1, 0, 2, 2), listOf(20, 0, 4, 2), listOf(0, 16, 2, 2), listOf(0, 0, 0, 3), listOf(0, 0, 1001, 1000))) {
            assertFailsWith<IllegalArgumentException>("$c $l $w $h") { readWindow(r, grid, c, l, w, h) }
        }
        r.file.delete()
        assertFailsWith<RuntimeException> { readWindow(r, grid, 0, 0, 5, 5) }
        assertEquals(emptyList(), leftovers())
    }

    @Test
    fun pixelsInSeveralSquaresCloseTogetherOrFarApartEachGetTheirOwnValue() {
        // 2100 by 1100: three squares across and two down.
        val stored = { c: Int, l: Int -> if ((c + l) % 97 == 0) -9999.0 else (c * 5 + l * 3) % 9000.0 }
        val r = raster("大", "Int16", 2100, 1100, up, scale = 0.5, stored = stored)
        val grid = rasterGrid(r)
        // A band across where the squares meet, and single pixels far apart, the last one the raster's last.
        val pixels = (995..1004).flatMap { l -> (980..2010).map { c -> c to l } } + listOf(0 to 0, 700 to 20, 2099 to 1099, 1000 to 1000, 700 to 20)
        val read = pixelReads(r, grid, pixels)
        assertEquals(pixels.map { (c, l) -> stored(c, l).takeIf { it != -9999.0 }?.let { it * 0.5 } }, read)
        // Two owners of overlapping runs each get all of theirs.
        val runs = PixelRuns()
        for (l in 990..1009) { runs.add(0, l, 900, 1100); runs.add(1, l, 1000, 1200) }
        val sums = DoubleArray(2)
        val counts = IntArray(2)
        readRuns(r, grid, runs) { owner, c, l, v ->
            val own = stored(c, l)
            if (own == -9999.0) assertTrue(v.isNaN()) else { assertEquals(own * 0.5, v); sums[owner] += v; counts[owner]++ }
        }
        fun expected(from: Int, to: Int) = (990..1009).flatMap { l -> (from..to).map { c -> stored(c, l) } }.filter { it != -9999.0 }
        for ((owner, span) in listOf(900 to 1100, 1000 to 1200).withIndex()) {
            assertEquals(expected(span.first, span.second).size, counts[owner])
            assertEquals(expected(span.first, span.second).sum() * 0.5, sums[owner], 1e-6)
        }
    }

    @Test
    fun aMillionPixelsAreReadInOneGoWithinSeconds() {
        val r = raster("百万", "Float32", 1000, 1000, up, scale = 0.1) { c, l -> if (c == 500 && l == 500) -9999.0 else (c + l).toDouble() }
        val grid = rasterGrid(r)
        val start = System.nanoTime()
        val block = readWindow(r, grid, 0, 0, 1000, 1000)
        val ms = (System.nanoTime() - start) / 1_000_000
        android.util.Log.i("RasterBlocksTest", "a million pixels in $ms ms")
        assertEquals((999 + 999) * 0.1, block[999, 999], 1e-9)
        assertEquals((3 + 700) * 0.1, block[3, 700], 1e-9)
        assertNull(block[500, 500].takeUnless { it.isNaN() })
        assertTrue(ms < 20_000, "$ms ms")
    }
}
