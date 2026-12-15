package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.cos
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Editing
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// The analysis tools through the action registry, as their dialog and the AI run them (ADR 0017).
@RunWith(AndroidJUnit4::class)
class AnalysisActionsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-analysis")
    private val journals = File(context.noBackupFilesDir, "journals-analysis")
    private val outside = File(context.filesDir, "analysis-outside")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        journals.deleteRecursively()
        outside.deleteRecursively()
        outside.mkdirs()
        workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            RasterActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
            AnalysisActions(workspace).actions.forEach(::register)
        }
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun output(o: Outcome): JsonObject = (o as? Outcome.Done)?.output?.jsonObject ?: error("not done: $o")

    private fun failure(o: Outcome): String = (o as? Outcome.Failed)?.code ?: error("not failed: $o")

    private fun layerNames(): List<String> = output(run(Workspace.CURRENT)).getValue("layers").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }

    private fun features(layer: String): List<JsonObject> =
        output(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray.map { it.jsonObject }

    // The outer ring of an area or of a multi-area's first part, as longitude and latitude pairs.
    private fun ring(feature: JsonObject): List<Pair<Double, Double>> {
        val c = feature.getValue("geometry").jsonObject.getValue("coordinates").jsonArray
        val outer = if (c[0].jsonArray[0].jsonArray[0] is JsonArray) c[0].jsonArray[0] else c[0]
        return outer.jsonArray.map { it.jsonArray[0].jsonPrimitive.double to it.jsonArray[1].jsonPrimitive.double }
    }

    @Test
    fun aBufferIsMeasuredInMetresAroundTheMiddleOfTheLayer() {
        run(Workspace.CREATE, """{"name": "缓冲", "language": "zh"}""")
        // A comma in the name, which GDAL would read as two layers.
        val layer = "样品, 第二批"
        run(Workspace.LAYER_CREATE, """{"name": "$layer", "language": "zh"}""")
        val params = """{"layer": "$layer", "metres": 100, "name": "缓冲100米"}"""
        assertEquals(AnalysisActions.NOTHING, failure(run(AnalysisActions.BUFFER, params)), "an empty layer")
        run(Editing.START, """{"layer": "$layer"}""")
        // Nine points on no grid, a few hundred metres apart, and one with no position.
        for (i in 0..8) {
            run(Editing.ADD, """{"layer": "$layer", "geometry": {"type": "Point", "coordinates": [${114.3 + i * 0.00113}, ${30.6 + i * 0.00071}]}, "properties": {"点名": "D00$i"}}""")
        }
        run(Editing.ADD, """{"layer": "$layer", "properties": {"点名": "无位置"}}""")
        assertEquals(AnalysisActions.UNSAVED, failure(run(AnalysisActions.BUFFER, params)), "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(AnalysisActions.OUT_OF_RANGE, failure(run(AnalysisActions.BUFFER, """{"layer": "$layer", "metres": 0.0004}""")), "under a millimetre")

        val about = output(run(AnalysisActions.BUFFER, params))
        assertEquals("缓冲100米", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
        assertEquals(1, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "the point with no position")
        assertEquals(ToolResult.EMPTY, about.getValue(ToolResult.WHY).jsonPrimitive.content)
        val made = about.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "缓冲100米" }
        assertTrue("POLYGON" in made.getValue("geometry").jsonPrimitive.content, "areas: ${made["geometry"]}")
        assertEquals("EPSG:4490", made.getValue("srs").jsonPrimitive.content, "in the layer's own CRS")
        val areas = features("缓冲100米")
        assertEquals((0..8).map { "D00$it" }.toSet(), areas.map { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }.toSet())
        // Each a circle 200 m across: a degree of latitude at 30.6° N is about 110 852 m (the meridian's radius of curvature
        // on the WGS84 ellipsoid), a degree of longitude about 111 320 m times the cosine of the latitude. The end points are
        // the farthest from the middle and so the least true: within 3 m.
        for (area in areas) {
            val r = ring(area)
            val across = r.maxOf { it.second } - r.minOf { it.second }
            val wide = r.maxOf { it.first } - r.minOf { it.first }
            val latitude = (r.maxOf { it.second } + r.minOf { it.second }) / 2
            assertEquals(200 / 110_852.0, across, 0.00003)
            assertEquals(200 / (111_320.0 * cos(Math.toRadians(latitude))), wide, 0.00003)
        }
        assertEquals(10, features(layer).size, "the layer stays as it is")

        // One point typed as 0, 0 makes the layer reach across the world: refused, saying which layer, and nothing added.
        run(Editing.START, """{"layer": "$layer"}""")
        run(Editing.ADD, """{"layer": "$layer", "geometry": {"type": "Point", "coordinates": [0, 0]}, "properties": {"点名": "错的"}}""")
        run(Editing.SAVE_ALL)
        val before = layerNames()
        val refused = run(AnalysisActions.BUFFER, params) as Outcome.Failed
        assertEquals(AnalysisActions.TOO_WIDE, refused.code)
        assertTrue(layer in refused.message, refused.message)
        assertEquals(before, layerNames())
        assertEquals(11, features(layer).size)
    }

    // Every position of a shape, however deep its coordinates are nested.
    private fun positions(feature: JsonObject): List<Pair<Double, Double>> {
        fun walk(e: kotlinx.serialization.json.JsonElement): List<Pair<Double, Double>> {
            val a = e.jsonArray
            return if (a[0] is JsonArray) a.flatMap { walk(it) } else listOf(a[0].jsonPrimitive.double to a[1].jsonPrimitive.double)
        }
        return walk(feature.getValue("geometry").jsonObject.getValue("coordinates"))
    }

    @Test
    fun aClipCutsAtTheEdgesOfTheAreasOnlyAndCountsWhatHasNoShape() {
        run(Workspace.CREATE, """{"name": "裁剪", "language": "zh"}""")
        val lines = "测线, A"
        run(Workspace.LAYER_CREATE, """{"name": "$lines", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "工作区", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val params = """{"layer": "$lines", "area": "工作区", "name": "区内测线"}"""
        run(Editing.START, """{"layer": "$lines"}""")
        // A line across the work area on no grid, one far outside it, one with no shape.
        run(Editing.ADD, """{"layer": "$lines", "geometry": {"type": "LineString", "coordinates": [[114.0, 30.5013], [114.0237, 30.5013]]}, "properties": {"名称": "穿过"}}""")
        run(Editing.ADD, """{"layer": "$lines", "geometry": {"type": "LineString", "coordinates": [[114.0, 30.6], [114.02, 30.6]]}, "properties": {"名称": "外面"}}""")
        run(Editing.ADD, """{"layer": "$lines", "properties": {"名称": "无图形"}}""")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.01, 30.5]}}""")
        run(Editing.SAVE_ALL)
        assertEquals(AnalysisActions.NOTHING, failure(run(AnalysisActions.CLIP, params)), "the area layer is empty")
        assertEquals(AnalysisActions.NOT_AREAS, failure(run(AnalysisActions.CLIP, """{"layer": "$lines", "area": "野外点"}""")), "points do not clip")

        // The area: x from 114.0051 to 114.0153, so the line is cut there; a hole would not matter on this line.
        run(Editing.START, """{"layer": "工作区"}""")
        run(Editing.ADD, """{"layer": "工作区", "geometry": {"type": "Polygon", "coordinates": [[[114.0051, 30.49], [114.0153, 30.49], [114.0153, 30.51], [114.0051, 30.51], [114.0051, 30.49]]]}}""")
        run(Editing.SAVE_ALL)
        val about = output(run(AnalysisActions.CLIP, params))
        assertEquals("区内测线", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
        assertEquals(1, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "the line with no shape")
        val inside = features("区内测线")
        assertEquals(listOf("穿过"), inside.map { it.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content })
        // The cut ends are where the line meets the area's sides: the line is level, so they are the sides' longitudes.
        val cut = positions(inside.single())
        assertEquals(114.0051, cut.minOf { it.first }, 1e-9)
        assertEquals(114.0153, cut.maxOf { it.first }, 1e-9)
        assertTrue(cut.all { kotlin.math.abs(it.second - 30.5013) < 1e-9 }, "$cut")
        assertEquals(3, features(lines).size, "the layer stays as it is")

        // Nothing of a layer far away lies within: refused, nothing added.
        run(Editing.START, """{"layer": "$lines"}""")
        val far = features(lines).filter { it.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content != "外面" }
        for (f in far) run(Editing.DELETE, """{"layer": "$lines", "fid": ${f.getValue("id")}}""")
        run(Editing.SAVE_ALL)
        val before = layerNames()
        assertEquals(AnalysisActions.NOTHING_INSIDE, failure(run(AnalysisActions.CLIP, params)))
        assertEquals(before, layerNames())
    }

    @Test
    fun contoursAreDrawnAtTheRealHeightsOfABandWithAScaleAndOffset() {
        // Heights kept in decimetres above 100 m (scale 0.1, offset 100, said in GDAL's side file): stored 0 .. 4500 rising
        // west to east are 100 m .. 550 m. Every 100 m, the levels above 100 and at or below 550 are 200, 300, 400, 500
        // (counted by hand); contoured as stored they would be 100 .. 4500.
        val dem = File(outside, "高程.asc")
        dem.writeText("ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" + "0 1000 2000 3000 4500\n".repeat(5))
        File(outside, "高程.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        val side = File(outside, "高程.asc.aux.xml").apply {
            writeText("<PAMDataset><PAMRasterBand band=\"1\"><Offset>100</Offset><Scale>0.1</Scale></PAMRasterBand></PAMDataset>")
        }
        run(Workspace.CREATE, """{"name": "等高线", "language": "zh"}""")
        assertEquals(AnalysisActions.NO_LAYER, failure(run(AnalysisActions.CONTOUR, """{"raster": "高程", "interval": 100}""")))
        run(RasterActions.ADD, """{"path": ${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(dem.path))}}""")
        assertEquals(AnalysisActions.OUT_OF_RANGE, failure(run(AnalysisActions.CONTOUR, """{"raster": "高程", "interval": 0}""")))
        assertEquals(AnalysisActions.NO_CONTOURS, failure(run(AnalysisActions.CONTOUR, """{"raster": "高程", "interval": 1000}""")), "none between 100 and 550")
        // Every millimetre: 450 000 levels, about 450 000 × 2 × (5 + 5) = 9 000 000 vertices, refused before drawing any.
        val before = layerNames()
        assertEquals(AnalysisActions.TOO_MANY, failure(run(AnalysisActions.CONTOUR, """{"raster": "高程", "interval": 0.001}""")))
        assertEquals(before, layerNames())

        val about = output(run(AnalysisActions.CONTOUR, """{"raster": "高程", "interval": 100, "field": "高程", "name": "等高线100米"}"""))
        assertEquals("等高线100米", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
        val made = about.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "等高线100米" }
        assertTrue("LINE" in made.getValue("geometry").jsonPrimitive.content, "lines: ${made["geometry"]}")
        val heights = features("等高线100米").map { it.getValue("properties").jsonObject.getValue("高程").jsonPrimitive.double }.toSortedSet()
        assertEquals(sortedSetOf(200.0, 300.0, 400.0, 500.0), heights)
        // The 300 m contour stands where stored 2000 is, the middle column: x = 116.0 + 2.5 × 0.001.
        val at300 = features("等高线100米").single { it.getValue("properties").jsonObject.getValue("高程").jsonPrimitive.double == 300.0 }
        assertTrue(positions(at300).all { kotlin.math.abs(it.first - 116.0025) < 1e-6 }, "${positions(at300)}")
        assertTrue(dem.exists() && side.exists(), "the DEM and its side file stay")
    }
}
