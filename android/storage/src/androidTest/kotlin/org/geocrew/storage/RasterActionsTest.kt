package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.nativelib.GeoCrewNative
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Rasters under a project's layers: probed in their own process first, then kept by path in the project.
@RunWith(AndroidJUnit4::class)
class RasterActionsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-rasters")
    private val journals = File(context.noBackupFilesDir, "journals-rasters")
    private val outside = File(context.filesDir, "rasters-outside")
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        for (dir in listOf(root, journals, outside)) dir.deleteRecursively()
        root.mkdirs()
        outside.mkdirs()
        val workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            RasterActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
        }
    }

    private fun run(action: String, params: String = "{}", caller: Caller = Caller.USER): Outcome =
        runBlocking { registry.invoke(caller, action, Json.parseToJsonElement(params).jsonObject) }

    private fun rasters(o: Outcome): List<JsonObject> = (o as Outcome.Done).output.jsonObject.getValue("rasters").jsonArray.map { it.jsonObject }

    private fun json(file: File) = Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(file.path))

    @Test
    fun rastersAreAddedShownAndTakenOut() {
        val tif = File(outside, "影像.tif")
        GeoCrewNative.makeTestRaster(tif.path)
        assertEquals(RasterActions.NO_PROJECT, (run(RasterActions.ADD, """{"path": ${json(tif)}}""") as Outcome.Failed).code)
        run(Workspace.CREATE, """{"name": "栅格", "language": "zh"}""")

        val added = rasters(run(RasterActions.ADD, """{"path": ${json(tif)}}""")).single()
        assertEquals("影像", added.getValue("name").jsonPrimitive.content, "named after the file")
        assertEquals(tif.canonicalPath, added.getValue("path").jsonPrimitive.content)
        assertEquals("raster", added.getValue("info").jsonObject.getValue("kind").jsonPrimitive.content)
        val again = rasters(run(RasterActions.ADD, """{"path": ${json(tif)}}"""))
        assertEquals(listOf("影像 2", "影像"), again.map { it.getValue("name").jsonPrimitive.content }, "numbered, newest on top")

        val shown = rasters(run(RasterActions.DISPLAY, """{"name": "影像", "visible": false, "opacity": 0.5}""")).single { it.getValue("name").jsonPrimitive.content == "影像" }
        assertEquals(listOf("false", "0.5"), listOf("visible", "opacity").map { shown.getValue(it).jsonPrimitive.content })
        assertEquals("default", shown.getValue("render").jsonPrimitive.content, "drawn as it is until told otherwise")
        val shaded = rasters(run(RasterActions.DISPLAY, """{"name": "影像", "render": "hillshade"}""")).single { it.getValue("name").jsonPrimitive.content == "影像" }
        assertEquals("hillshade", shaded.getValue("render").jsonPrimitive.content)
        assertEquals("0.5", shaded.getValue("opacity").jsonPrimitive.content, "the rest of the display stays")
        assertIs<Outcome.Invalid>(run(RasterActions.DISPLAY, """{"name": "影像", "render": "contours"}"""))
        val lit = rasters(run(RasterActions.DISPLAY, """{"name": "影像", "light": "nw"}""")).single { it.getValue("name").jsonPrimitive.content == "影像" }
        assertEquals(listOf("hillshade", "nw"), listOf("render", "light").map { lit.getValue(it).jsonPrimitive.content }, "the light alone changes, the shading stays")
        assertIs<Outcome.Invalid>(run(RasterActions.DISPLAY, """{"name": "影像", "light": "up"}"""))
        assertEquals("terrain", lit.getValue("ramp").jsonPrimitive.content, "a relief runs through the terrain colours until told otherwise")
        val earthy = rasters(run(RasterActions.DISPLAY, """{"name": "影像", "render": "relief", "ramp": "earth"}""")).single { it.getValue("name").jsonPrimitive.content == "影像" }
        assertEquals(listOf("relief", "nw", "earth"), listOf("render", "light", "ramp").map { earthy.getValue(it).jsonPrimitive.content }, "the light is kept for the next hillshade")
        assertIs<Outcome.Invalid>(run(RasterActions.DISPLAY, """{"name": "影像", "ramp": "rainbow"}"""))

        // Kept in the project: open it again and they are there; taken out, the file stays.
        run(Workspace.CLOSE)
        val reopened = rasters(run(Workspace.OPEN, """{"name": "栅格"}"""))
        assertEquals(2, reopened.size)
        assertEquals("nw", reopened.single { it.getValue("name").jsonPrimitive.content == "影像" }.getValue("light").jsonPrimitive.content)
        assertEquals("earth", reopened.single { it.getValue("name").jsonPrimitive.content == "影像" }.getValue("ramp").jsonPrimitive.content)
        assertEquals(listOf("影像"), rasters(run(RasterActions.REMOVE, """{"name": "影像 2"}""")).map { it.getValue("name").jsonPrimitive.content })
        assertTrue(tif.exists())
    }

    /** A map of tiles in one file, as other map apps give to take along (ADR 0015): added like any raster, and drawn where the image it was made from is. */
    @Test
    fun aRasterOnADatumThatComesOnlyByEstimateSaysSo() {
        run(Workspace.CREATE, """{"name": "栅格", "language": "zh"}""")
        // As ArcGIS writes them beside a grid.
        val beijing = """GEOGCS["GCS_Beijing_1954",DATUM["D_Beijing_1954",SPHEROID["Krasovsky_1940",6378245.0,298.3]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]"""
        val xian = """GEOGCS["GCS_Xian_1980",DATUM["D_Xian_1980",SPHEROID["Xian_1980",6378140.0,298.257]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]"""
        val wgs84 = """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]"""
        for ((name, prj) in mapOf("北京54" to beijing, "西安80" to xian, "WGS84" to wgs84)) {
            val file = File(outside, "$name.asc").apply { writeText("ncols 2\nnrows 2\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\n1 2\n3 4\n") }
            File(outside, "$name.prj").writeText(prj)
            val done = (run(RasterActions.ADD, """{"path": ${json(file)}}""") as Outcome.Done).output.jsonObject
            assertEquals(name != "WGS84", done[RasterActions.ROUGH] != null, name)
        }
    }

    @Test
    fun anMbTilesFileIsDrawnWhereItsImageIs() {
        val dem = File(outside, "高程.tif")
        GeoCrewNative.makeTestRaster(dem.path)
        val colours = File(outside, "颜色.txt").apply { writeText("0% 0 60 255\n50% 255 255 0\n100% 255 0 0\nnv 0 0 0 0\n") }
        val image = File(outside, "影像.tif")
        GeoCrewNative.run(arrayOf("raster", "color-map", "--color-map", colours.path, "--add-alpha", dem.path, image.path))
        val tiles = File(outside, "底图.mbtiles")
        GeoCrewNative.run(arrayOf("raster", "convert", "--of", "MBTiles", image.path, tiles.path))
        val before = tiles.readBytes()
        val around = outside.list().orEmpty().toSet()

        run(Workspace.CREATE, """{"name": "栅格", "language": "zh"}""")
        val added = rasters(run(RasterActions.ADD, """{"path": ${json(tiles)}}""")).single()
        assertEquals("底图", added.getValue("name").jsonPrimitive.content)

        // Tile by tile, against the image itself drawn there: the same colours at the same places, but for the odd edge.
        for ((z, x, y) in listOf(Triple(10, 836, 422), Triple(9, 418, 211))) {
            fun drawn(file: File) = GeoCrewNative.renderTile(file.path, z, x, y).let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)!! }
            val (a, b) = drawn(image) to drawn(tiles)
            assertEquals(a.width to a.height, b.width to b.height)
            val both = (0 until a.width).flatMap { i -> (0 until a.height).map { j -> a.getPixel(i, j) to b.getPixel(i, j) } }
            val solid = both.filter { (p, _) -> p ushr 24 == 255 }
            assertTrue(solid.size > 500, "${solid.size} solid at $z")
            val like = solid.count { (p, q) -> q ushr 24 > 200 && listOf(16, 8, 0).all { kotlin.math.abs(((p shr it) and 255) - ((q shr it) and 255)) < 40 } }
            assertTrue(like > solid.size * 9 / 10, "at zoom $z $like of ${solid.size} are alike")
        }
        assertTrue(before.contentEquals(tiles.readBytes()), "only read")
        assertEquals(around, outside.list().orEmpty().toSet(), "and nothing is left beside it")
    }

    @Test
    fun aReliefCanBeBrokenIntoBandsAtHeights() {
        val tif = File(outside, "高程.tif")
        GeoCrewNative.makeTestRaster(tif.path)
        run(Workspace.CREATE, """{"name": "栅格", "language": "zh"}""")
        run(RasterActions.ADD, """{"path": ${json(tif)}}""")
        fun breaks(o: Outcome) = rasters(o).single().getValue("breaks").jsonArray.map { it.jsonPrimitive.content.toDouble() }
        assertEquals(emptyList<Double>(), breaks(run(Workspace.CURRENT)), "a smooth run of colours until told otherwise")

        val banded = run(RasterActions.DISPLAY, """{"name": "高程", "render": "relief", "breaks": [500, 1000.5, 2000]}""")
        assertEquals(listOf(500.0, 1000.5, 2000.0), breaks(banded))
        assertEquals("relief", rasters(banded).single().getValue("render").jsonPrimitive.content)
        assertEquals(listOf(500.0, 1000.5, 2000.0), breaks(run(RasterActions.DISPLAY, """{"name": "高程", "ramp": "earth"}""")), "kept when the colours change")
        assertIs<Outcome.Failed>(run(RasterActions.DISPLAY, """{"name": "高程", "breaks": [1000, 500]}"""), "they rise")
        assertIs<Outcome.Failed>(run(RasterActions.DISPLAY, """{"name": "高程", "breaks": [${(1..13).joinToString()}]}"""), "at most 12")
        assertIs<Outcome.Invalid>(run(RasterActions.DISPLAY, """{"name": "高程", "breaks": ["高"]}"""))
        assertEquals(listOf(500.0, 1000.5, 2000.0), breaks(run(Workspace.CURRENT)), "a refused change changes nothing")

        // Kept in the project; none again, a smooth run.
        run(Workspace.CLOSE)
        assertEquals(listOf(500.0, 1000.5, 2000.0), breaks(run(Workspace.OPEN, """{"name": "栅格"}""")))
        assertEquals(emptyList<Double>(), breaks(run(RasterActions.DISPLAY, """{"name": "高程", "breaks": []}""")))
    }

    @Test
    fun aReliefCanBeShadedToo() {
        val tif = File(outside, "高程.tif")
        GeoCrewNative.makeTestRaster(tif.path)
        run(Workspace.CREATE, """{"name": "栅格", "language": "zh"}""")
        run(RasterActions.ADD, """{"path": ${json(tif)}}""")
        fun shade(o: Outcome) = rasters(o).single().getValue("shade").jsonPrimitive.content
        assertEquals("false", shade(run(Workspace.CURRENT)), "not shaded until told")
        val shaded = rasters(run(RasterActions.DISPLAY, """{"name": "高程", "render": "relief", "shade": true, "light": "se"}""")).single()
        assertEquals(listOf("relief", "true", "se"), listOf("render", "shade", "light").map { shaded.getValue(it).jsonPrimitive.content })
        assertIs<Outcome.Invalid>(run(RasterActions.DISPLAY, """{"name": "高程", "shade": "yes"}"""))
        run(Workspace.CLOSE)
        assertEquals("true", shade(run(Workspace.OPEN, """{"name": "栅格"}""")), "kept in the project")
        assertEquals("false", shade(run(RasterActions.DISPLAY, """{"name": "高程", "shade": false}""")))
    }

    @Test
    fun rastersCanBePutInAnotherOrder() {
        val tif = File(outside, "影像.tif")
        GeoCrewNative.makeTestRaster(tif.path)
        run(Workspace.CREATE, """{"name": "栅格", "language": "zh"}""")
        repeat(3) { run(RasterActions.ADD, """{"path": ${json(tif)}}""") }
        fun names(o: Outcome) = rasters(o).map { it.getValue("name").jsonPrimitive.content }
        assertEquals(listOf("影像 3", "影像 2", "影像"), names(run(Workspace.CURRENT)), "newest on top")

        assertEquals(listOf("影像", "影像 3", "影像 2"), names(run(RasterActions.MOVE, """{"name": "影像", "to": 0}""")), "the first added now on top")
        assertEquals(listOf("影像 3", "影像 2", "影像"), names(run(RasterActions.MOVE, """{"name": "影像", "to": 2}""")), "and back to the bottom")
        assertEquals(listOf("影像 2", "影像 3", "影像"), names(run(RasterActions.MOVE, """{"name": "影像 2", "to": 0}""")))
        assertIs<Outcome.Failed>(run(RasterActions.MOVE, """{"name": "影像", "to": 3}"""), "no such place")
        assertIs<Outcome.Failed>(run(RasterActions.MOVE, """{"name": "无", "to": 0}"""), "no such raster")

        // Kept in the project; one added since goes on top.
        run(Workspace.CLOSE)
        assertEquals(listOf("影像 2", "影像 3", "影像"), names(run(Workspace.OPEN, """{"name": "栅格"}""")))
        assertEquals(listOf("影像 4", "影像 2", "影像 3", "影像"), names(run(RasterActions.ADD, """{"path": ${json(tif)}}""")))
    }

    @Test
    fun onlyRastersThatKnowWhereTheyAreGoIn() {
        run(Workspace.CREATE, """{"name": "栅格", "language": "zh"}""")
        val points = File(outside, "点.geojson").apply {
            writeText("""{"type": "FeatureCollection", "features": [{"type": "Feature", "geometry": {"type": "Point", "coordinates": [114, 30]}, "properties": {}}]}""")
        }
        assertEquals(RasterActions.NOT_RASTER, (run(RasterActions.ADD, """{"path": ${json(points)}}""") as Outcome.Failed).code)
        val broken = File(outside, "坏的.tif").apply { writeText("not a raster") }
        assertEquals(RasterActions.UNREADABLE, (run(RasterActions.ADD, """{"path": ${json(broken)}}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_FOUND, (run(RasterActions.ADD, """{"path": ${json(File(outside, "无.tif"))}}""") as Outcome.Failed).code)

        // The AI adds only files in the GeoCrew folder.
        val tif = File(outside, "影像.tif")
        GeoCrewNative.makeTestRaster(tif.path)
        assertEquals(RasterActions.OUTSIDE, (run(RasterActions.ADD, """{"path": ${json(tif)}}""", Caller.AI) as Outcome.Failed).code)
        val inside = tif.copyTo(File(root, "影像.tif"))
        assertIs<Outcome.Done>(run(RasterActions.ADD, """{"path": ${json(inside)}}""", Caller.AI))
    }

    @Test
    fun aFilePutInARastersPlaceIsReadAgain() {
        run(Workspace.CREATE, """{"name": "栅格", "language": "zh"}""")
        val tif = File(outside, "影像.tif")
        GeoCrewNative.makeTestRaster(tif.path)
        fun version(o: Outcome) = rasters(o).single().getValue("info").jsonObject.getValue(RasterActions.FILE_VERSION).jsonPrimitive.content
        val first = version(run(RasterActions.ADD, """{"path": ${json(tif)}}"""))
        assertEquals(fileVersion(tif), first, "the version of the file the probe read is kept")

        // Another file in its place: read again, its new version kept.
        tif.delete()
        GeoCrewNative.makeTestRaster(tif.path)
        tif.setLastModified(tif.lastModified() + 60_000)
        assertEquals(fileVersion(tif), version(run(RasterActions.REFRESH, """{"name": "影像"}""")))

        // One that is no raster any more is refused, and what was known stays.
        val known = fileVersion(tif)
        tif.writeText("not a raster")
        assertIs<Outcome.Failed>(run(RasterActions.REFRESH, """{"name": "影像"}"""))
        run(Workspace.CLOSE)
        assertEquals(known, version(run(Workspace.OPEN, """{"name": "栅格"}""")))
        assertEquals(RasterActions.NOT_FOUND, (run(RasterActions.REFRESH, """{"name": "无"}""") as Outcome.Failed).code)
    }

    @Test
    fun aDemPutInItsPlaceGetsItsOwnLowestAndHighestNotThoseOfTheSideFile() {
        run(Workspace.CREATE, """{"name": "栅格", "language": "zh"}""")
        val dem = File(outside, "高程.asc")
        val prj = """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]"""
        File(outside, "高程.prj").writeText(prj)
        dem.writeText("ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" + "0 1000 2000 3000 4500\n".repeat(5))
        run(RasterActions.ADD, """{"path": ${json(dem)}}""")
        // GDAL's side file still says 0 .. 4500, as it did for the old DEM.
        val side = File(outside, "高程.asc.aux.xml").apply {
            writeText(
                "<PAMDataset><PAMRasterBand band=\"1\"><Metadata><MDI key=\"STATISTICS_MINIMUM\">0</MDI>" +
                    "<MDI key=\"STATISTICS_MAXIMUM\">4500</MDI></Metadata></PAMRasterBand></PAMDataset>",
            )
        }
        // The new DEM: one cell with no data, a negative height, a tiny one and one spike far above the rest. Read by
        // eye from the rows: lowest -12.5, highest 8848.86 (kept as a 32-bit float, so to about a thousandth).
        dem.writeText(
            "ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" +
                "-12.5 -9999 3.75 0.0003 2\n1 1 1 1 1\n0 0 8848.86 0 0\n1 2 3 4 5\n1 2 3 4 5\n",
        )
        dem.setLastModified(dem.lastModified() + 60_000)
        val info = rasters(run(RasterActions.REFRESH, """{"name": "高程"}""")).single().getValue("info").jsonObject
        val range = info.getValue(RasterActions.RANGE).jsonArray.map { it.jsonPrimitive.content.toDouble() }
        assertEquals(-12.5, range[0], 1e-9, "not the side file's 0, and no data is passed over")
        assertEquals(8848.86, range[1], 1e-3)
        assertTrue(side.exists() && "STATISTICS_MAXIMUM" in side.readText(), "the user's side file stays")
        // Read again with nothing changed: the same.
        val again = rasters(run(RasterActions.REFRESH, """{"name": "高程"}""")).single().getValue("info").jsonObject
        assertEquals(info.getValue(RasterActions.RANGE), again.getValue(RasterActions.RANGE))
    }
}
