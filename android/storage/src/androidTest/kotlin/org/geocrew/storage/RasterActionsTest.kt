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
import org.geocrew.core.edit.Editing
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
    fun theValueOfARasterIsTakenToEachPoint() {
        // Where a place falls on a raster of 5 by 5 pixels of 10 m from (100, 200), and the values GDAL reads there.
        val grid = listOf(100.0, 10.0, 0.0, 200.0, 0.0, -10.0)
        assertEquals(0.5 to 0.5, pixelOf(grid, 5, 5, 105.0, 195.0))
        assertEquals(4.5 to 2.0, pixelOf(grid, 5, 5, 145.0, 180.0))
        assertEquals(null, pixelOf(grid, 5, 5, 150.0, 195.0), "the right edge is off it")
        assertEquals(null, pixelOf(grid, 5, 5, 105.0, 201.0), "above the top")
        assertEquals(null, pixelOf(listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0), 5, 5, 0.0, 0.0), "no layout")
        assertEquals(
            listOf(12.5, null, null),
            pixelValues(
                """{"type": "FeatureCollection", "features": [
                    {"type": "Feature", "properties": {"bands": [{"band_number": 1, "raw_value": 12.5, "unscaled_value": 12.5}]}},
                    {"type": "Feature", "properties": {"bands": [{"band_number": 1, "raw_value": -9999, "unscaled_value": -9999.0}]}},
                    {"type": "Feature", "properties": {}}]}""",
                -9999.0,
            ),
        )

        // Heights by row from the north, 10s to 50s, the last pixel no data.
        val dem = File(outside, "高程.asc")
        dem.writeText(
            "ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" +
                "10 11 12 13 14\n20 21 22 23 24\n30 31 32 33 34\n40 41 42 43 44\n50 51 52 53 -9999\n",
        )
        File(outside, "高程.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        val picture = File(outside, "影像.tif")
        GeoCrewNative.makeTestRaster(picture.path)
        run(Workspace.CREATE, """{"name": "取值", "language": "zh"}""")
        run(RasterActions.ADD, """{"path": ${json(dem)}}""")
        run(RasterActions.ADD, """{"path": ${json(picture)}}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        for ((point, xy) in listOf("A" to "116.0005, 40.0045", "B" to "116.0025, 40.0035", "C" to "116.0045, 40.0005", "D" to "116.01, 40.0025", "E" to "116.0035, 40.0005")) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"点名": "$point"}}""")
        }
        assertEquals(RasterActions.UNSAVED, (run(RasterActions.SAMPLE, """{"name": "高程", "layer": "采样点"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(RasterActions.NOT_FOUND, (run(RasterActions.SAMPLE, """{"name": "坡度", "layer": "采样点"}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NO_LAYER, (run(RasterActions.SAMPLE, """{"name": "高程", "layer": "钻孔"}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_POINTS, (run(RasterActions.SAMPLE, """{"name": "高程", "layer": "路线"}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_HEIGHTS, (run(RasterActions.SAMPLE, """{"name": "影像", "layer": "采样点"}""") as Outcome.Failed).code)

        val about = (run(RasterActions.SAMPLE, """{"name": "高程", "layer": "采样点"}""") as Outcome.Done).output.jsonObject
        assertEquals(2, about.getValue("left_out").jsonPrimitive.content.toInt(), "one off the raster, one where it has no data")
        assertEquals("POINT", about.getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "采样点_values" }.getValue("geometry").jsonPrimitive.content.uppercase())
        fun values(layer: String, field: String) = (run(Workspace.FEATURES, """{"layer": "$layer"}""") as Outcome.Done).output.jsonObject
            .getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
            .associate { it.getValue("点名").jsonPrimitive.content to (it[field] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull() }
        assertEquals(mapOf("A" to 10.0, "B" to 22.0, "C" to null, "D" to null, "E" to 53.0), values("采样点_values", "高程"))

        // The field and the layer named as asked; a field the layer has is numbered.
        run(RasterActions.SAMPLE, """{"name": "高程", "layer": "采样点", "field": "点名", "new_layer": "采样点_values"}""")
        assertEquals(10.0, values("采样点_values 2", "点名2")["A"])
    }

    @Test
    fun aProfileOfARasterIsTakenAlongEachLine() {
        fun line(vararg xy: Double) = xy.toList().chunked(2).map { doubleArrayOf(it[0], it[1]) }
        assertEquals(listOf(0.0, 4.0, 8.0, 10.0), profilePlaces(line(0.0, 0.0, 10.0, 0.0), 4.0).map { it[2] }, "the end too")
        assertEquals(listOf(0.0, 5.0, 10.0), profilePlaces(line(0.0, 0.0, 10.0, 0.0), 5.0).map { it[2] }, "an end on a step once")

        // Heights by row from the north, 10s to 50s, the last pixel no data.
        val dem = File(outside, "高程.asc")
        dem.writeText(
            "ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" +
                "10 11 12 13 14\n20 21 22 23 24\n30 31 32 33 34\n40 41 42 43 44\n50 51 52 53 -9999\n",
        )
        File(outside, "高程.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        val picture = File(outside, "影像.tif")
        GeoCrewNative.makeTestRaster(picture.path)
        run(Workspace.CREATE, """{"name": "剖面", "language": "zh"}""")
        run(RasterActions.ADD, """{"path": ${json(dem)}}""")
        run(RasterActions.ADD, """{"path": ${json(picture)}}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "剖面线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "剖面线"}""")
        run(Editing.ADD, """{"layer": "剖面线", "geometry": {"type": "LineString", "coordinates": [[116.0005, 40.0045], [116.0045, 40.0045]]}, "properties": {"名称": "P1"}}""")
        run(Editing.ADD, """{"layer": "剖面线", "geometry": {"type": "LineString", "coordinates": [[116.006, 40.0], [116.007, 40.0]]}, "properties": {"名称": "P2"}}""")
        assertEquals(RasterActions.UNSAVED, (run(RasterActions.PROFILE, """{"name": "高程", "layer": "剖面线", "metres": 90}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(RasterActions.NOT_FOUND, (run(RasterActions.PROFILE, """{"name": "坡度", "layer": "剖面线", "metres": 90}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NO_LAYER, (run(RasterActions.PROFILE, """{"name": "高程", "layer": "钻孔", "metres": 90}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_LINES, (run(RasterActions.PROFILE, """{"name": "高程", "layer": "采样点", "metres": 90}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_HEIGHTS, (run(RasterActions.PROFILE, """{"name": "影像", "layer": "剖面线", "metres": 90}""") as Outcome.Failed).code)

        val about = (run(RasterActions.PROFILE, """{"name": "高程", "layer": "剖面线", "metres": 90, "language": "zh"}""") as Outcome.Done).output.jsonObject
        assertEquals(2, about.getValue("left_out").jsonPrimitive.content.toInt(), "the line off the raster")
        val points = (run(Workspace.FEATURES, """{"layer": "剖面线_profile"}""") as Outcome.Done).output.jsonObject
            .getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
        val first = points.filter { it.getValue("名称").jsonPrimitive.content == "P1" }
        assertEquals(listOf(10.0, 11.0, 12.0, 13.0, 14.0), first.map { (it["高程"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull() })
        val along = first.map { it.getValue("距离_米").jsonPrimitive.content.toDouble() }
        assertEquals(listOf(0.0, 90.0, 180.0, 270.0), along.take(4))
        assertTrue(along[4] in 335.0..348.0, "the end, about 341 m on: ${along[4]}")
        assertEquals(2, points.count { it.getValue("名称").jsonPrimitive.content == "P2" })
    }

    @Test
    fun statisticsOfARasterAreTakenInEachArea() {
        // Heights by row from the north, 10s to 50s, the last pixel no data.
        val dem = File(outside, "高程.asc")
        dem.writeText(
            "ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" +
                "10 11 12 13 14\n20 21 22 23 24\n30 31 32 33 34\n40 41 42 43 44\n50 51 52 53 -9999\n",
        )
        val wgs84 = """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]"""
        File(outside, "高程.prj").writeText(wgs84)
        // 300 by 300 pixels: more than are read at once.
        val big = File(outside, "大.asc")
        big.writeText("ncols 300\nnrows 300\nxllcorner 117.0\nyllcorner 40.0\ncellsize 0.001\n" + "1 ".repeat(300).plus("\n").repeat(300))
        File(outside, "大.prj").writeText(wgs84)
        val picture = File(outside, "影像.tif")
        GeoCrewNative.makeTestRaster(picture.path)
        run(Workspace.CREATE, """{"name": "统计", "language": "zh"}""")
        run(RasterActions.ADD, """{"path": ${json(dem)}}""")
        run(RasterActions.ADD, """{"path": ${json(big)}}""")
        run(RasterActions.ADD, """{"path": ${json(picture)}}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "单元", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "单元"}""")
        fun box(name: String, west: Double, south: Double, east: Double, north: Double) = run(
            Editing.ADD,
            """{"layer": "单元", "geometry": {"type": "Polygon", "coordinates": [[[$west, $south], [$east, $south], [$east, $north], [$west, $north], [$west, $south]]]}, "properties": {"名称": "$name"}}""",
        )
        box("西北", 116.0, 40.003, 116.002, 40.005)
        box("东南", 116.003, 40.0, 116.005, 40.002)
        box("外面", 116.01, 40.0, 116.02, 40.01)
        assertEquals(RasterActions.UNSAVED, (run(RasterActions.ZONAL, """{"name": "高程", "layer": "单元"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(RasterActions.NOT_FOUND, (run(RasterActions.ZONAL, """{"name": "坡度", "layer": "单元"}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NO_LAYER, (run(RasterActions.ZONAL, """{"name": "高程", "layer": "钻孔"}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_AREAS, (run(RasterActions.ZONAL, """{"name": "高程", "layer": "采样点"}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_HEIGHTS, (run(RasterActions.ZONAL, """{"name": "影像", "layer": "单元"}""") as Outcome.Failed).code)

        val about = (run(RasterActions.ZONAL, """{"name": "高程", "layer": "单元", "language": "zh"}""") as Outcome.Done).output.jsonObject
        assertEquals(1, about.getValue("left_out").jsonPrimitive.content.toInt(), "the area off the raster")
        val areas = (run(Workspace.FEATURES, """{"layer": "单元_stats"}""") as Outcome.Done).output.jsonObject
            .getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
            .associateBy { it.getValue("名称").jsonPrimitive.content }
        fun stat(area: String, field: String) = (areas.getValue(area)[field] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()
        assertEquals(listOf(4.0, 10.0, 21.0, 15.5), listOf("像元数", "最小值", "最大值", "平均值").map { stat("西北", it) })
        assertEquals(listOf(3.0, 43.0, 53.0), listOf("像元数", "最小值", "最大值").map { stat("东南", it) }, "the pixel of no data left out")
        assertEquals(46.67, stat("东南", "平均值")!!, 0.01)
        assertEquals(listOf(0.0, null, null, null), listOf("像元数", "最小值", "最大值", "平均值").map { stat("外面", it) })

        // None of the three lies on the big raster; an area over all of it is too many pixels.
        val whole = (run(RasterActions.ZONAL, """{"name": "大", "layer": "单元", "new_layer": "大统计"}""") as Outcome.Done).output.jsonObject
        assertEquals(3, whole.getValue("left_out").jsonPrimitive.content.toInt())
        run(Editing.START, """{"layer": "单元"}""")
        box("全部", 117.0, 40.0, 117.3, 40.3)
        run(Editing.SAVE_ALL)
        assertEquals(RasterActions.TOO_MANY_PIXELS, (run(RasterActions.ZONAL, """{"name": "大", "layer": "单元"}""") as Outcome.Failed).code, "90000 pixels")
    }

    @Test
    fun theSlopeAndAspectOfARasterAreTakenToPoints() {
        // Flat; rising 10 m to the right every 10 m, so facing left (west); rising downwards, so facing up (north).
        assertEquals(0.0 to null, hornSlope(List(9) { 5.0 }, 10.0, 10.0))
        val east = hornSlope(listOf(0.0, 10.0, 20.0, 0.0, 10.0, 20.0, 0.0, 10.0, 20.0), 10.0, 10.0)!!
        assertEquals(45.0, east.first, 1e-9)
        assertEquals(270.0, east.second!!, 1e-9)
        assertEquals(0.0, hornSlope(listOf(0.0, 0.0, 0.0, 10.0, 10.0, 10.0, 20.0, 20.0, 20.0), 10.0, 10.0)!!.second!!, 1e-9)
        assertEquals(null, hornSlope(listOf(0.0, 0.0, 0.0, 10.0, null, 10.0, 20.0, 20.0, 20.0), 10.0, 10.0))

        // Heights by row from the north, 10s to 50s, the last pixel no data: rising south and a little east.
        val dem = File(outside, "高程.asc")
        dem.writeText(
            "ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" +
                "10 11 12 13 14\n20 21 22 23 24\n30 31 32 33 34\n40 41 42 43 44\n50 51 52 53 -9999\n",
        )
        File(outside, "高程.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        val picture = File(outside, "影像.tif")
        GeoCrewNative.makeTestRaster(picture.path)
        run(Workspace.CREATE, """{"name": "坡度", "language": "zh"}""")
        run(RasterActions.ADD, """{"path": ${json(dem)}}""")
        run(RasterActions.ADD, """{"path": ${json(picture)}}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        for ((n, xy) in listOf("中" to "116.0025, 40.0025", "边" to "116.0005, 40.0045", "缺" to "116.0035, 40.0015", "外" to "116.01, 40.01")) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"点名": "$n"}}""")
        }
        assertEquals(RasterActions.UNSAVED, (run(RasterActions.SLOPE, """{"name": "高程", "layer": "采样点"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(RasterActions.NOT_FOUND, (run(RasterActions.SLOPE, """{"name": "坡向", "layer": "采样点"}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NO_LAYER, (run(RasterActions.SLOPE, """{"name": "高程", "layer": "钻孔"}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_POINTS, (run(RasterActions.SLOPE, """{"name": "高程", "layer": "路线"}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_HEIGHTS, (run(RasterActions.SLOPE, """{"name": "影像", "layer": "采样点"}""") as Outcome.Failed).code)

        val about = (run(RasterActions.SLOPE, """{"name": "高程", "layer": "采样点", "language": "zh"}""") as Outcome.Done).output.jsonObject
        assertEquals(3, about.getValue("left_out").jsonPrimitive.content.toInt(), "on the edge, by no data, off the raster")
        val points = (run(Workspace.FEATURES, """{"layer": "采样点_slope"}""") as Outcome.Done).output.jsonObject
            .getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
            .associateBy { it.getValue("点名").jsonPrimitive.content }
        fun value(point: String, field: String) = (points.getValue(point)[field] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()
        // A pixel is about 85 m wide and 111 m high there: 10 m a pixel down and 1 m a pixel right.
        assertEquals(5.18, value("中", "坡度")!!, 0.05)
        assertEquals(352.6, value("中", "坡向")!!, 0.3)
        for (p in listOf("边", "缺", "外")) assertEquals(listOf(null, null), listOf(value(p, "坡度"), value(p, "坡向")), p)
    }

    @Test
    fun theRiseAndGradeOfLinesAreTakenFromARaster() {
        // Heights by row from the north, 10s to 50s, the last pixel no data.
        val dem = File(outside, "高程.asc")
        dem.writeText(
            "ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" +
                "10 11 12 13 14\n20 21 22 23 24\n30 31 32 33 34\n40 41 42 43 44\n50 51 52 53 -9999\n",
        )
        File(outside, "高程.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        val picture = File(outside, "影像.tif")
        GeoCrewNative.makeTestRaster(picture.path)
        run(Workspace.CREATE, """{"name": "坡降", "language": "zh"}""")
        run(RasterActions.ADD, """{"path": ${json(dem)}}""")
        run(RasterActions.ADD, """{"path": ${json(picture)}}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "路线"}""")
        for ((n, xy) in listOf(
            "南行" to "[116.0025, 40.0045], [116.0025, 40.0005]",
            "北行" to "[116.0035, 40.0005], [116.0005, 40.0045]",
            "缺" to "[116.0005, 40.0005], [116.0045, 40.0005]",
            "外" to "[116.01, 40.01], [116.02, 40.01]",
        )) {
            run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [$xy]}, "properties": {"名称": "$n"}}""")
        }
        assertEquals(RasterActions.UNSAVED, (run(RasterActions.GRADIENT, """{"name": "高程", "layer": "路线"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(RasterActions.NOT_FOUND, (run(RasterActions.GRADIENT, """{"name": "坡度", "layer": "路线"}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NO_LAYER, (run(RasterActions.GRADIENT, """{"name": "高程", "layer": "钻孔"}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_LINES, (run(RasterActions.GRADIENT, """{"name": "高程", "layer": "采样点"}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_HEIGHTS, (run(RasterActions.GRADIENT, """{"name": "影像", "layer": "路线"}""") as Outcome.Failed).code)

        val about = (run(RasterActions.GRADIENT, """{"name": "高程", "layer": "路线", "language": "zh"}""") as Outcome.Done).output.jsonObject
        assertEquals(2, about.getValue("left_out").jsonPrimitive.content.toInt(), "ending on no data, off the raster")
        val lines = (run(Workspace.FEATURES, """{"layer": "路线_gradient"}""") as Outcome.Done).output.jsonObject
            .getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
            .associateBy { it.getValue("名称").jsonPrimitive.content }
        fun value(line: String, field: String) = (lines.getValue(line)[field] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()
        // 0.004 degrees north and south is about 444 m; with 0.003 east, about 513 m.
        assertEquals(listOf(12.0, 52.0, 40.0), listOf("起点高程", "终点高程", "高差").map { value("南行", it) })
        assertEquals(444.4, value("南行", "长度_米")!!, 2.0)
        assertEquals(9.0, value("南行", "平均坡度_百分比")!!, 0.05)
        assertEquals(listOf(53.0, 10.0, -43.0), listOf("起点高程", "终点高程", "高差").map { value("北行", it) })
        assertEquals(513.0, value("北行", "长度_米")!!, 5.0)
        assertEquals(-8.4, value("北行", "平均坡度_百分比")!!, 0.1)
        assertEquals(listOf(50.0, null, null, null), listOf("起点高程", "终点高程", "高差", "平均坡度_百分比").map { value("缺", it) })
        assertEquals(listOf(null, null, null), listOf("起点高程", "终点高程", "高差").map { value("外", it) })
        assertTrue(value("外", "长度_米")!! > 800, "measured though off the raster")
    }

    @Test
    fun theClimbAlongLinesIsTakenFromARaster() {
        assertEquals(null, climbOf(listOf(listOf(null, null))))
        assertEquals(listOf(5.0, 30.0, 20.0, 15.0), climbOf(listOf(listOf(10.0, null, 30.0, 15.0), listOf(5.0, 5.0)))!!.toList(), "a gap is skipped, not counted between parts")

        // Heights by row from the north, 10s to 50s, the last pixel no data.
        val dem = File(outside, "高程.asc")
        dem.writeText(
            "ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" +
                "10 11 12 13 14\n20 21 22 23 24\n30 31 32 33 34\n40 41 42 43 44\n50 51 52 53 -9999\n",
        )
        File(outside, "高程.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        val picture = File(outside, "影像.tif")
        GeoCrewNative.makeTestRaster(picture.path)
        run(Workspace.CREATE, """{"name": "爬升", "language": "zh"}""")
        run(RasterActions.ADD, """{"path": ${json(dem)}}""")
        run(RasterActions.ADD, """{"path": ${json(picture)}}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "路线"}""")
        for ((n, xy) in listOf(
            // South down five rows, then back north two: 12 up to 52, then down to 32.
            "来回" to "[116.0025, 40.0045], [116.0025, 40.0005], [116.0025, 40.0025]",
            "外" to "[116.0045, 40.0005], [116.2, 40.0005]",
        )) {
            run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [$xy]}, "properties": {"名称": "$n"}}""")
        }
        assertEquals(RasterActions.UNSAVED, (run(RasterActions.CLIMB, """{"name": "高程", "layer": "路线", "metres": 50}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(RasterActions.NOT_FOUND, (run(RasterActions.CLIMB, """{"name": "坡度", "layer": "路线", "metres": 50}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NO_LAYER, (run(RasterActions.CLIMB, """{"name": "高程", "layer": "钻孔", "metres": 50}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_LINES, (run(RasterActions.CLIMB, """{"name": "高程", "layer": "采样点", "metres": 50}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_HEIGHTS, (run(RasterActions.CLIMB, """{"name": "影像", "layer": "路线", "metres": 50}""") as Outcome.Failed).code)
        assertEquals(RasterActions.TOO_MANY_POINTS, (run(RasterActions.CLIMB, """{"name": "高程", "layer": "路线", "metres": 1}""") as Outcome.Failed).code, "about 17 km at 1 m")

        val about = (run(RasterActions.CLIMB, """{"name": "高程", "layer": "路线", "metres": 50, "language": "zh"}""") as Outcome.Done).output.jsonObject
        assertEquals(1, about.getValue("left_out").jsonPrimitive.content.toInt(), "on no data, then off the raster")
        val lines = (run(Workspace.FEATURES, """{"layer": "路线_climb"}""") as Outcome.Done).output.jsonObject
            .getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
            .associateBy { it.getValue("名称").jsonPrimitive.content }
        fun value(line: String, field: String) = (lines.getValue(line)[field] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()
        assertEquals(listOf(12.0, 52.0, 40.0, 20.0), listOf("最低高程", "最高高程", "累计爬升", "累计下降").map { value("来回", it) })
        assertEquals(listOf(null, null, null, null), listOf("最低高程", "最高高程", "累计爬升", "累计下降").map { value("外", it) })
    }

    @Test
    fun theWalkingTimeAlongLinesIsTakenFromARaster() {
        fun minutes(parts: List<List<Pair<Double, Double?>>>) = hikeOf(parts)?.map { kotlin.math.round(it * 1000) / 1000 }
        assertEquals(null, hikeOf(listOf(listOf(0.0 to null, 100.0 to null))))
        assertEquals(listOf(11.912, 11.912), minutes(listOf(listOf(0.0 to 5.0, 1000.0 to 5.0))), "1 km on the flat at about 5 km/h")
        assertEquals(listOf(16.905, 11.912), minutes(listOf(listOf(0.0 to 0.0, 1000.0 to 100.0))), "up 10% there; down 10% back is as quick as the flat")
        assertEquals(listOf(17.869, 17.869), minutes(listOf(listOf(0.0 to null, 500.0 to 10.0, 1000.0 to 10.0, 1500.0 to null))), "where no slope is known, as on the flat")

        // Heights by row from the north, 10s to 50s, the last pixel no data.
        val dem = File(outside, "高程.asc")
        dem.writeText(
            "ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" +
                "10 11 12 13 14\n20 21 22 23 24\n30 31 32 33 34\n40 41 42 43 44\n50 51 52 53 -9999\n",
        )
        File(outside, "高程.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        run(Workspace.CREATE, """{"name": "徒步", "language": "zh"}""")
        run(RasterActions.ADD, """{"path": ${json(dem)}}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "路线"}""")
        for ((n, xy) in listOf(
            "南下" to "[116.0025, 40.0045], [116.0025, 40.0005]",
            "外" to "[116.0045, 40.0005], [116.2, 40.0005]",
        )) {
            run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [$xy]}, "properties": {"名称": "$n"}}""")
        }
        assertEquals(RasterActions.UNSAVED, (run(RasterActions.HIKE, """{"name": "高程", "layer": "路线", "metres": 50}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(RasterActions.NOT_LINES, (run(RasterActions.HIKE, """{"name": "高程", "layer": "采样点", "metres": 50}""") as Outcome.Failed).code)
        assertEquals(RasterActions.TOO_MANY_POINTS, (run(RasterActions.HIKE, """{"name": "高程", "layer": "路线", "metres": 1}""") as Outcome.Failed).code)

        val about = (run(RasterActions.HIKE, """{"name": "高程", "layer": "路线", "metres": 50, "language": "zh"}""") as Outcome.Done).output.jsonObject
        assertEquals(1, about.getValue("left_out").jsonPrimitive.content.toInt(), "on no data, then off the raster")
        val lines = (run(Workspace.FEATURES, """{"layer": "路线_hike"}""") as Outcome.Done).output.jsonObject
            .getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
            .associateBy { it.getValue("名称").jsonPrimitive.content }
        fun value(line: String, field: String) = (lines.getValue(line)[field] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()
        val there = value("南下", "去程_分钟")!!
        val back = value("南下", "返程_分钟")!!
        // About 445 m, rising 40 m going south: slower there than back, and no quicker than 6 km/h either way.
        assertTrue(there > back, "$there and $back")
        assertTrue(back >= 445.0 / 6000 * 60 - 0.2, "$back")
        assertEquals(listOf(null, null), listOf("去程_分钟", "返程_分钟").map { value("外", it) })
    }

    @Test
    fun theReliefRoundPointsIsTakenFromARaster() {
        assertEquals(listOf(0 to 0), reliefWindow(10.0, 85.0, 111.0))
        assertEquals(listOf(0 to 0, -1 to 0, 1 to 0), reliefWindow(100.0, 85.0, 111.0))
        assertEquals(9, reliefWindow(150.0, 85.0, 111.0).size, "the corners are 140 m away")
        assertEquals(listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1), reliefWindow(150.0, 85.0, 111.0, 0..4, 0..4), "kept on the raster")

        // Heights by row from the north, 10s to 50s, the last pixel no data.
        val dem = File(outside, "高程.asc")
        dem.writeText(
            "ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" +
                "10 11 12 13 14\n20 21 22 23 24\n30 31 32 33 34\n40 41 42 43 44\n50 51 52 53 -9999\n",
        )
        val wgs84 = """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]"""
        File(outside, "高程.prj").writeText(wgs84)
        // 300 by 300 pixels: too many round a point to read.
        val big = File(outside, "大.asc")
        big.writeText("ncols 300\nnrows 300\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\n" + "1 ".repeat(300).plus("\n").repeat(300))
        File(outside, "大.prj").writeText(wgs84)
        val picture = File(outside, "影像.tif")
        GeoCrewNative.makeTestRaster(picture.path)
        run(Workspace.CREATE, """{"name": "起伏", "language": "zh"}""")
        run(RasterActions.ADD, """{"path": ${json(dem)}}""")
        run(RasterActions.ADD, """{"path": ${json(big)}}""")
        run(RasterActions.ADD, """{"path": ${json(picture)}}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        for ((n, xy) in listOf("中" to "116.0025, 40.0025", "边" to "116.0005, 40.0045", "缺" to "116.0045, 40.0005", "外" to "116.01, 40.01")) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"点名": "$n"}}""")
        }
        assertEquals(RasterActions.UNSAVED, (run(RasterActions.RELIEF, """{"name": "高程", "layer": "采样点", "metres": 150}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(RasterActions.NOT_FOUND, (run(RasterActions.RELIEF, """{"name": "坡度", "layer": "采样点", "metres": 150}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NO_LAYER, (run(RasterActions.RELIEF, """{"name": "高程", "layer": "钻孔", "metres": 150}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_POINTS, (run(RasterActions.RELIEF, """{"name": "高程", "layer": "路线", "metres": 150}""") as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_HEIGHTS, (run(RasterActions.RELIEF, """{"name": "影像", "layer": "采样点", "metres": 150}""") as Outcome.Failed).code)
        assertEquals(RasterActions.TOO_MANY_PIXELS, (run(RasterActions.RELIEF, """{"name": "大", "layer": "采样点", "metres": 100000}""") as Outcome.Failed).code)

        val about = (run(RasterActions.RELIEF, """{"name": "高程", "layer": "采样点", "metres": 150, "language": "zh"}""") as Outcome.Done).output.jsonObject
        assertEquals(1, about.getValue("left_out").jsonPrimitive.content.toInt(), "off the raster")
        fun values(layer: String): Map<String, List<Double?>> = (run(Workspace.FEATURES, """{"layer": "$layer"}""") as Outcome.Done).output.jsonObject
            .getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
            .associate { p ->
                p.getValue("点名").jsonPrimitive.content to
                    listOf("最低高程", "最高高程", "起伏度").map { (p[it] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull() }
            }
        val wide = values("采样点_relief")
        assertEquals(listOf(21.0, 43.0, 22.0), wide.getValue("中"), "the nine round it")
        assertEquals(listOf(10.0, 21.0, 11.0), wide.getValue("边"), "the four of them on the raster")
        assertEquals(listOf(43.0, 53.0, 10.0), wide.getValue("缺"), "the pixel of no data left out")
        assertEquals(listOf(null, null, null), wide.getValue("外"))

        val near = (run(RasterActions.RELIEF, """{"name": "高程", "layer": "采样点", "metres": 50, "new_layer": "近", "language": "zh"}""") as Outcome.Done).output.jsonObject
        assertEquals(2, near.getValue("left_out").jsonPrimitive.content.toInt(), "by no data, off the raster")
        assertEquals(listOf(32.0, 32.0, 0.0), values("近").getValue("中"), "its own pixel only")
    }

    @Test
    fun contoursOfADemAreANewLayerOfLines() {
        // Heights rising west to east, 0 to 450 m: contours every 100 m are four lines, 100 to 400.
        val dem = File(outside, "高程.asc")
        dem.writeText(
            "ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" +
                "0 100 200 300 450\n".repeat(5),
        )
        File(outside, "高程.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        val before = outside.list().orEmpty().toSet()
        run(Workspace.CREATE, """{"name": "栅格", "language": "zh"}""")
        assertEquals(RasterActions.NOT_FOUND, (run(RasterActions.CONTOUR, """{"name": "高程", "interval": 100}""") as Outcome.Failed).code)
        run(RasterActions.ADD, """{"path": ${json(dem)}}""")

        assertEquals(RasterActions.CONTOUR_INTERVAL, (run(RasterActions.CONTOUR, """{"name": "高程", "interval": 0}""") as Outcome.Failed).code)
        assertEquals(RasterActions.TOO_MANY_CONTOURS, (run(RasterActions.CONTOUR, """{"name": "高程", "interval": 0.5}""") as Outcome.Failed).code, "900 levels")
        assertEquals(RasterActions.NO_CONTOURS, (run(RasterActions.CONTOUR, """{"name": "高程", "interval": 1000}""") as Outcome.Failed).code)
        assertIs<Outcome.Invalid>(run(RasterActions.CONTOUR, """{"name": "高程", "interval": "100"}"""))

        val about = (run(RasterActions.CONTOUR, """{"name": "高程", "interval": 100, "field": "高程"}""") as Outcome.Done).output.jsonObject
        val made = about.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "高程_contours" }
        assertTrue(made.getValue("geometry").jsonPrimitive.content.contains("LINE"), "lines: ${made["geometry"]}")
        val features = (run(Workspace.FEATURES, """{"layer": "高程_contours"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray
        val heights = features.map { it.jsonObject.getValue("properties").jsonObject.getValue("高程").jsonPrimitive.content.toDouble() }.toSortedSet()
        assertEquals(sortedSetOf(100.0, 200.0, 300.0, 400.0), heights)
        assertEquals(before, outside.list().orEmpty().toSet(), "the DEM's folder is only read: ${outside.list()?.toList()}")

        // Named as asked, numbered when taken; the height in field elevation unless told.
        val again = (run(RasterActions.CONTOUR, """{"name": "高程", "interval": 200, "layer": "高程_contours"}""") as Outcome.Done).output.jsonObject
        assertTrue(again.getValue("layers").jsonArray.any { it.jsonObject.getValue("name").jsonPrimitive.content == "高程_contours 2" })
        val second = (run(Workspace.FEATURES, """{"layer": "高程_contours 2"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray
        assertEquals(setOf(200.0, 400.0), second.map { it.jsonObject.getValue("properties").jsonObject.getValue("elevation").jsonPrimitive.content.toDouble() }.toSet())

        // Every second level marked as an index contour, 0 m among them, below 0 counted the same way.
        assertTrue(isIndexContour(200.0, 100.0, 2) && isIndexContour(0.0, 100.0, 2) && isIndexContour(-200.0, 100.0, 2))
        assertTrue(!isIndexContour(100.0, 100.0, 2) && !isIndexContour(-100.0, 100.0, 2) && isIndexContour(250.0, 50.0, 5))
        assertEquals(RasterActions.CONTOUR_INDEX, (run(RasterActions.CONTOUR, """{"name": "高程", "interval": 100, "index": 1}""") as Outcome.Failed).code)
        assertEquals(RasterActions.CONTOUR_INDEX, (run(RasterActions.CONTOUR, """{"name": "高程", "interval": 100, "index": 11}""") as Outcome.Failed).code)
        val indexed = (run(RasterActions.CONTOUR, """{"name": "高程", "interval": 100, "field": "高程", "layer": "计", "index": 2, "language": "zh"}""") as Outcome.Done).output.jsonObject
        val marked = (run(Workspace.FEATURES, """{"layer": "计"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }
            .associate { it.getValue("高程").jsonPrimitive.content.toDouble() to it.getValue("计曲线").jsonPrimitive.content.toInt() }
        assertEquals(mapOf(100.0 to 0, 200.0 to 1, 300.0 to 0, 400.0 to 1), marked)
        val lines = indexed.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "计" }
        assertTrue(lines.getValue("geometry").jsonPrimitive.content.contains("LINE"), "lines: ${lines["geometry"]}")
    }

    @Test
    fun theQuickestWayOnFootBetweenPointsIsFoundOverARaster() {
        val flat = List<Double?>(25) { 0.0 }
        val (straight, minutes) = quickestPath(flat, 5, 10.0, 10.0, 0, 4)!!
        assertEquals(listOf(0, 1, 2, 3, 4), straight)
        assertEquals(0.04 / toblerSpeed(0.0) * 60, minutes, 1e-9)
        // A wall in the middle column, all but its last pixel: the way goes round its foot.
        val wall = List<Double?>(25) { if (it % 5 == 2 && it / 5 < 4) 1000.0 else 0.0 }
        assertTrue(22 in quickestPath(wall, 5, 10.0, 10.0, 0, 4)!!.first)
        assertEquals(null, quickestPath(List(25) { if (it % 5 == 2) null else 0.0 }, 5, 10.0, 10.0, 0, 4), "no data cuts it off")
        assertEquals(null, quickestPath(List(25) { if (it == 4) null else 0.0 }, 5, 10.0, 10.0, 0, 4), "it ends on no data")

        // Heights by row from the north, 10s to 50s, the last pixel no data.
        val dem = File(outside, "高程.asc")
        dem.writeText(
            "ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" +
                "10 11 12 13 14\n20 21 22 23 24\n30 31 32 33 34\n40 41 42 43 44\n50 51 52 53 -9999\n",
        )
        File(outside, "高程.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        run(Workspace.CREATE, """{"name": "路线", "language": "zh"}""")
        run(RasterActions.ADD, """{"path": ${json(dem)}}""")
        run(Workspace.LAYER_CREATE, """{"name": "停留点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "线", "language": "zh", "template": "field-line"}""")
        fun add(name: String, xy: String) {
            run(Editing.START, """{"layer": "停留点"}""")
            run(Editing.ADD, """{"layer": "停留点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"点名": "$name"}}""")
        }
        fun route() = run(RasterActions.ROUTE, """{"name": "高程", "layer": "停留点", "language": "zh"}""")
        add("起点", "116.0005, 40.0045")
        assertEquals(RasterActions.UNSAVED, (route() as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(RasterActions.TOO_FEW_POINTS, (route() as Outcome.Failed).code)
        assertEquals(RasterActions.NOT_POINTS, (run(RasterActions.ROUTE, """{"name": "高程", "layer": "线"}""") as Outcome.Failed).code)
        add("终点", "116.0045, 40.0045")
        run(Editing.SAVE_ALL)

        assertIs<Outcome.Done>(route())
        val legs = (run(Workspace.FEATURES, """{"layer": "停留点_route"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(1, legs.size)
        val values = legs[0].getValue("properties").jsonObject
        assertEquals(1, values.getValue("段号").jsonPrimitive.content.toDouble().toInt())
        // Along the top row, four pixels of about 85 m each, rising 4 m.
        val metres = values.getValue("长度_米").jsonPrimitive.content.toDouble()
        assertTrue(metres in 335.0..347.0, "$metres")
        assertTrue(values.getValue("用时_分钟").jsonPrimitive.content.toDouble() >= metres / 6000 * 60 - 0.1, "$values")
        val line = legs[0].getValue("geometry").jsonObject.getValue("coordinates").jsonArray
        assertEquals(116.0005, line.first().jsonArray[0].jsonPrimitive.content.toDouble(), 1e-7)
        assertEquals(116.0045, line.last().jsonArray[0].jsonPrimitive.content.toDouble(), 1e-7)

        add("无数据", "116.0045, 40.0005")
        run(Editing.SAVE_ALL)
        assertEquals(RasterActions.OFF_RASTER, (route() as Outcome.Failed).code)
    }
}
