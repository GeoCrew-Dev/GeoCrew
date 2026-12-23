package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.LongWork
import org.geocrew.nativelib.GeoCrewNative
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Smaller copies of a big raster, a file of their own beside it.
@RunWith(AndroidJUnit4::class)
class PyramidsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-pyramids")
    private val journals = File(context.noBackupFilesDir, "journals-pyramids")
    private val outside = File(context.filesDir, "pyramids-outside")
    private lateinit var registry: ActionRegistry
    private var free = Long.MAX_VALUE

    // What happens while the registry's lock is let go, once GDAL is done.
    private var meanwhile: () -> Unit = {}

    @Before
    fun setUp() {
        NativeData.setup(context)
        for (dir in listOf(root, journals, outside)) dir.deleteRecursively()
        root.mkdirs()
        outside.mkdirs()
        val workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry()
        val aside = object : Aside by registry {
            override fun <T> aside(block: () -> T): T = registry.aside { block().also { meanwhile() } }
        }
        workspace.actions.forEach(registry::register)
        RasterActions(workspace, root, aside, freeSpace = { free }) { Probe.inspect(context, it.path) }.actions.forEach(registry::register)
        run(Workspace.CREATE, """{"name": "栅格", "language": "zh"}""")
    }

    private fun run(action: String, params: String = "{}", caller: Caller = Caller.USER): Outcome =
        runBlocking { registry.invoke(caller, action, Json.parseToJsonElement(params).jsonObject) }

    private fun code(o: Outcome) = (o as Outcome.Failed).code

    private fun raster(o: Outcome = run(Workspace.CURRENT)): JsonObject = (o as Outcome.Done).output.jsonObject.getValue("rasters").jsonArray.single().jsonObject

    private fun add(file: File) = raster(run(RasterActions.ADD, JsonObject(mapOf("path" to JsonPrimitive(file.path))).toString()))

    private val pyramid = """{"name": "影像"}"""

    // 6000 by 5000 pixels of one value, as big as it takes to be slow to draw; 30 MB, or next to nothing pressed.
    private fun big(file: File = File(outside, "影像.tif"), value: Int = 120): File {
        GeoCrewNative.run(
            arrayOf(
                "raster", "create", "--overwrite", "--size", "6000,5000", "--band-count", "1", "--ot", "Byte", "--crs", "EPSG:4547",
                "--bbox", "500000,3300000,560000,3350000", "--burn", "$value", "--co", "COMPRESS=DEFLATE", "--co", "TILED=YES", file.path,
            ),
        )
        return file
    }

    private fun overviews(file: File): List<List<Int>> =
        Json.parseToJsonElement(GeoCrewNative.run(arrayOf("raster", "info", "--format", "json", file.path))).jsonObject.getValue("bands").jsonArray.first().jsonObject["overviews"]
            ?.jsonArray.orEmpty().map { o -> o.jsonObject.getValue("size").jsonArray.map { it.jsonPrimitive.content.toInt() } }

    @Test
    fun aBigRasterGetsAPyramidBesideItAndItsFileStaysAsItWas() {
        val tif = big()
        val bytes = tif.readBytes()
        // A quarter of 30 million bytes, a quarter of that, and on: a third, and a tenth of that for the edges of tiles.
        assertEquals("11000000", add(tif).getValue("wants_pyramid").jsonPrimitive.content)
        assertEquals(RasterActions.OUTSIDE, code(run(RasterActions.PYRAMID, pyramid, Caller.AI)), "the AI writes in the GeoCrew folder only")
        assertEquals(RasterActions.NOT_FOUND, code(run(RasterActions.PYRAMID, """{"name": "没有"}""")))

        val done = raster(run(RasterActions.PYRAMID, pyramid))
        assertNull(done["wants_pyramid"])
        assertEquals(setOf("影像.tif", "影像.tif.ovr"), outside.list()!!.toSet(), "and nothing else is left there")
        assertTrue(bytes.contentEquals(tif.readBytes()))
        val levels = overviews(tif)
        assertEquals(listOf(3000, 2500), levels.first())
        assertTrue(levels.last().all { it <= 400 }, "down to a few tiles: $levels")
        assertTrue(File(outside, "影像.tif.ovr").length() in 1..11_000_000L)

        // Asked again, it is left alone.
        val made = fileVersion(File(outside, "影像.tif.ovr"))
        assertIs<Outcome.Done>(run(RasterActions.PYRAMID, pyramid))
        assertEquals(made, fileVersion(File(outside, "影像.tif.ovr")))
        // What the map draws is there under the other way of writing the path too, which has the library open the file anew.
        println("a tile zoomed out took ${tile(File(outside, "./影像.tif"))} ms with the pyramid")
    }

    private fun tile(file: File): Long {
        val from = System.nanoTime()
        // The tile of zoom 8 around 114.3° E, 30° N.
        val png = try { GeoCrewNative.renderTile(file.path, 8, 209, 105) } catch (_: NotImplementedError) { return -1 }
        assertTrue(png.isNotEmpty())
        return (System.nanoTime() - from) / 1_000_000
    }

    @Test
    fun aSmallOneOrOneWithItsOwnIsNotAskedFor() {
        val small = TestRasters.make(File(outside, "小.tif"), "Int16", 40, 30) { c, l -> (c + l).toDouble() }
        assertNull(add(small)["wants_pyramid"])
        run(RasterActions.REMOVE, """{"name": "小"}""")
        val tif = big()
        GeoCrewNative.run(arrayOf("raster", "overview", "add", tif.path))
        assertNull(add(tif)["wants_pyramid"], "they are in the file itself")
    }

    @Test
    fun heightsAreAveragedAndNoDataIsNot() {
        // Rows of -20 and 40, and a corner of no data: averaged two by two, 10, with none of the -9999 in it.
        val dem = TestRasters.make(File(outside, "影像.tif"), "Float32", 1200, 1000) { c, l -> if (c < 301 && l < 301) TestRasters.NO_DATA else if (l % 2 == 0) -20.0 else 40.0 }
        val part = assertNotNull(Pyramids.make(dem, palette = false))
        assertTrue(part.renameTo(Pyramids.fileOf(dem)))
        val half = File(outside, "half.tif")
        GeoCrewNative.run(arrayOf("raster", "convert", "--of", "GTiff", Pyramids.fileOf(dem).path, half.path))
        val (low, high) = assertNotNull(RasterActions.rangeOf(half))
        // Where the corner's edge cuts a square, its good row alone counts: 40.
        assertTrue(abs(low - 10) < 1e-4 && high in 10.0..40.0, "$low to $high")
    }

    @Test
    fun whatCannotBeMadeLeavesNothing() {
        val tif = big()
        add(tif)
        free = 60_000_000
        assertEquals(RasterActions.NO_SPACE, code(run(RasterActions.PYRAMID, pyramid)))
        free = Long.MAX_VALUE
        // Another file took its place while GDAL worked: the pyramid shows the old one.
        meanwhile = { big(value = 7); tif.setLastModified(tif.lastModified() + 5000) }
        assertEquals(RasterActions.NOT_MADE, code(run(RasterActions.PYRAMID, pyramid)))
        assertEquals(listOf("影像.tif"), outside.list()!!.toList())
        // Stopped by the user while GDAL worked.
        val work = LongWork()
        meanwhile = { work.stop() }
        val stopped = runCatching {
            runBlocking { withContext(LongWork.current.asContextElement(work)) { registry.invoke(Caller.USER, RasterActions.PYRAMID, Json.parseToJsonElement(pyramid).jsonObject) } }
        }
        assertIs<LongWork.Stopped>(stopped.exceptionOrNull())
        assertEquals(listOf("影像.tif"), outside.list()!!.toList())
        // The project closed meanwhile: the pyramid is whole and stays, and the action touches no project.
        meanwhile = { run(Workspace.CLOSE) }
        assertIs<Outcome.Done>(run(RasterActions.PYRAMID, pyramid))
        assertTrue(Pyramids.fileOf(tif).exists())
        meanwhile = {}
        assertNull(raster(run(Workspace.OPEN, """{"name": "栅格"}"""))["wants_pyramid"])
    }

    @Test
    fun aPyramidOfTheFileBeforeGoesAndOneFromElsewhereStays() {
        val tif = big()
        add(tif)
        run(RasterActions.PYRAMID, pyramid)
        // Read again as it is: nothing changes.
        run(RasterActions.REFRESH, pyramid)
        assertTrue(Pyramids.fileOf(tif).exists())
        // Another file in its place: the pyramid would show the old picture.
        fun replace(value: Int) {
            val kept = Pyramids.fileOf(tif).readBytes().takeIf { Pyramids.fileOf(tif).exists() }
            tif.delete()
            big(value = value)
            tif.setLastModified(tif.lastModified() + 10_000L * value)
            // GDAL takes the pyramid away with the raster it writes over; another app may not.
            if (kept != null && !Pyramids.fileOf(tif).exists()) Pyramids.fileOf(tif).writeBytes(kept)
        }
        val made = Pyramids.fileOf(tif).lastModified()
        replace(7)
        Pyramids.fileOf(tif).setLastModified(made)
        assertEquals("11000000", raster(run(RasterActions.REFRESH, pyramid)).getValue("wants_pyramid").jsonPrimitive.content)
        assertFalse(Pyramids.fileOf(tif).exists())
        // One the app did not make is the user's own.
        GeoCrewNative.run(arrayOf("raster", "overview", "add", "--external", tif.path))
        replace(9)
        assertNull(raster(run(RasterActions.REFRESH, pyramid))["wants_pyramid"])
        assertTrue(Pyramids.fileOf(tif).exists())
    }
}
