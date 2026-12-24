package org.geocrew.storage

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log2
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.project.maps.TilePack
import org.geocrew.core.project.maps.TilePack.Wrong
import org.geocrew.core.project.maps.Warp
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset
import org.junit.runner.RunWith

/** Files of tiles as GDAL writes them, and as other programs leave them, read where they are. */
@RunWith(AndroidJUnit4::class)
class TilePacksTest {
    private lateinit var folder: File

    @BeforeTest
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        NativeData.setup(context)
        folder = File(context.cacheDir, "离线底图-${UUID.randomUUID()}").apply { mkdirs() }
    }

    @AfterTest
    fun tearDown() {
        folder.deleteRecursively()
    }

    // An image in colours over 114 E, 30 N, its middle.
    private val image: File by lazy {
        val dem = File(folder, "高程.tif").also { GeoCrewNative.makeTestRaster(it.path) }
        val colours = File(folder, "颜色.txt").apply { writeText("0% 0 60 255\n100% 255 0 0\nnv 0 0 0 0\n") }
        File(folder, "影像.tif").also { GeoCrewNative.run(arrayOf("raster", "color-map", "--color-map", colours.path, "--add-alpha", dem.path, it.path)) }
    }

    // The map's tile over 114 E, 30 N, by Web Mercator's formula: (114 / 360 + 1/2) and (1/2 - ln tan 60° / 2 pi) of the way across.
    private fun middle(z: Int): Pair<Int, Int> = (0.8166667 * (1 shl z)).toInt() to (0.4125752 * (1 shl z)).toInt()

    // How far in the image's pixels go: a pixel of the map is 156543.03 m at zoom 0 and half of it at each next one, in Web
    // Mercator's metres, which at 30 N are 1 / cos 30° of the ground's. The image GDAL makes itself has metres, 10 of them; the one
    // made for tests on a computer has degrees, of 111319.49 m.
    private val finest: Double by lazy {
        val pixel = runBlocking { Probe.inspect(InstrumentationRegistry.getInstrumentation().targetContext, image.path) }.getValue("pixel").jsonArray[0].jsonPrimitive.content.toDouble()
        log2(156543.03 / if (pixel < 1) pixel * 111319.49 else pixel / cos(Math.toRadians(30.0)))
    }

    private fun fits(z: Int) = z in floor(finest).toInt()..ceil(finest).toInt()

    private fun bytes(file: File) = file.readBytes().contentHashCode() to file.lastModified()

    private fun wrong(file: File, table: String? = null): Wrong = assertFailsWith<TilePack.Unusable>(file.name) { TilePacks.open(file, table).close() }.wrong

    @Test
    fun anMbTilesFileGivesItsTilesAndStaysAsItIs() {
        val file = File(folder, "全国 影像.mbtiles")
        GeoCrewNative.run(arrayOf("raster", "convert", "--of", "MBTiles", image.path, file.path))
        val before = bytes(file)
        TilePacks.open(file).use { pack ->
            val about = pack.about
            assertEquals(false, about.vector)
            assertNull(about.grid)
            assertTrue(fits(about.maxZoom), "$about")
            val (west, south, east, north) = assertNotNull(about.bounds)
            assertTrue(114.0 in west..east && 30.0 in south..north, "$about")
            val (x, y) = middle(about.maxZoom)
            val tile = assertNotNull(pack.tile(about.maxZoom, x, y))
            assertEquals(listOf(0x89, 'P'.code), tile.take(2).map { it.toInt() and 255 })
            assertNull(pack.tile(about.maxZoom, 0, 0))
            assertNull(pack.tile(3, 0, 0))
        }
        assertEquals(before, bytes(file), "not a byte of it is written")
        assertEquals(listOf<Any?>(null), TilePacks.tables(file))
    }

    @Test
    fun tilesInAGeoPackageAreFoundByTableWhateverTheirGrid() {
        val file = File(folder, "图.gpkg")
        GeoCrewNative.run(arrayOf("raster", "convert", "--of", "GPKG", "--co", "RASTER_TABLE=网格 1", "--co", "TILING_SCHEME=GoogleMapsCompatible", image.path, file.path))
        // One more in degrees, cut by a grid of its own.
        val degrees = File(folder, "度.tif")
        GeoCrewNative.run(arrayOf("raster", "reproject", "--dst-crs", "EPSG:4490", image.path, degrees.path))
        GeoCrewNative.run(arrayOf("raster", "convert", "--of", "GPKG", "--append", "--co", "RASTER_TABLE=du", "--co", "APPEND_SUBDATASET=YES", degrees.path, file.path))
        val before = bytes(file)
        assertEquals(listOf("网格 1", "du"), TilePacks.tables(file).map { it!!.first })
        TilePacks.open(file, "网格 1").use { pack ->
            assertNull(pack.about.grid, "the map's own grid")
            assertTrue(fits(pack.about.maxZoom), "${pack.about}")
            val (x, y) = middle(pack.about.maxZoom)
            assertNotNull(pack.tile(pack.about.maxZoom, x, y))
        }
        TilePacks.open(file, "du").use { pack ->
            val grid = assertNotNull(pack.about.grid)
            assertEquals("EPSG:4490", grid.crs.code)
            // The map's tile over the image's middle is made from tiles that are there.
            val near = floor(finest).toInt()
            val block = assertNotNull(grid.covering(Warp(grid.crs, near, middle(near).first, middle(near).second)))
            assertNotNull(pack.tile(block.level.id.toInt(), block.left, block.top))
            // Where the grid says the first tile is, is where GDAL has the image's corner.
            val level = grid.levels.last()
            assertTrue(abs(level.left - pack.about.bounds!![0]) < level.pixel && abs(level.top - pack.about.bounds!![3]) < level.pixel, "$level ${pack.about.bounds}")
        }
        assertEquals(before, bytes(file))
        assertFailsWith<IOException> { TilePacks.open(file, "没有这张").close() }
    }

    @Test
    fun whatIsNoPackSaysWhyAndIsNotTouched() {
        val features = File(folder, "工程.gpkg")
        VectorDataset.create(features.path).close()
        assertEquals(Wrong.NO_TILES, assertFailsWith<TilePack.Unusable> { TilePacks.tables(features) }.wrong)
        // Android would delete a database it finds damaged: this one is the user's.
        for (name in listOf("坏的.mbtiles", "坏的.gpkg")) {
            val broken = File(folder, name).apply { writeBytes("SQLite format 3\u0000".toByteArray() + ByteArray(5000) { (it * 7).toByte() }) }
            assertEquals(Wrong.DAMAGED, if (name.endsWith("gpkg")) assertFailsWith<TilePack.Unusable> { TilePacks.tables(broken) }.wrong else wrong(broken))
            assertTrue(broken.exists() && broken.length() == 5016L, name)
        }
        val html = File(folder, "网页.mbtiles").apply { writeText("<html>没下载成</html>") }
        assertEquals(Wrong.DAMAGED, wrong(html))
        assertTrue(html.exists())
        assertFailsWith<IOException> { TilePacks.open(File(folder, "没有.mbtiles")).close() }
    }

    private fun mbtiles(name: String, metadata: Map<String, String>, vararg tiles: Triple<Int, Int, Int>, body: ByteArray): File = File(folder, name).also { f ->
        SQLiteDatabase.openOrCreateDatabase(f, null).use { db ->
            // Columns with no type, as some programs make them.
            db.execSQL("CREATE TABLE metadata (name, value)")
            db.execSQL("CREATE TABLE tiles (zoom_level, tile_column, tile_row, tile_data)")
            for ((k, v) in metadata) db.execSQL("INSERT INTO metadata VALUES ('$k', '${v.replace("'", "''")}')")
            for ((z, x, y) in tiles) db.execSQL("INSERT INTO tiles VALUES ($z, $x, $y, X'${body.joinToString("") { "%02x".format(it) }}')")
        }
    }

    @Test
    fun shapesAreUnpackedAndWhatTheFileSaysWrongOfItselfIsPutRight() {
        val shapes = byteArrayOf(0x1a, 3, 0x78, 2, 1)
        val packed = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(shapes) } }.toByteArray()
        val file = mbtiles(
            "矢量.mbtiles", mapOf("name" to "", "format" to "pbf", "maxzoom" to "14", "bounds" to "180,90,-180,-90", "json" to """{"vector_layers":[{"id":"water"},{"id":"道路"}]}""", "attribution" to "© 乙"),
            Triple(2, 1, 3), Triple(3, 7, 0), body = packed,
        )
        TilePacks.open(file).use { pack ->
            assertEquals(listOf("矢量", true, 2, 3, null, listOf("water", "道路")), pack.about.let { listOf(it.name, it.vector, it.minZoom, it.maxZoom, it.bounds, it.layers) })
            assertEquals("© 乙", pack.about.credit.single().text)
            // Row 3 from the south of the four at zoom 2 is row 0 from the north.
            assertEquals(shapes.toList(), pack.tile(2, 1, 0)?.toList())
            assertEquals(shapes.toList(), pack.tile(3, 7, 7)?.toList())
            assertNull(pack.tile(2, 1, 3))
        }
        assertEquals(Wrong.KIND, wrong(mbtiles("地形.mbtiles", mapOf("format" to "terrain"), Triple(0, 0, 0), body = shapes)))
        assertEquals(Wrong.NO_TILES, wrong(mbtiles("空的.mbtiles", mapOf("format" to "png"), body = shapes)))
    }
}
