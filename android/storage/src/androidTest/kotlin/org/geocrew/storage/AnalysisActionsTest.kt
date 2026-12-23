package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.cos
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.Limits
import org.geocrew.core.project.SevenParameters
import org.geocrew.core.project.Shapes
import org.geocrew.nativelib.VectorDataset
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
        // The tools name what they add in the phone's language: here English, whatever the phone.
        java.util.Locale.setDefault(java.util.Locale.ENGLISH)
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

    // The map refreshes from what a tool gives, so besides its own words it describes the project as project.current does.
    private fun output(o: Outcome): JsonObject = ((o as? Outcome.Done)?.output?.jsonObject ?: error("not done: $o")).also { out ->
        assertTrue(out["layers"]?.jsonArray.orEmpty().all { it is JsonObject }, "not the project's layers: ${out["layers"]}")
    }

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
        // A feature with no shape has none.
        val geometry = feature["geometry"] as? JsonObject ?: return emptyList()
        return walk(geometry.getValue("coordinates"))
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

    // A field's value as text, null when empty or missing.
    private fun value(feature: JsonObject, field: String): String? =
        (feature.getValue("properties").jsonObject[field] as? kotlinx.serialization.json.JsonPrimitive)?.takeUnless { it is kotlinx.serialization.json.JsonNull }?.content

    private fun square(x0: Double, y0: Double, x1: Double, y1: Double) =
        """{"type": "Polygon", "coordinates": [[[$x0, $y0], [$x1, $y0], [$x1, $y1], [$x0, $y1], [$x0, $y0]]]}"""

    @Test
    fun eraseIntersectAndUnionKeepEveryFieldOfTheLayer() {
        run(Workspace.CREATE, """{"name": "叠加", "language": "zh"}""")
        val a = "地块, 甲"
        run(Workspace.LAYER_CREATE, """{"name": "$a", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        // A field of the layer named as the area layer's fields would be: the joined ones must not write over it.
        run(Workspace.FIELD_ADD, """{"layer": "$a", "name": "地块_名称", "type": "string"}""")
        run(Editing.START, """{"layer": "$a"}""")
        run(Editing.ADD, """{"layer": "$a", "geometry": ${square(114.00013, 30.00027, 114.00213, 30.00227)}, "properties": {"名称": "甲一", "地块_名称": "自己的"}}""")
        run(Editing.ADD, """{"layer": "$a", "properties": {"名称": "无图形"}}""")
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": ${square(114.00113, 30.00027, 114.00313, 30.00227)}, "properties": {"名称": "乙一"}}""")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.001, 30.001]}}""")
        run(Editing.SAVE_ALL)
        val params = { name: String -> """{"layer": "$a", "area": "地块", "name": "$name"}""" }

        // The two squares overlap from x 114.00113 to 114.00213.
        val cut = output(run(AnalysisActions.INTERSECT, params("相交")))
        assertEquals(1, cut.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "the area with no shape")
        val piece = features("相交").single()
        assertEquals("甲一", value(piece, "名称"))
        assertEquals("自己的", value(piece, "地块_名称"), "the layer's own field kept")
        assertEquals("乙一", value(piece, "地块2_名称"), "the area layer's field under a free name")
        assertEquals(114.00113, positions(piece).minOf { it.first }, 1e-9)
        assertEquals(114.00213, positions(piece).maxOf { it.first }, 1e-9)

        output(run(AnalysisActions.ERASE, params("擦除")))
        val left = features("擦除").single()
        assertEquals(listOf("名称", "描述", "地块_名称").toSet(), left.getValue("properties").jsonObject.keys - "fid")
        assertEquals(114.00013, positions(left).minOf { it.first }, 1e-9)
        assertEquals(114.00113, positions(left).maxOf { it.first }, 1e-9)
        assertEquals(AnalysisActions.NOTHING_OUTSIDE, failure(run(AnalysisActions.ERASE, """{"layer": "地块", "area": "地块"}""")), "erased by itself")

        // Three pieces: only the first square, both, only the second.
        output(run(AnalysisActions.UNION, params("联合")))
        val pieces = features("联合").associateBy { value(it, "名称") to value(it, "地块2_名称") }
        assertEquals(setOf("甲一" to null, "甲一" to "乙一", null to "乙一"), pieces.keys)
        assertEquals(114.00313, positions(pieces.getValue(null to "乙一")).maxOf { it.first }, 1e-9)
        assertEquals(AnalysisActions.NOT_AREAS, failure(run(AnalysisActions.UNION, """{"layer": "野外点", "area": "地块"}""")), "points have no areas")
        assertEquals(2, features(a).size, "the layer stays as it is")
    }

    // Web Mercator worked out from its formulas, not by PROJ: x = R λ, y = R ln tan(π/4 + φ/2).
    private fun mercator(longitude: Double, latitude: Double): String {
        val r = 6378137.0
        val x = r * Math.toRadians(longitude)
        val y = r * kotlin.math.ln(kotlin.math.tan(Math.PI / 4 + Math.toRadians(latitude) / 2))
        return "[$x, $y]"
    }

    private fun mercatorSquare(x0: Double, y0: Double, x1: Double, y1: Double, hole: List<Double>? = null): String {
        val rings = mutableListOf("[${mercator(x0, y0)}, ${mercator(x1, y0)}, ${mercator(x1, y1)}, ${mercator(x0, y1)}, ${mercator(x0, y0)}]")
        if (hole != null) {
            val (a, b, c, d) = hole
            rings += "[${mercator(a, b)}, ${mercator(a, d)}, ${mercator(c, d)}, ${mercator(c, b)}, ${mercator(a, b)}]"
        }
        return """{"type": "Polygon", "coordinates": [${rings.joinToString()}]}"""
    }

    @Test
    fun aMergeKeepsTheFieldsOfBothAndTakesTheSecondIntoTheFirstsCrs() {
        run(Workspace.CREATE, """{"name": "合并", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "一组", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "二组", "language": "zh", "srs": "EPSG:3857"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        // The same name, another type: the second's must not land in the first's.
        run(Workspace.FIELD_ADD, """{"layer": "一组", "name": "深度", "type": "real"}""")
        run(Workspace.FIELD_ADD, """{"layer": "二组", "name": "深度", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "二组", "name": "备注", "type": "string"}""")
        run(Editing.START, """{"layer": "一组"}""")
        run(Editing.ADD, """{"layer": "一组", "geometry": {"type": "Point", "coordinates": [114.00037, 30.00041]}, "properties": {"点名": "A1", "深度": 3.2e-7}}""")
        run(Editing.ADD, """{"layer": "一组", "properties": {"点名": "A2"}}""")
        run(Editing.START, """{"layer": "二组"}""")
        run(Editing.ADD, """{"layer": "二组", "geometry": {"type": "Point", "coordinates": ${mercator(114.00213, 29.99987)}}, "properties": {"点名": "B1", "深度": "12D", "备注": "远"}}""")
        run(Editing.START, """{"layer": "断层"}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.0, 30.0], [114.1, 30.1]]}}""")
        run(Editing.SAVE_ALL)

        val merged = output(run(AnalysisActions.MERGE, """{"layer": "一组", "other": "二组", "name": "采样点"}"""))
        assertEquals(0, merged.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        val byName = features("采样点").associateBy { value(it, "点名") }
        assertEquals(setOf("A1", "A2", "B1"), byName.keys)
        assertEquals(3.2e-7, value(byName.getValue("A1"), "深度")!!.toDouble(), 1e-15, "a tiny number kept")
        assertEquals(null, value(byName.getValue("B1"), "深度"), "the text did not land in the number field")
        assertEquals("12D", value(byName.getValue("B1"), "深度2"))
        assertEquals("远", value(byName.getValue("B1"), "备注"))
        assertEquals(null, value(byName.getValue("A1"), "备注"))
        val b = positions(byName.getValue("B1")).single()
        assertEquals(114.00213, b.first, 1e-7)
        assertEquals(29.99987, b.second, 1e-7)
        assertTrue(positions(byName.getValue("A2")).isEmpty(), "the feature with no shape comes with its values")

        assertEquals(AnalysisActions.NOT_SAME_KIND, failure(run(AnalysisActions.MERGE, """{"layer": "一组", "other": "断层"}""")))
        assertEquals(AnalysisActions.SAME_LAYER, failure(run(AnalysisActions.MERGE, """{"layer": "一组", "other": "一组"}""")))
        assertEquals(2, features("一组").size, "the layers stay as they are")
        assertEquals(1, features("二组").size)
    }

    @Test
    fun aJoinByLocationGivesEachPointTheValuesOfTheAreaItLiesIn() {
        run(Workspace.CREATE, """{"name": "位置连接", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地质图", "language": "zh", "template": "field-polygon", "srs": "EPSG:3857"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "地质图_名称", "type": "string"}""")
        run(Editing.START, """{"layer": "地质图"}""")
        // Two squares side by side, off any grid; the first with a hole.
        run(Editing.ADD, """{"layer": "地质图", "geometry": ${mercatorSquare(114.00013, 30.00027, 114.00213, 30.00227, listOf(114.00063, 30.00077, 114.00113, 30.00127))}, "properties": {"名称": "甲"}}""")
        run(Editing.ADD, """{"layer": "地质图", "geometry": ${mercatorSquare(114.00213, 30.00027, 114.00413, 30.00227)}, "properties": {"名称": "乙"}}""")
        run(Editing.START, """{"layer": "采样点"}""")
        val point = { name: String, x: Double, y: Double ->
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [$x, $y]}, "properties": {"点名": "$name", "地质图_名称": "自己的"}}""")
        }
        point("在甲", 114.00031, 30.00201)
        point("在乙", 114.00377, 30.00049)
        point("在洞里", 114.00087, 30.00101)
        point("很远", 116.5, 39.9)
        run(Editing.ADD, """{"layer": "采样点", "properties": {"点名": "无位置"}}""")
        run(Editing.SAVE_ALL)
        val params = { only: Boolean, name: String -> """{"layer": "采样点", "area": "地质图", "matched_only": $only, "name": "$name"}""" }

        val all = output(run(AnalysisActions.LOCATION_JOIN, params(false, "全部")))
        assertEquals(0, all.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        val unit = features("全部").associate { value(it, "点名") to value(it, "地质图2_名称") }
        assertEquals(mapOf<String?, String?>("在甲" to "甲", "在乙" to "乙", "在洞里" to null, "很远" to null, "无位置" to null), unit)
        assertTrue(features("全部").filter { value(it, "点名") != "无位置" }.all { value(it, "地质图_名称") == "自己的" }, "the layer's own field kept")

        val matched = output(run(AnalysisActions.LOCATION_JOIN, params(true, "落在面里")))
        assertEquals(3, matched.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        assertEquals(ToolResult.OUTSIDE, matched.getValue(ToolResult.WHY).jsonPrimitive.content)
        assertEquals(setOf("在甲", "在乙"), features("落在面里").map { value(it, "点名") }.toSet())

        assertEquals(AnalysisActions.NOT_POINTS, failure(run(AnalysisActions.LOCATION_JOIN, """{"layer": "断层", "area": "地质图"}""")))
        assertEquals(AnalysisActions.NOT_AREAS, failure(run(AnalysisActions.LOCATION_JOIN, """{"layer": "采样点", "area": "断层"}""")))
        assertEquals(5, features("采样点").size, "the layer stays as it is")
    }

    @Test
    fun aJoinByFieldMatchesTextsOnceTrimmedAndNumbersHoweverWritten() {
        run(Workspace.CREATE, """{"name": "字段连接", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "化验, 第一批", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "样号", "type": "integer"}""")
        run(Workspace.FIELD_ADD, """{"layer": "化验, 第一批", "name": "样号", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "化验, 第一批", "name": "品位", "type": "real"}""")
        run(Editing.START, """{"layer": "化验, 第一批"}""")
        run(Editing.ADD, """{"layer": "化验, 第一批", "properties": {"样号": " 7 ", "品位": 3.2e-7, "点名": "化验甲"}}""")
        run(Editing.ADD, """{"layer": "化验, 第一批", "properties": {"样号": "7", "品位": 9.9}}""")
        run(Editing.ADD, """{"layer": "化验, 第一批", "properties": {"样号": "12D", "品位": 1.5}}""")
        run(Editing.START, """{"layer": "采样点"}""")
        for ((name, number) in listOf("七号" to "7", "十二号" to "12", "空的" to "null")) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [114.00031, 30.00201]}, "properties": {"点名": "$name", "样号": $number}}""")
        }
        run(Editing.SAVE_ALL)
        val params = { only: Boolean, name: String ->
            """{"layer": "采样点", "field": "样号", "other": "化验, 第一批", "other_field": "样号", "matched_only": $only, "name": "$name"}"""
        }

        val all = output(run(AnalysisActions.FIELD_JOIN, params(false, "全部")))
        assertEquals(0, all.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        val grade = features("全部").associate { value(it, "点名") to value(it, "化验, 第一批_品位")?.toDouble() }
        // The number 7 matches the text " 7 " first; 12 is not 12D; nothing matches nothing.
        assertEquals(mapOf<String?, Double?>("七号" to 3.2e-7, "十二号" to null, "空的" to null), grade)
        assertEquals("化验甲", value(features("全部").single { value(it, "点名") == "七号" }, "化验, 第一批_点名"))
        assertTrue(features("全部").none { it.getValue("properties").jsonObject.containsKey("化验, 第一批_样号") }, "the field matched on comes once")

        val matched = output(run(AnalysisActions.FIELD_JOIN, params(true, "找到的")))
        assertEquals(2, matched.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        assertEquals(ToolResult.NO_MATCH, matched.getValue(ToolResult.WHY).jsonPrimitive.content)
        assertEquals(listOf("七号"), features("找到的").map { value(it, "点名") })
        assertEquals(1, positions(features("找到的").single()).size, "the point keeps its place")

        assertEquals(
            AnalysisActions.NO_FIELD,
            failure(run(AnalysisActions.FIELD_JOIN, """{"layer": "采样点", "field": "编号", "other": "化验, 第一批", "other_field": "样号"}""")),
        )
        assertEquals(3, features("采样点").size, "the layer stays as it is")
    }

    @Test
    fun simplifySmoothAndDensifyChangeLinesAndAreasButNotPoints() {
        run(Workspace.CREATE, """{"name": "折点", "language": "zh"}""")
        val lines = "界线, 一"
        run(Workspace.LAYER_CREATE, """{"name": "$lines", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "长线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        // Metres east and north of 114.00013, 30.00027 as degrees, near enough at 30° N (1° of longitude about 96 486 m, of latitude 110 852 m).
        fun at(east: Double, north: Double) = "[${114.00013 + east / 96486}, ${30.00027 + north / 110852}]"
        run(Editing.START, """{"layer": "$lines"}""")
        // Up 50 m to the middle and down again, with a bend of 0.4 m on each half.
        val zigzag = listOf(at(0.0, 0.0), at(250.0, 25.4), at(500.0, 50.0), at(750.0, 25.4), at(1000.0, 0.0)).joinToString()
        run(Editing.ADD, """{"layer": "$lines", "geometry": {"type": "LineString", "coordinates": [$zigzag]}, "properties": {"名称": "折线"}}""")
        run(Editing.ADD, """{"layer": "$lines", "geometry": {"type": "LineString", "coordinates": [[114.00013, 30.00027], [114.01013, 30.00027]]}, "properties": {"名称": "直线"}}""")
        run(Editing.ADD, """{"layer": "$lines", "properties": {"名称": "无图形"}}""")
        run(Editing.START, """{"layer": "长线"}""")
        run(Editing.ADD, """{"layer": "长线", "geometry": {"type": "LineString", "coordinates": [[114.00013, 30.00027], [114.50013, 30.00027]]}}""")
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [
            [[114.3001, 30.6002], [114.3014, 30.6002], [114.3014, 30.6015], [114.3001, 30.6015], [114.3001, 30.6002]],
            [[114.3005, 30.6006], [114.3010, 30.6006], [114.3010, 30.6011], [114.3005, 30.6011], [114.3005, 30.6006]]]}}""")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.001, 30.001]}}""")
        run(Editing.SAVE_ALL)

        val simple = output(run(AnalysisActions.SIMPLIFY, """{"layer": "$lines", "metres": 5, "name": "简化"}"""))
        assertEquals(1, simple.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "the line with no shape")
        val zig = features("简化").single { value(it, "名称") == "折线" }
        assertEquals(3, positions(zig).size, "the two small bends gone, the big one kept")
        assertEquals(30.00027 + 50 / 110852.0, positions(zig).maxOf { it.second }, 1e-7)

        output(run(AnalysisActions.SMOOTH, """{"layer": "地块", "times": 1, "name": "平滑"}"""))
        val rings = features("平滑").single().getValue("geometry").jsonObject.getValue("coordinates").jsonArray
        assertEquals(listOf(9, 9), rings.map { it.jsonArray.size }, "each ring's four corners cut into eight, the hole still a ring")
        assertEquals(AnalysisActions.NOT_LINES, failure(run(AnalysisActions.SMOOTH, """{"layer": "野外点"}""")))
        assertEquals(AnalysisActions.OUT_OF_RANGE, failure(run(AnalysisActions.SMOOTH, """{"layer": "地块", "times": 6}""")))

        output(run(AnalysisActions.DENSIFY, """{"layer": "$lines", "metres": 100, "name": "加密"}"""))
        val straight = positions(features("加密").single { value(it, "名称") == "直线" })
        // 0.01° of longitude at 30° N is about 964 m: nine points put in, every 0.001°, all on the line as drawn in degrees.
        assertEquals(11, straight.size)
        straight.forEachIndexed { k, (x, y) ->
            assertEquals(114.00013 + k * 0.001, x, 1e-10)
            assertEquals(30.00027, y, 1e-12)
        }
        assertEquals(AnalysisActions.TOO_MANY, failure(run(AnalysisActions.DENSIFY, """{"layer": "长线", "metres": 0.001}""")), "48 km by the millimetre")
        assertEquals(AnalysisActions.NOT_LINES, failure(run(AnalysisActions.DENSIFY, """{"layer": "野外点", "metres": 10}""")))
        assertEquals(3, features(lines).size, "the layer stays as it is")
    }

    @Test
    fun centresEdgesAndRingsKeepHolesAsHoles() {
        run(Workspace.CREATE, """{"name": "中心", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "界线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val outer = "[[114.3001, 30.6002], [114.3014, 30.6002], [114.3014, 30.6015], [114.3001, 30.6015], [114.3001, 30.6002]]"
        // The hole off to one corner and drawn the same way round as the outer ring.
        val hole = "[[114.3002, 30.6003], [114.3006, 30.6003], [114.3006, 30.6007], [114.3002, 30.6007], [114.3002, 30.6003]]"
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [$outer, $hole]}, "properties": {"名称": "带洞"}}""")
        // A hook: the 3 by 3 square less the piece x 1..3, y 1..2, in steps of 0.0001°.
        val hook = listOf(0 to 0, 3 to 0, 3 to 1, 1 to 1, 1 to 2, 3 to 2, 3 to 3, 0 to 3, 0 to 0)
            .joinToString { (x, y) -> "[${114.31 + x * 0.0001}, ${30.61 + y * 0.0001}]" }
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[$hook]]}, "properties": {"名称": "钩"}}""")
        run(Editing.ADD, """{"layer": "地块", "properties": {"名称": "无图形"}}""")
        run(Editing.START, """{"layer": "界线"}""")
        run(Editing.ADD, """{"layer": "界线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.301, 30.6], [114.301, 30.601], [114.3, 30.6]]}, "properties": {"名称": "闭合"}}""")
        run(Editing.ADD, """{"layer": "界线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.301, 30.6], [114.301, 30.601]]}, "properties": {"名称": "没闭合"}}""")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.001, 30.001]}}""")
        run(Editing.SAVE_ALL)

        val centres = output(run(AnalysisActions.CENTRES, """{"layer": "地块", "name": "中心"}"""))
        assertEquals(1, centres.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        assertEquals(ToolResult.EMPTY, centres.getValue(ToolResult.WHY).jsonPrimitive.content)
        // Worked by hand in degrees, which over 150 m differ from metres by a scale that changes less than 1e-5:
        // the outer square (0.0013² at 114.30075, 30.60085) less the hole (0.0004² at 114.3004, 30.6005).
        val a = 0.0013 * 0.0013
        val h = 0.0004 * 0.0004
        val (cx, cy) = positions(features("中心").single { value(it, "名称") == "带洞" }).single()
        assertEquals((a * 114.30075 - h * 114.3004) / (a - h), cx, 1e-7)
        assertEquals((a * 30.60085 - h * 30.6005) / (a - h), cy, 1e-7)
        // The hook's middle is in the piece taken away (x = 9.5 / 7 steps, y = 1.5); the point on it is in the arm.
        val (hx, hy) = positions(features("中心").single { value(it, "名称") == "钩" }).single()
        assertEquals(114.31 + 9.5 / 7 * 0.0001, hx, 1e-8)
        assertEquals(30.61 + 1.5 * 0.0001, hy, 1e-8)
        output(run(AnalysisActions.CENTRES, """{"layer": "地块", "on_feature": true, "name": "落点"}"""))
        val (ox, oy) = positions(features("落点").single { value(it, "名称") == "钩" }).single()
        assertEquals(114.31 + 0.5 * 0.0001, ox, 1e-8, "the middle of the arm across at that height")
        assertEquals(30.61 + 1.5 * 0.0001, oy, 1e-8)

        val edges = output(run(AnalysisActions.AREA_TO_LINE, """{"layer": "地块", "name": "边"}"""))
        assertEquals(1, edges.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        val holed = features("边").single { value(it, "名称") == "带洞" }.getValue("geometry").jsonObject
        assertEquals("MultiLineString", holed.getValue("type").jsonPrimitive.content)
        assertEquals(2, holed.getValue("coordinates").jsonArray.size, "the outer ring and the hole")
        // And back: the hole is a hole again, not an area of its own.
        output(run(AnalysisActions.LINE_TO_AREA, """{"layer": "边", "name": "还原"}"""))
        val back = features("还原").single { value(it, "名称") == "带洞" }.getValue("geometry").jsonObject.getValue("coordinates").jsonArray
        assertEquals(1, back.size, "one area")
        fun ring(e: kotlinx.serialization.json.JsonElement) = e.jsonArray.map { it.jsonArray[0].jsonPrimitive.double to it.jsonArray[1].jsonPrimitive.double }
        val drawn = Json.parseToJsonElement("[$outer, $hole]").jsonArray.map(::ring)
        val made = back[0].jsonArray.map(::ring)
        assertEquals(drawn.map { it.size }, made.map { it.size }, "the outer ring first, then the hole")
        drawn.flatten().zip(made.flatten()).forEach { (d, m) ->
            assertEquals(d.first, m.first, 1e-12)
            assertEquals(d.second, m.second, 1e-12)
        }
        assertEquals(2, features("还原").size)

        val rings = output(run(AnalysisActions.LINE_TO_AREA, """{"layer": "界线", "name": "围起来"}"""))
        assertEquals(1, rings.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        assertEquals(ToolResult.NOT_CLOSED, rings.getValue(ToolResult.WHY).jsonPrimitive.content)
        assertEquals(listOf("闭合"), features("围起来").map { value(it, "名称") })
        assertEquals(AnalysisActions.NO_LINES, failure(run(AnalysisActions.LINE_TO_AREA, """{"layer": "野外点"}""")))
        assertEquals(AnalysisActions.NOT_AREAS, failure(run(AnalysisActions.AREA_TO_LINE, """{"layer": "野外点"}""")))
        assertEquals(3, features("地块").size, "the layer stays as it is")
    }

    // It says what is really missing, not just that the layer has nothing to work on.
    @Test
    fun aRefusalGivesTheReasonThereIs() {
        run(Workspace.CREATE, """{"name": "说清", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "一个点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "一个点", "name": "品位", "type": "string"}""")
        run(Editing.START, """{"layer": "一个点"}""")
        run(Editing.ADD, """{"layer": "一个点", "geometry": {"type": "Point", "coordinates": [114.1, 30.1]}, "properties": {"品位": "<0.05"}}""")
        run(Workspace.LAYER_CREATE, """{"name": "开口线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "开口线"}""")
        run(Editing.ADD, """{"layer": "开口线", "geometry": {"type": "LineString", "coordinates": [[114.1, 30.1], [114.2, 30.15], [114.3, 30.1]]}}""")
        run(Editing.SAVE_ALL)
        val before = layerNames()
        assertEquals(AnalysisActions.NOT_CLOSED, failure(run(AnalysisActions.LINE_TO_AREA, """{"layer": "开口线"}""")))
        assertEquals(AnalysisActions.TOO_FEW, failure(run(AnalysisActions.POINTS_TO_LINE, """{"layer": "一个点"}""")))
        assertEquals(AnalysisActions.NO_VALUES, failure(run(AnalysisActions.IDW, """{"layer": "一个点", "samples": "一个点", "field": "品位"}""")))
        assertEquals(AnalysisActions.NOT_GIVEN, failure(run(AnalysisActions.PUSH, """{"layer": "一个点", "distance": 10}""")))
        assertEquals(AnalysisActions.NOT_GIVEN, failure(run(AnalysisActions.PUSH, """{"layer": "一个点", "bearing": 10}""")))
        assertEquals(AnalysisActions.NOT_PICKED, failure(run(AnalysisActions.SUMMARIZE, """{"layer": "一个点"}""")))
        assertEquals(AnalysisActions.NOT_PICKED, failure(run(AnalysisActions.SPLIT_LINES, """{"layer": "开口线", "how": "points"}""")))
        assertEquals(before, layerNames(), "and no layer is made")
    }

    @Test
    fun pointsJoinInOrderOfNumbersEvenWrittenAsTextAndVerticesComeOutNumbered() {
        run(Workspace.CREATE, """{"name": "连线", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "观测点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "观测点", "name": "序号", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "观测点", "name": "路线", "type": "string"}""")
        run(Editing.START, """{"layer": "观测点"}""")
        fun point(x: Double?, order: String, route: String) = run(
            Editing.ADD,
            """{"layer": "观测点", ${if (x != null) "\"geometry\": {\"type\": \"Point\", \"coordinates\": [$x, 30.0]}, " else ""}"properties": {"序号": "$order", "路线": "$route"}}""",
        )
        // As texts "10" < "2" < "9"; as numbers 2, 9, 10.
        point(114.010, "10", "甲")
        point(114.009, "9", "甲")
        point(114.002, "2", "甲")
        point(114.5, "1", "乙") // alone in its group
        point(114.6, "3", " ") // no route
        point(114.7, "", "甲") // no order
        point(null, "1", "甲") // no position
        run(Editing.SAVE_ALL)

        val line = output(run(AnalysisActions.POINTS_TO_LINE, """{"layer": "观测点", "order_by": "序号", "group_by": "路线", "name": "路线线"}"""))
        assertEquals(4, line.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "one with no position, two with no value, one alone")
        assertEquals(null, line[ToolResult.WHY], "several reasons, none named")
        val made = features("路线线").single()
        assertEquals("甲", value(made, "路线"))
        assertEquals(listOf(114.002, 114.009, 114.010), positions(made).map { it.first })
        val all = output(run(AnalysisActions.POINTS_TO_LINE, """{"layer": "观测点", "name": "全部"}"""))
        assertEquals(ToolResult.EMPTY, all.getValue(ToolResult.WHY).jsonPrimitive.content)
        assertEquals(listOf(114.010, 114.009, 114.002, 114.5, 114.6, 114.7), positions(features("全部").single()).map { it.first }, "in the order they were added")
        assertEquals(AnalysisActions.NO_FIELD, failure(run(AnalysisActions.POINTS_TO_LINE, """{"layer": "观测点", "order_by": "点号"}""")))

        run(Workspace.LAYER_CREATE, """{"name": "剖面", "language": "zh", "template": "field-line"}""")
        run(Workspace.FIELD_ADD, """{"layer": "剖面", "name": "vertex", "type": "string"}""")
        run(Editing.START, """{"layer": "剖面"}""")
        run(Editing.ADD, """{"layer": "剖面", "geometry": {"type": "LineString", "coordinates": [[114.1, 30.1], [114.2, 30.15], [114.3, 30.1]]}, "properties": {"名称": "一号", "vertex": "旧值"}}""")
        run(Editing.ADD, """{"layer": "剖面", "properties": {"名称": "无图形"}}""")
        run(Editing.SAVE_ALL)
        assertEquals(AnalysisActions.NOT_POINTS, failure(run(AnalysisActions.POINTS_TO_LINE, """{"layer": "剖面"}""")))
        val vertices = output(run(AnalysisActions.VERTICES, """{"layer": "剖面", "name": "折点"}"""))
        assertEquals(1, vertices.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        val taken = features("折点")
        assertEquals(listOf("1", "2", "3"), taken.map { value(it, "vertex2") }, "the layer's own vertex field is not written over")
        assertEquals(listOf("旧值", "旧值", "旧值"), taken.map { value(it, "vertex") })
        assertEquals(listOf(114.2 to 30.15), positions(taken[1]))
        output(run(AnalysisActions.VERTICES, """{"layer": "剖面", "ends_only": true, "name": "端点"}"""))
        assertEquals(listOf(114.1, 114.3), features("端点").flatMap { positions(it) }.map { it.first })
        assertEquals(2, features("剖面").size, "the layer stays as it is")
    }

    @Test
    fun linesAreCutByLengthAtPointsAndAtEveryVertex() {
        run(Workspace.CREATE, """{"name": "切分", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "剖面", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "长线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "分层点", "language": "zh"}""")
        run(Editing.START, """{"layer": "剖面"}""")
        // 0.01° of longitude at 30° N, about 964.9 m (1° about 96 486 m).
        run(Editing.ADD, """{"layer": "剖面", "geometry": {"type": "LineString", "coordinates": [[114.0, 30.0], [114.01, 30.0]]}, "properties": {"名称": "直"}}""")
        run(Editing.ADD, """{"layer": "剖面", "geometry": {"type": "LineString", "coordinates": [[114.1, 30.1], [114.1, 30.1], [114.101, 30.1], [114.101, 30.101]]}, "properties": {"名称": "折"}}""")
        run(Editing.ADD, """{"layer": "剖面", "properties": {"名称": "无图形"}}""")
        run(Editing.START, """{"layer": "长线"}""")
        run(Editing.ADD, """{"layer": "长线", "geometry": {"type": "LineString", "coordinates": [[114.0, 30.0], [114.5, 30.0]]}}""")
        run(Editing.START, """{"layer": "分层点"}""")
        // About 1.1 m off the line: a cut. About 11 m off: none. Past the line's end: nearest its end, no cut.
        for ((x, y) in listOf(114.003 to 30.00001, 114.007 to 30.0001, 114.02 to 30.0)) {
            run(Editing.ADD, """{"layer": "分层点", "geometry": {"type": "Point", "coordinates": [$x, $y]}}""")
        }
        run(Editing.SAVE_ALL)

        val byLength = output(run(AnalysisActions.SPLIT_LINES, """{"layer": "剖面", "how": "length", "metres": 300, "name": "按长度"}"""))
        assertEquals(1, byLength.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        assertEquals(ToolResult.EMPTY, byLength.getValue(ToolResult.WHY).jsonPrimitive.content)
        val straight = features("按长度").filter { value(it, "名称") == "直" }
        assertEquals(listOf("1", "2", "3", "4"), straight.map { value(it, "piece") }, "300, 300, 300 and what is left, about 65 m")
        assertEquals(114.0 + 300 / 96486.0, positions(straight[0]).last().first, 1e-6)
        assertEquals(positions(straight[0]).last(), positions(straight[1]).first(), "the pieces meet")
        assertEquals(114.01, positions(straight.last()).last().first, 1e-12)

        output(run(AnalysisActions.SPLIT_LINES, """{"layer": "剖面", "how": "points", "points": "分层点", "within": 5, "name": "按点"}"""))
        val atPoints = features("按点").filter { value(it, "名称") == "直" }
        assertEquals(2, atPoints.size)
        assertEquals(114.003, positions(atPoints[0]).last().first, 1e-7)
        assertEquals(30.0, positions(atPoints[0]).last().second, 1e-12, "on the line as drawn, not at the point")

        output(run(AnalysisActions.SPLIT_LINES, """{"layer": "剖面", "how": "segments", "name": "每段"}"""))
        assertEquals(listOf("直", "折", "折"), features("每段").map { value(it, "名称") }, "the repeated point is no segment")

        assertEquals(AnalysisActions.TOO_MANY, failure(run(AnalysisActions.SPLIT_LINES, """{"layer": "长线", "how": "length", "metres": 0.01}""")), "48 km by the centimetre")
        assertEquals(AnalysisActions.NOT_PICKED, failure(run(AnalysisActions.SPLIT_LINES, """{"layer": "剖面", "how": "points"}""")))
        assertEquals(AnalysisActions.NO_LINES, failure(run(AnalysisActions.SPLIT_LINES, """{"layer": "分层点", "how": "segments"}""")))
        assertEquals(3, features("剖面").size, "the layer stays as it is")
    }

    @Test
    fun boundsGoRoundFeaturesOrTheWholeLayerAndMovesTurnClockwise() {
        run(Workspace.CREATE, """{"name": "外框", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "界线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        for ((x, y) in listOf(114.0 to 30.0, 114.001 to 30.0, 114.001 to 30.001, 114.0 to 30.001, 114.0005 to 30.0005)) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [$x, $y]}}""")
        }
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": ${square(114.2, 30.2, 114.201, 30.201)}, "properties": {"名称": "方"}}""")
        // There and back along one edge: an area of no area. (Three points on one line in degrees
        // are not on one line in metres, the meridians lean together.)
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.3], [114.301, 30.301], [114.3, 30.3], [114.301, 30.301], [114.3, 30.3]]]}, "properties": {"名称": "扁"}}""")
        run(Editing.START, """{"layer": "界线"}""")
        run(Editing.ADD, """{"layer": "界线", "geometry": {"type": "LineString", "coordinates": [[114.0, 30.0], [114.001, 30.0]]}, "properties": {"名称": "东西"}}""")
        run(Editing.SAVE_ALL)

        assertEquals(AnalysisActions.FLAT_EACH, failure(run(AnalysisActions.BOUNDS, """{"layer": "采样点", "how": "hull"}""")), "a point alone has no area round it")
        output(run(AnalysisActions.BOUNDS, """{"layer": "采样点", "how": "hull", "whole": true, "name": "范围"}"""))
        assertEquals(5, positions(features("范围").single()).size, "four corners, closed; the middle point inside")
        output(run(AnalysisActions.BOUNDS, """{"layer": "采样点", "how": "circle", "whole": true, "name": "圆"}"""))
        assertEquals(CIRCLE_SIDES + 1, positions(features("圆").single()).size)
        val boxes = output(run(AnalysisActions.BOUNDS, """{"layer": "地块", "how": "box", "name": "框"}"""))
        assertEquals(1, boxes.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        assertEquals(ToolResult.FLAT, boxes.getValue(ToolResult.WHY).jsonPrimitive.content)
        val box = features("框").single()
        assertEquals("方", value(box, "名称"))
        // The box is drawn along the axes of the metric projection, where the meridians of this
        // square lean a little: back in degrees it holds the square and is wider by well under 1 m.
        val corners = positions(box)
        assertTrue(corners.minOf { it.first } <= 114.2 + 1e-12)
        assertEquals(114.2, corners.minOf { it.first }, 1e-5)
        assertTrue(corners.maxOf { it.second } >= 30.201 - 1e-12)
        assertEquals(30.201, corners.maxOf { it.second }, 1e-5)

        output(run(AnalysisActions.MOVE, """{"layer": "界线", "east": 100, "name": "东移"}"""))
        val east = positions(features("东移").single())
        // 1° of longitude at 30° N is about 96 486 m.
        assertEquals(114.0 + 100 / 96486.0, east[0].first, 1e-6)
        assertEquals(30.0, east[0].second, 1e-6)
        output(run(AnalysisActions.MOVE, """{"layer": "界线", "degrees": 90, "name": "转"}"""))
        val (west, eastEnd) = positions(features("转").single())
        assertEquals(114.0005, west.first, 1e-7, "turned about its middle")
        assertEquals(114.0005, eastEnd.first, 1e-7)
        // Clockwise: the east end goes south. About 96.5 m long, 1° of latitude about 110 852 m.
        assertEquals(96.486 / 110852, west.second - eastEnd.second, 1e-6)
        assertEquals(AnalysisActions.OUT_OF_RANGE, failure(run(AnalysisActions.MOVE, """{"layer": "界线", "scale": 0}""")))
        assertEquals(1, features("界线").size, "the layer stays as it is")
    }

    @Test
    fun thiessenCellsSplitTheGroundBetweenPointsAndAGridNumbersItsCellsFromTheTop() {
        run(Workspace.CREATE, """{"name": "泰森", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "雨量站", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "范围", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "雨量站"}""")
        for ((name, at) in listOf("甲" to "[114.0, 30.0]", "乙" to "[114.01, 30.0]", "丙" to "[114.0, 30.01]", "甲又一次" to "[114.0, 30.0]")) {
            run(Editing.ADD, """{"layer": "雨量站", "geometry": {"type": "Point", "coordinates": $at}, "properties": {"点名": "$name"}}""")
        }
        run(Editing.ADD, """{"layer": "雨量站", "properties": {"点名": "无图形"}}""")
        run(Editing.START, """{"layer": "范围"}""")
        run(Editing.ADD, """{"layer": "范围", "geometry": ${square(114.0, 30.0, 114.01, 30.01)}}""")
        run(Editing.SAVE_ALL)

        val made = output(run(AnalysisActions.THIESSEN, """{"layer": "雨量站", "name": "泰森"}"""))
        assertEquals(2, made.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "the one with no shape and the one at the same spot")
        assertEquals(null, made[ToolResult.WHY])
        val cells = features("泰森")
        assertEquals(listOf("甲", "乙", "丙"), cells.map { value(it, "点名") })
        val first = positions(cells[0])
        // Halfway to 乙 on the east (0.005°), and on the west the frame: a tenth of the longer side,
        // 0.01° of latitude, about 110.85 m, which is 110.85 / 96 486 of a degree of longitude.
        assertEquals(114.005, first.maxOf { it.first }, 1e-5)
        assertEquals(114.0 - 110.85 / 96486, first.minOf { it.first }, 1e-5)

        output(run(AnalysisActions.GRID, """{"layer": "范围", "metres": 500, "name": "网格"}"""))
        val grid = features("网格")
        // About 965 m across and 1 108 m up: two columns and three rows.
        assertEquals(6, grid.size)
        assertEquals(setOf("1", "2", "3"), grid.map { value(it, "row") }.toSet())
        assertEquals(setOf("1", "2"), grid.map { value(it, "column") }.toSet())
        val top = positions(grid.first { value(it, "row") == "1" && value(it, "column") == "1" })
        val below = positions(grid.first { value(it, "row") == "2" && value(it, "column") == "1" })
        assertTrue(top.minOf { it.second } > below.minOf { it.second }, "row 1 at the top")
        // From the box's lower left, the box drawn in metres: back in degrees a hair below the square, well under 1 m.
        val lowest = grid.flatMap { positions(it) }.minOf { it.second }
        assertTrue(lowest <= 30.0 + 1e-12)
        assertEquals(30.0, lowest, 1e-5)
        assertEquals(AnalysisActions.TOO_MANY, failure(run(AnalysisActions.GRID, """{"layer": "范围", "metres": 0.5}""")))
        assertEquals(AnalysisActions.NOT_POINTS, failure(run(AnalysisActions.THIESSEN, """{"layer": "范围"}""")))
    }

    @Test
    fun singlePartsKeepHolesAndValuesAndSplittingByFieldLeavesBlankValuesOut() {
        run(Workspace.CREATE, """{"name": "拆分", "language": "zh"}""")
        // A layer of areas of several pieces, made as a tool would make it.
        val g = { text: String -> Json.parseToJsonElement(text).jsonObject }
        importRows(
            workspace.current!!, "MULTIPOLYGON", "EPSG:4490",
            listOf(org.geocrew.core.edit.Field("名称", org.geocrew.core.edit.FieldType.STRING)),
            listOf(
                // Two pieces, the first with a hole.
                g("""{"type": "MultiPolygon", "coordinates": [[[[114.0, 30.0], [114.01, 30.0], [114.01, 30.01], [114.0, 30.01], [114.0, 30.0]], [[114.002, 30.002], [114.003, 30.002], [114.003, 30.003], [114.002, 30.002]]], [[[114.1, 30.1], [114.1000001, 30.1], [114.1000001, 30.1000001], [114.1, 30.1]]]]}""") to
                    mapOf("名称" to JsonPrimitive("两块")),
                g("""{"type": "MultiPolygon", "coordinates": [[[[114.2, 30.2], [114.21, 30.2], [114.21, 30.21], [114.2, 30.2]]]]}""") to mapOf("名称" to JsonPrimitive("一块")),
                null to mapOf("名称" to JsonPrimitive("没图形")),
            ),
            "地块",
        )
        val single = output(run(AnalysisActions.SINGLE_PARTS, """{"layer": "地块", "name": "单块"}"""))
        assertEquals(1, single.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        assertEquals(ToolResult.EMPTY, single.getValue(ToolResult.WHY).jsonPrimitive.content)
        val parts = features("单块")
        assertEquals(listOf("两块", "两块", "一块"), parts.map { value(it, "名称") })
        assertEquals(listOf("Polygon", "Polygon", "Polygon"), parts.map { it.getValue("geometry").jsonObject.getValue("type").jsonPrimitive.content })
        assertEquals(2, parts[0].getValue("geometry").jsonObject.getValue("coordinates").jsonArray.size, "the hole stays with its piece")
        // The tiny piece, about 1 cm across, is still its own area.
        assertEquals(114.1, positions(parts[1]).minOf { it.first }, 1e-9)
        assertEquals(3, features("地块").size, "the layer stays as it is")

        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        for ((name, rock) in listOf("A1" to "砂岩", "A2" to "泥岩", "A3" to "砂岩", "A4" to "", "A5" to null, "A6" to " 砂岩")) {
            val properties = buildString {
                append(""""点名": "$name"""")
                if (rock != null) append(""", "描述": "$rock"""")
            }
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [114.0, 30.0]}, "properties": {$properties}}""")
        }
        run(Editing.ADD, """{"layer": "采样点", "properties": {"点名": "A7", "描述": "泥岩"}}""")
        run(Editing.SAVE_ALL)
        val split = output(run(AnalysisActions.SPLIT_BY_FIELD, """{"layer": "采样点", "field": "描述"}"""))
        // Empty and missing values are left out; " 砂岩" is written apart from "砂岩", so it is a value of its own.
        assertEquals(2, split.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        assertEquals(ToolResult.BLANK, split.getValue(ToolResult.WHY).jsonPrimitive.content)
        assertEquals(listOf("采样点_砂岩", "采样点_泥岩", "采样点_ 砂岩"), split.getValue(ToolResult.LAYERS).jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("A1", "A3"), features("采样点_砂岩").map { value(it, "点名") })
        assertEquals(listOf("A2", "A7"), features("采样点_泥岩").map { value(it, "点名") }, "a feature with no shape goes along")
        assertEquals(7, features("采样点").size, "the layer stays as it is")
        assertEquals(AnalysisActions.NO_FIELD, failure(run(AnalysisActions.SPLIT_BY_FIELD, """{"layer": "采样点", "field": "岩性"}""")))
    }

    @Test
    fun reprojectingKeepsHeightsAndSaysWhenBeijingOrXianMakeItAnEstimate() {
        run(Workspace.CREATE, """{"name": "换坐标", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [114.0, 30.0, 52.5]}, "properties": {"点名": "中央经线上"}}""")
        run(Editing.ADD, """{"layer": "采样点", "properties": {"点名": "没图形"}}""")
        run(Editing.SAVE_ALL)

        val gauss = output(run(AnalysisActions.REPROJECT, """{"layer": "采样点", "srs": "EPSG:4547"}"""))
        assertEquals("采样点_4547", gauss.getValue(ToolResult.LAYER).jsonPrimitive.content)
        assertEquals(0, gauss.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "the one with no shape goes along")
        assertEquals(null, gauss[ToolResult.ESTIMATE], "CGCS2000 to CGCS2000: exact")
        val moved = features("采样点_4547")
        assertEquals(listOf("中央经线上", "没图形"), moved.map { value(it, "点名") })
        val at = moved[0].getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
        // On the zone's central meridian 114° E: easting 500 000 m; northing the GRS80 meridian arc to 30° N,
        // 3 320 113.398 m by integrating a(1 − e²) / (1 − e² sin²φ)^1.5 from 0 to 30°.
        assertEquals(500000.0, at[0], 1e-3)
        assertEquals(3320113.398, at[1], 1e-2)
        assertEquals(52.5, at[2], 1e-9, "the height stays")

        // From Xian 1980's Gauss zone (EPSG:2383, CM 114° E) back to CGCS2000: only an estimate, from the source's side too.
        importRows(
            workspace.current!!, "POINT", "EPSG:2383",
            listOf(org.geocrew.core.edit.Field("名称", org.geocrew.core.edit.FieldType.STRING)),
            listOf(Json.parseToJsonElement("""{"type": "Point", "coordinates": [500000.0, 3320000.0]}""").jsonObject to mapOf("名称" to JsonPrimitive("西安80点"))),
            "旧图",
        )
        val back = output(run(AnalysisActions.REPROJECT, """{"layer": "旧图", "srs": "EPSG:4490", "name": "旧图_2000"}"""))
        assertEquals(true, back.getValue(ToolResult.ESTIMATE).jsonPrimitive.content.toBoolean())
        // Into another Xian 1980 CRS: one datum, exact.
        val same = output(run(AnalysisActions.REPROJECT, """{"layer": "旧图", "srs": "EPSG:4610"}"""))
        assertEquals(null, same[ToolResult.ESTIMATE])
        assertEquals(114.0, positions(features(same.getValue(ToolResult.LAYER).jsonPrimitive.content).single()).single().first, 1e-6)

        // The old map again with a place's seven parameters: no estimate, and where they put it, 100-odd metres from the estimate.
        val seven = SevenParameters(-15.3, 120.7, 48.9, 1.5, -2.25, 3.75, -6.5).wkt(SevenParameters.Datum.XIAN_1980, 114.0)
        val exact = output(run(AnalysisActions.REPROJECT, buildJsonObject { put("layer", "旧图"); put("really", seven); put("srs", "EPSG:4490"); put("name", "旧图_准") }.toString()))
        assertEquals(null, exact[ToolResult.ESTIMATE])
        val (lon, lat) = positions(features("旧图_准").single()).single()
        val (lon0, lat0) = positions(features("旧图_2000").single()).single()
        val expected = Crs.transform(seven, "EPSG:4490", doubleArrayOf(500000.0, 3320000.0))
        assertEquals(expected[0], lon, 1e-9)
        assertEquals(expected[1], lat, 1e-9)
        assertTrue(Geodesic.distance(Shapes.Xy(lon0, lat0), Shapes.Xy(lon, lat)) in 50.0..300.0, "$lon, $lat")
        // A layer whose file says the wrong CRS: its numbers stay, and say what they are.
        val put = output(run(AnalysisActions.REPROJECT, """{"layer": "旧图", "really": "EPSG:4547", "srs": "EPSG:4547", "name": "改对的"}"""))
        assertEquals("改对的", put.getValue(ToolResult.LAYER).jsonPrimitive.content)
        assertEquals(500000.0 to 3320000.0, positions(features("改对的").single()).single())
        assertEquals("EPSG:4547", workspace.current!!.layers.first { it.name == "改对的" }.srs)
        // Metres in a layer that says it is in degrees: off the earth till told what they are, then on the central meridian at 30° N, as above.
        importRows(
            workspace.current!!, "POINT", "EPSG:4490", emptyList(),
            listOf(Json.parseToJsonElement("""{"type": "Point", "coordinates": [500000.0, 3320113.398]}""").jsonObject to emptyMap()), "填错的",
        )
        output(run(AnalysisActions.REPROJECT, """{"layer": "填错的", "really": "EPSG:4547", "srs": "EPSG:4490", "name": "放对的"}"""))
        val (x, y) = positions(features("放对的").single()).single()
        assertEquals(114.0, x, 1e-7)
        assertEquals(30.0, y, 1e-7)
        assertEquals(AnalysisActions.UNKNOWN_CRS, failure(run(AnalysisActions.REPROJECT, """{"layer": "旧图", "really": "EPSG:99999999", "srs": "EPSG:4490"}""")))

        assertEquals(AnalysisActions.SAME_CRS, failure(run(AnalysisActions.REPROJECT, """{"layer": "采样点", "srs": "EPSG:4490"}""")))
        assertEquals(AnalysisActions.UNKNOWN_CRS, failure(run(AnalysisActions.REPROJECT, """{"layer": "采样点", "srs": "EPSG:99999999"}""")))
        assertEquals(2, features("采样点").size, "the layer stays as it is")
    }

    @Test
    fun parallelLinesRunBesideOnTheSideAskedAndMeetAtCorners() {
        run(Workspace.CREATE, """{"name": "平行线", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "道路", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "混合", "language": "zh"}""")
        run(Editing.START, """{"layer": "道路"}""")
        // East along 30° N, then north: an L, its corner at 114.01° E.
        run(Editing.ADD, """{"layer": "道路", "geometry": {"type": "LineString", "coordinates": [[114.0, 30.0], [114.01, 30.0], [114.01, 30.01]]}, "properties": {"名称": "拐弯"}}""")
        run(Editing.ADD, """{"layer": "道路", "properties": {"名称": "没图形"}}""")
        run(Editing.SAVE_ALL)

        val both = output(run(AnalysisActions.PARALLEL, """{"layer": "道路", "metres": 10, "name": "两边"}"""))
        assertEquals(1, both.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        assertEquals(ToolResult.EMPTY, both.getValue(ToolResult.WHY).jsonPrimitive.content)
        val lines = features("两边")
        assertEquals(listOf("left", "right"), lines.map { value(it, "side") })
        assertEquals(listOf("拐弯", "拐弯"), lines.map { value(it, "名称") })
        // 10 m of latitude is 10 / 110 852 of a degree: left of an eastward line is north.
        val left = positions(lines[0])
        val right = positions(lines[1])
        assertEquals(30.0 + 10 / 110852.0, left.first().second, 1e-6)
        assertEquals(30.0 - 10 / 110852.0, right.first().second, 1e-6)
        // The inner corner is 10 m west of 114.01° E (1° of longitude at 30° N about 96 486 m), the outer 10 m east.
        assertEquals(114.01 - 10 / 96486.0, left[1].first, 1e-6)
        assertEquals(114.01 + 10 / 96486.0, right[1].first, 1e-6)
        assertEquals(3, right.size, "the right angle meets at its mitre, no cut")

        output(run(AnalysisActions.PARALLEL, """{"layer": "道路", "metres": 10, "side": "right", "name": "右边"}"""))
        assertEquals(listOf(null), features("右边").map { value(it, "side") }, "one side: no side field")
        assertEquals(AnalysisActions.OUT_OF_RANGE, failure(run(AnalysisActions.PARALLEL, """{"layer": "道路", "metres": 0}""")))
        run(Editing.START, """{"layer": "混合"}""")
        run(Editing.ADD, """{"layer": "混合", "geometry": {"type": "Point", "coordinates": [114.0, 30.0]}}""")
        run(Editing.SAVE_ALL)
        assertEquals(AnalysisActions.NO_LINES, failure(run(AnalysisActions.PARALLEL, """{"layer": "混合", "metres": 5}""")))
        assertEquals(2, features("道路").size, "the layer stays as it is")
    }

    @Test
    fun checkingGeometrySkipsFeaturesWithNoShapeAndRepairingSplitsABowTie() {
        run(Workspace.CREATE, """{"name": "检查几何", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "好地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "地块"}""")
        // A bow tie drawn on a rectangle not on any grid: its edges are the rectangle's diagonals, so they cross at its middle.
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.3137, 30.6091], [114.3137, 30.6], [114.3, 30.6091], [114.3, 30.6]]]}, "properties": {"名称": "蝶形"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.4, 30.6], [114.41, 30.6], [114.41, 30.61], [114.4, 30.6]]]}, "properties": {"名称": "好的"}}""")
        run(Editing.ADD, """{"layer": "地块", "properties": {"名称": "没图形"}}""")
        run(Editing.SAVE_ALL)
        run(Editing.START, """{"layer": "好地块"}""")
        run(Editing.ADD, """{"layer": "好地块", "geometry": {"type": "Polygon", "coordinates": [[[114.4, 30.6], [114.41, 30.6], [114.41, 30.61], [114.4, 30.6]]]}, "properties": {"名称": "好的"}}""")
        run(Editing.ADD, """{"layer": "好地块", "properties": {"名称": "没图形"}}""")
        run(Editing.SAVE_ALL)

        assertEquals("自己和自己相交", checkReason("Self-intersection", true))
        assertEquals("Self-intersection", checkReason("Self-intersection", false))
        assertEquals("Something new", checkReason("Something new", true), "a reason GeoCrew does not know stays as it is")
        assertEquals(AnalysisActions.NOT_LINES, failure(run(AnalysisActions.CHECK_GEOMETRY, """{"layer": "野外点"}""")))
        assertEquals(AnalysisActions.ALL_VALID, failure(run(AnalysisActions.CHECK_GEOMETRY, """{"layer": "好地块"}""")), "a feature with no shape does not make it fail")

        val before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        val checked = try {
            output(run(AnalysisActions.CHECK_GEOMETRY, """{"layer": "地块", "name": "问题"}"""))
        } finally {
            java.util.Locale.setDefault(before)
        }
        assertEquals(1, checked.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "the feature with no shape is not checked")
        assertEquals(ToolResult.EMPTY, checked.getValue(ToolResult.WHY).jsonPrimitive.content)
        val problems = features("问题")
        assertEquals(listOf("蝶形"), problems.map { value(it, "名称") }, "only the bow tie, with its values")
        assertTrue(value(problems.single(), "问题") in setOf("自己和自己相交", "边界自己相交"), "the reason in Chinese: ${problems.single()}")
        val (x, y) = positions(problems.single()).single()
        assertEquals((114.3 + 114.3137) / 2, x, 1e-9, "where the diagonals cross")
        assertEquals((30.6 + 30.6091) / 2, y, 1e-9)

        val repaired = output(run(AnalysisActions.REPAIR_GEOMETRY, """{"layer": "地块", "name": "修复"}"""))
        assertEquals(1, repaired.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        val byName = features("修复").associateBy { value(it, "名称") }
        assertEquals(setOf("蝶形", "好的"), byName.keys)
        val tie = byName.getValue("蝶形").getValue("geometry").jsonObject
        assertEquals("MultiPolygon", tie.getValue("type").jsonPrimitive.content, "the two halves of the tie: $tie")
        assertEquals(2, tie.getValue("coordinates").jsonArray.size)
        assertEquals(4, positions(byName.getValue("好的")).size, "a valid area keeps its shape")
        assertEquals(3, features("地块").size, "the layer stays as it is")
        assertEquals(AnalysisActions.NOT_LINES, failure(run(AnalysisActions.REPAIR_GEOMETRY, """{"layer": "野外点"}""")))
    }

    // A square [side] metres each way with its south-west corner [east] and [north] metres from (114.98765° E, 45.1234° N),
    // in degrees from the ellipsoid's radii of curvature there (dφ = 1 / M, dλ = 1 / (N cos φ)): independent of how a tool measures.
    private fun metreSquare(east: Double, north: Double, side: Double): String {
        val a = 6378137.0
        val e2 = (1 / 298.257223563) * (2 - 1 / 298.257223563)
        val phi = Math.toRadians(45.1234)
        val w = 1 - e2 * Math.sin(phi) * Math.sin(phi)
        val lat = Math.toDegrees(1 / (a * (1 - e2) / Math.pow(w, 1.5)))
        val lon = Math.toDegrees(1 / (a / Math.sqrt(w) * cos(phi)))
        val x0 = 114.98765 + east * lon
        val y0 = 45.1234 + north * lat
        val x1 = x0 + side * lon
        val y1 = y0 + side * lat
        return "[[$x0, $y0], [$x1, $y0], [$x1, $y1], [$x0, $y1], [$x0, $y0]]"
    }

    @Test
    fun fillingHolesAndRemovingSmallAreasMeasureOnTheEllipsoidAndKeepTheRest() {
        run(Workspace.CREATE, """{"name": "填孔", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val g = { text: String -> Json.parseToJsonElement(text).jsonObject }
        val name = { n: String -> mapOf("名称" to JsonPrimitive(n)) }
        importRows(
            workspace.current!!, "MULTIPOLYGON", "EPSG:4490",
            listOf(org.geocrew.core.edit.Field("名称", org.geocrew.core.edit.FieldType.STRING)),
            listOf(
                // 100 m across with holes of 100 m² and 400 m²: 9 500 m² of area.
                g("""{"type": "MultiPolygon", "coordinates": [[${metreSquare(0.0, 0.0, 100.0)}, ${metreSquare(10.0, 10.0, 10.0)}, ${metreSquare(50.0, 50.0, 20.0)}]]}""") to name("两洞"),
                // 2 500 m², and a 9 m² speck 300 m off.
                g("""{"type": "MultiPolygon", "coordinates": [[${metreSquare(200.0, 0.0, 50.0)}], [${metreSquare(600.0, 0.0, 3.0)}]]}""") to name("碎块"),
                g("""{"type": "MultiPolygon", "coordinates": [[${metreSquare(0.0, 300.0, 5.0)}]]}""") to name("小块"),
                null to name("没图形"),
            ),
            "地块",
        )
        fun rings(feature: JsonObject): List<Int> = feature.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonArray.size }

        output(run(AnalysisActions.FILL_HOLES, """{"layer": "地块", "below": 150, "name": "填小洞"}"""))
        val filled = features("填小洞").associateBy { value(it, "名称") }
        assertEquals(setOf("两洞", "碎块", "小块", "没图形"), filled.keys, "every feature goes along")
        assertEquals(listOf(2), rings(filled.getValue("两洞")), "the 100 m² hole is filled, the 400 m² one stays")
        assertEquals(listOf(1, 1), rings(filled.getValue("碎块")))
        output(run(AnalysisActions.FILL_HOLES, """{"layer": "地块", "name": "全填"}"""))
        assertEquals(listOf(1), rings(features("全填").first { value(it, "名称") == "两洞" }), "with no size every hole is filled")
        assertEquals(AnalysisActions.NO_HOLES, failure(run(AnalysisActions.FILL_HOLES, """{"layer": "地块", "below": 50}""")))

        val large = output(run(AnalysisActions.DROP_SMALL, """{"layer": "地块", "below": 150, "name": "去碎"}"""))
        assertEquals(1, large.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "only the 25 m² area goes whole")
        assertEquals(ToolResult.SMALL, large.getValue(ToolResult.WHY).jsonPrimitive.content)
        val kept = features("去碎").associateBy { value(it, "名称") }
        assertEquals(setOf("两洞", "碎块", "没图形"), kept.keys)
        assertEquals(1, rings(kept.getValue("碎块")).size, "the speck goes, the 2 500 m² part stays")
        assertEquals(listOf(3), rings(kept.getValue("两洞")), "kept with its holes")
        // 9 500 m² once its holes are taken off: under 9 600, though its outer ring holds 10 000.
        val holesOff = output(run(AnalysisActions.DROP_SMALL, """{"layer": "地块", "below": 9600, "name": "只剩没图形"}"""))
        assertEquals(3, holesOff.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        assertEquals(listOf("没图形"), features("只剩没图形").map { value(it, "名称") })
        assertEquals(AnalysisActions.NO_SMALL, failure(run(AnalysisActions.DROP_SMALL, """{"layer": "地块", "below": 8}""")))
        assertEquals(AnalysisActions.OUT_OF_RANGE, failure(run(AnalysisActions.DROP_SMALL, """{"layer": "地块", "below": 0}""")))
        assertEquals(AnalysisActions.NOT_AREAS, failure(run(AnalysisActions.FILL_HOLES, """{"layer": "野外点"}""")))
        assertEquals(4, features("地块").size, "the layer stays as it is")
    }

    @Test
    fun removingDuplicatesKeepsTheFirstAndEveryFeatureWithNoShape() {
        run(Workspace.CREATE, """{"name": "去重", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        val add = { x: String, n: String -> run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [$x, 30.5]}, "properties": {"点名": "$n"}}""") }
        add("114.123456789", "P1")
        add("114.1234567890", "P1")
        add("114.123456789", "P1b")
        add("114.123456790", "P1")
        run(Editing.ADD, """{"layer": "采样点", "properties": {"点名": "空"}}""")
        run(Editing.ADD, """{"layer": "采样点", "properties": {"点名": "空"}}""")
        run(Editing.SAVE_ALL)
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "三角"}}""")
        // The same triangle drawn from another corner the other way round.
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.31, 30.61], [114.31, 30.6], [114.3, 30.6], [114.31, 30.61]]]}, "properties": {"名称": "三角"}}""")
        run(Editing.SAVE_ALL)

        val unique = output(run(AnalysisActions.DEDUPE, """{"layer": "采样点", "name": "不重复"}"""))
        assertEquals(1, unique.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "only the same place with the same values")
        assertEquals(ToolResult.DUPLICATE, unique.getValue(ToolResult.WHY).jsonPrimitive.content)
        assertEquals(listOf("P1", "P1b", "P1", "空", "空"), features("不重复").map { value(it, "点名") }, "the first stays, a billionth of a degree off is another place, no shape all stay")
        val placesOnly = output(run(AnalysisActions.DEDUPE, """{"layer": "采样点", "same_values": false, "name": "按位置"}"""))
        assertEquals(2, placesOnly.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        assertEquals(listOf("P1", "P1", "空", "空"), features("按位置").map { value(it, "点名") })
        assertEquals(1, features(output(run(AnalysisActions.DEDUPE, """{"layer": "地块"}""")).getValue(ToolResult.LAYER).jsonPrimitive.content).size, "an area from another corner is the same area")
        assertEquals(AnalysisActions.NO_DUPLICATES, failure(run(AnalysisActions.DEDUPE, """{"layer": "按位置"}""")))
        assertEquals(6, features("采样点").size, "the layer stays as it is")
    }

    @Test
    fun fieldStatisticsKeepTinyNumbersAndCountWhatIsNotANumber() {
        run(Workspace.CREATE, """{"name": "统计", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "品位", "type": "real"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        val add = { grade: String, rock: String -> run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [114.1, 30.5]}, "properties": {"品位": $grade, "描述": $rock}}""") }
        add("3.2e-7", "\"砂岩\"")
        add("3.4e-7", "\"<0.05\"")
        add("3.0e-7", "\"砂岩\"")
        add("null", "null")
        run(Editing.SAVE_ALL)

        val grade = output(run(AnalysisActions.FIELD_STATS, """{"layer": "采样点", "field": "品位"}"""))
        val figures = grade.getValue(ToolResult.FIGURES).jsonObject.mapValues { it.value.jsonPrimitive.content }
        // By hand: (3.2 + 3.4 + 3.0) / 3 = 3.2 (e-7); spread sqrt((0² + 0.2² + 0.2²) / 2) = 0.2 (e-7). Not 0.0.
        assertEquals("4", figures["features"])
        assertEquals("1", figures["empty"])
        assertEquals("3", figures["numbers"])
        assertEquals("3e-7", figures["min"])
        assertEquals("3.4e-7", figures["max"])
        assertEquals("9.6e-7", figures["sum"])
        assertEquals("3.2e-7", figures["mean"])
        assertEquals("3.2e-7", figures["median"])
        assertEquals("2e-8", figures["sd"])
        assertNull(grade[ToolResult.LAYER], "no layer is made")
        assertEquals(listOf("采样点"), layerNames())

        val rock = output(run(AnalysisActions.FIELD_STATS, """{"layer": "采样点", "field": "描述"}"""))
        val rockFigures = rock.getValue(ToolResult.FIGURES).jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertEquals("0", rockFigures["numbers"], "\"<0.05\" is no number")
        assertEquals("3", rockFigures["not_numbers"])
        assertNull(rockFigures["mean"], "no mean of no numbers")
        assertEquals("2", rockFigures["distinct"])
        val common = rock.getValue(ToolResult.COMMON).jsonArray.map { it.jsonObject }
        assertEquals("砂岩", common[0].getValue("value").jsonPrimitive.content)
        assertEquals(2, common[0].getValue("count").jsonPrimitive.int)
        assertEquals(AnalysisActions.NO_FIELD, failure(run(AnalysisActions.FIELD_STATS, """{"layer": "采样点", "field": "深度"}""")))
    }

    @Test
    fun measuringPutsGeodesicLengthsAndEllipsoidAreasIntoNewFieldsAndKeepsTheRest() {
        run(Workspace.CREATE, """{"name": "量", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        // The layer has a field X already: the new one is numbered past it.
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "X", "type": "string"}""")
        run(Editing.START, """{"layer": "路线"}""")
        // Due north from 30° to 31° by a vertex off the grid's lines.
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.0, 30.0], [114.0, 30.123456789], [114.0, 31.0]]}, "properties": {"名称": "子午线"}}""")
        run(Editing.ADD, """{"layer": "路线", "properties": {"名称": "空"}}""")
        run(Editing.SAVE_ALL)
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [${metreSquare(0.0, 0.0, 100.0)}, ${metreSquare(10.0, 10.0, 10.0)}]}, "properties": {"名称": "有洞"}}""")
        run(Editing.SAVE_ALL)
        run(Editing.START, """{"layer": "采样点"}""")
        run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [114.987654321, -0.000001]}, "properties": {"点名": "P1", "X": "旧"}}""")
        run(Editing.SAVE_ALL)
        val before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            val lines = output(run(AnalysisActions.MEASURE, """{"layer": "路线"}"""))
            assertEquals(1, lines.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            assertEquals(ToolResult.EMPTY, lines.getValue(ToolResult.WHY).jsonPrimitive.content)
            val measured = features(lines.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(listOf("子午线", "空"), measured.map { value(it, "名称") }, "every feature is copied")
            // The meridian arc on WGS84, by Simpson's rule over M(φ) = a(1 − e²)/(1 − e² sin²φ)^1.5 with 1000 steps: 110860.9256 m.
            val length = value(measured[0], "长度_米")!!.toDouble()
            assertTrue(kotlin.math.abs(length - 110860.9256) < 0.01, "$length")
            assertNull(value(measured[1], "长度_米"), "no shape, no length")

            val area = features(output(run(AnalysisActions.MEASURE, """{"layer": "地块"}""")).getValue(ToolResult.LAYER).jsonPrimitive.content).single()
            // A 100 m square less a 10 m hole: 10000 − 100 m²; its edges 400 + 40 m.
            val square = value(area, "面积_平方米")!!.toDouble()
            assertTrue(kotlin.math.abs(square - 9900.0) < 1.0, "$square")
            val perimeter = value(area, "周长_米")!!.toDouble()
            assertTrue(kotlin.math.abs(perimeter - 440.0) < 0.05, "$perimeter")

            val point = features(output(run(AnalysisActions.MEASURE, """{"layer": "采样点"}""")).getValue(ToolResult.LAYER).jsonPrimitive.content).single()
            assertEquals("旧", value(point, "X"), "the layer's own X stays")
            assertEquals(114.987654321, value(point, "X2")!!.toDouble(), 1e-12)
            assertEquals(-0.000001, value(point, "Y")!!.toDouble(), 1e-15)
            assertTrue(features("路线").none { value(it, "长度_米") != null }, "the layer stays as it was")
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    // The point [east] and [north] metres from where metreSquare starts, as "lon, lat".
    private fun metrePoint(east: Double, north: Double): String {
        val corner = Regex("""\[\[([^,]+), ([^\]]+)\]""").find(metreSquare(east, north, 1.0))!!
        return "${corner.groupValues[1]}, ${corner.groupValues[2]}"
    }

    @Test
    fun summarizingCountsPointsInEveryAreaTheyLieInAndAddsTextNumbersOnly() {
        run(Workspace.CREATE, """{"name": "汇总", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "品位", "type": "string"}""")
        run(Workspace.LAYER_CREATE, """{"name": "图斑", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        val add = { east: Double, grade: String, rock: String ->
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [${metrePoint(east, 50.0)}]}, "properties": {"品位": "$grade", "描述": "$rock"}}""")
        }
        add(25.0, "1.5", "砂岩")
        add(75.0, "2.25", "砂岩")
        add(75.0, "<0.05", "页岩")
        add(125.0, "4", "砂岩")
        add(5000.0, "100", "灰岩")
        run(Editing.ADD, """{"layer": "采样点", "properties": {"品位": "9", "描述": "砂岩"}}""")
        run(Editing.SAVE_ALL)
        run(Editing.START, """{"layer": "图斑"}""")
        // Two 100 m squares overlapping by 50 m, and an area with no shape.
        run(Editing.ADD, """{"layer": "图斑", "geometry": {"type": "Polygon", "coordinates": [${metreSquare(0.0, 0.0, 100.0)}]}, "properties": {"名称": "甲"}}""")
        run(Editing.ADD, """{"layer": "图斑", "geometry": {"type": "Polygon", "coordinates": [${metreSquare(50.0, 0.0, 100.0)}]}, "properties": {"名称": "乙"}}""")
        run(Editing.ADD, """{"layer": "图斑", "properties": {"名称": "空"}}""")
        run(Editing.SAVE_ALL)
        val before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            val counted = output(run(AnalysisActions.SUMMARIZE, """{"layer": "采样点", "area": "图斑", "sum": "品位"}"""))
            assertEquals(1, counted.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            assertEquals(ToolResult.EMPTY, counted.getValue(ToolResult.WHY).jsonPrimitive.content)
            val areas = features(counted.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(listOf("甲", "乙", "空"), areas.map { value(it, "名称") })
            // By hand: 甲 holds the points at 25 and 75 m (two there), 乙 those at 75 (two) and 125; the one 5 km off is in neither.
            assertEquals(listOf("3", "3", null), areas.map { value(it, "个数") })
            // "<0.05" adds nothing: 1.5 + 2.25 and 2.25 + 4.
            assertEquals(3.75, value(areas[0], "合计_品位")!!.toDouble(), 1e-12)
            assertEquals(6.25, value(areas[1], "合计_品位")!!.toDouble(), 1e-12)
            // 3 points on 0.01 km².
            val density = value(areas[0], "每平方公里个数")!!.toDouble()
            assertTrue(kotlin.math.abs(density - 300.0) < 0.05, "$density")
            assertNull(value(areas[2], "每平方公里个数"))

            val classes = output(run(AnalysisActions.SUMMARIZE, """{"layer": "采样点", "how": "field", "group_by": "描述"}"""))
            assertNull(classes[ToolResult.LAYER])
            val common = classes.getValue(ToolResult.COMMON).jsonArray.map { it.jsonObject.getValue("value").jsonPrimitive.content to it.jsonObject.getValue("count").jsonPrimitive.int }
            assertEquals(listOf("砂岩" to 4, "页岩" to 1, "灰岩" to 1), common, "most first, ties in the order they come; the feature with no shape counts too")
            assertEquals(setOf("features", "empty", "distinct"), classes.getValue(ToolResult.FIGURES).jsonObject.keys)

            assertEquals(AnalysisActions.NOT_PICKED, failure(run(AnalysisActions.SUMMARIZE, """{"layer": "采样点", "how": "field"}""")))
            assertEquals(AnalysisActions.NOT_POINTS, failure(run(AnalysisActions.SUMMARIZE, """{"layer": "图斑", "area": "图斑"}""")))
            assertEquals(6, features("采样点").size, "the layers stay as they were")
            assertEquals(3, features("图斑").size)
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    /** Lines cut at their own corners, taken out as points and put into other CRSs, where they come back a hair off: one piece for each segment, none too short to see. */
    @Test
    fun linesCutAtTheirCornersFromAnotherCrsLeaveNoSlivers() {
        run(Workspace.CREATE, """{"name": "碎线", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "线"}""")
        val random = java.util.Random(5)
        val segments = (0 until 40).map { k ->
            val corners = 2 + k % 4
            // Apart from each other by some kilometres, so that no corner lies by another's line.
            var (x, y) = 116.1 + k % 8 * 0.05 to 39.9 + k / 8 * 0.05
            val places = (0 until corners).joinToString(",") { x += 0.001 + random.nextDouble() * 0.003; y += random.nextDouble() * 0.004 - 0.002; "[$x, $y]" }
            output(run(Editing.ADD, """{"layer": "线", "geometry": {"type": "LineString", "coordinates": [$places]}}"""))
            corners - 1
        }
        run(Editing.SAVE_ALL)
        fun made(action: String, params: String) = output(run(action, params)).getValue(ToolResult.LAYER).jsonPrimitive.content
        val corners = made(AnalysisActions.VERTICES, """{"layer": "线"}""")
        for (srs in listOf("EPSG:4548", "EPSG:2326", "EPSG:3857")) {
            val points = made(AnalysisActions.REPROJECT, """{"layer": "$corners", "srs": "$srs", "name": "点${srs.drop(5)}"}""")
            val pieces = features(made(AnalysisActions.SPLIT_LINES, """{"layer": "线", "how": "points", "points": "$points", "within": 1, "name": "段${srs.drop(5)}"}"""))
            assertEquals(segments.sum(), pieces.size, srs)
        }
    }

    /**
     * One place on two datums: the origin of Hong Kong's grid, and where its survey office puts it on WGS 84 (5.5 seconds
     * south and 8.8 east, good to a few metres). The tools measure both in metres of their own; 300 m apart when a shift is lost.
     */
    @Test
    fun layersOnTwoDatumsComeTogetherInMetres() {
        run(Workspace.CREATE, """{"name": "两个基准", "language": "zh"}""")
        val lon = 114 + 10 / 60.0 + (42.80 + 8.8) / 3600
        val lat = 22 + 18 / 60.0 + (43.68 - 5.5) / 3600
        for ((layer, srs, at) in listOf(Triple("香港格网", "EPSG:2326", "836694.05, 819069.80"), Triple("经纬度", "EPSG:4490", "$lon, $lat"))) {
            output(run(Workspace.LAYER_CREATE, """{"name": "$layer", "srs": "$srs"}"""))
            run(Editing.START, """{"layer": "$layer"}""")
            output(run(Editing.ADD, """{"layer": "$layer", "geometry": {"type": "Point", "coordinates": [$at]}}"""))
        }
        run(Editing.SAVE_ALL)
        for ((one, other) in listOf("香港格网" to "经纬度", "经纬度" to "香港格网")) {
            val made = output(run(AnalysisActions.NEAREST, """{"layer": "$one", "other": "$other"}""")).getValue(ToolResult.LAYER).jsonPrimitive.content
            val apart = features(made).single().getValue("properties").jsonObject.entries.first { it.key.startsWith("距离_米") || it.key.startsWith("distance_m") }.value.jsonPrimitive.content.toDouble()
            assertTrue(apart < 6, "$one: $apart m")
        }
    }

    @Test
    fun theNearestFeatureIsFoundToTheClosestPlaceOnALineAndFeaturesWithNoShapeStay() {
        run(Workspace.CREATE, """{"name": "最近", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "断层"}""")
        val line = { a: String, b: String, n: String -> run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[$a], [$b]]}, "properties": {"名称": "$n"}}""") }
        line(metrePoint(0.0, 0.0), metrePoint(100.0, 0.0), "F1")
        line(metrePoint(0.0, 30.0), metrePoint(100.0, 30.0), "F2")
        // About 400 km east: never the nearest, and its box spares measuring it.
        line("119.98765, 45.1234", "119.99, 45.13", "远")
        run(Editing.SAVE_ALL)
        run(Editing.START, """{"layer": "采样点"}""")
        val point = { east: Double, north: Double, n: String -> run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [${metrePoint(east, north)}]}, "properties": {"点名": "$n"}}""") }
        point(50.0, 10.0, "P1")
        point(50.0, 21.0, "P2")
        point(-30.0, 0.0, "P3")
        run(Editing.ADD, """{"layer": "采样点", "properties": {"点名": "空"}}""")
        run(Editing.SAVE_ALL)
        val before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            val made = output(run(AnalysisActions.NEAREST, """{"layer": "采样点", "other": "断层"}"""))
            assertEquals(1, made.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            assertEquals(ToolResult.EMPTY, made.getValue(ToolResult.WHY).jsonPrimitive.content)
            val found = features(made.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(listOf("P1", "P2", "P3", "空"), found.map { value(it, "点名") })
            // By hand: P1 is 10 m above F1, P2 9 m below F2, P3 30 m west of F1's end.
            assertEquals(listOf("F1", "F2", "F1", null), found.map { value(it, "断层_名称") })
            val metres = found.map { value(it, "距离_米")?.toDouble() }
            for ((got, want) in metres.take(3).zip(listOf(10.0, 9.0, 30.0))) assertTrue(kotlin.math.abs(got!! - want) < 0.01, "$metres")
            assertNull(metres[3])
            assertEquals(AnalysisActions.SAME_LAYER, failure(run(AnalysisActions.NEAREST, """{"layer": "采样点", "other": "采样点"}""")))
            assertEquals(4, features("采样点").size)
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun clusteringNumbersEachGroupAndLeavesTheLoneOnesAndThoseWithNoShapeEmpty() {
        run(Workspace.CREATE, """{"name": "聚类", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        val point = { east: Double, north: Double, n: String -> run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [${metrePoint(east, north)}]}, "properties": {"点名": "$n"}}""") }
        point(0.0, 0.0, "A1")
        point(5.0, 0.0, "A2")
        point(10.0, 0.0, "A3")
        point(0.0, 5.0, "A4")
        point(1000.0, 1000.0, "孤")
        point(500.0, 0.0, "B1")
        point(503.0, 0.0, "B2")
        point(506.0, 0.0, "B3")
        run(Editing.ADD, """{"layer": "采样点", "properties": {"点名": "空"}}""")
        run(Editing.SAVE_ALL)
        val before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            val made = output(run(AnalysisActions.CLUSTER, """{"layer": "采样点", "metres": 6, "least": 3}"""))
            assertEquals("2", made.getValue(ToolResult.FIGURES).jsonObject.getValue("clusters").jsonPrimitive.content)
            assertEquals(1, made.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            val got = features(made.getValue(ToolResult.LAYER).jsonPrimitive.content)
            // By hand, 6 m and 3 points: A1 (A2, A4 at 5 m) and A2 (A1, A3) are cores, A3 and A4 (7.1 m from A2) border points;
            // B2 has B1 and B3 at 3 m; 孤 is alone.
            assertEquals(listOf("1", "1", "1", "1", null, "2", "2", "2", null), got.map { value(it, "聚类号") })
            assertEquals(listOf("A1", "A2", "A3", "A4", "孤", "B1", "B2", "B3", "空"), got.map { value(it, "点名") })
            assertEquals(AnalysisActions.OUT_OF_RANGE, failure(run(AnalysisActions.CLUSTER, """{"layer": "采样点", "metres": 0}""")))
            assertEquals(9, features("采样点").size)
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun theEllipseSpreadsOneStandardDeviationEachWayAndGroupsTooFewOrOnOneLineAreCounted() {
        run(Workspace.CREATE, """{"name": "椭圆", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        val point = { east: Double, north: Double, rock: String? ->
            val value = rock?.let { "\"$it\"" } ?: "null"
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [${metrePoint(east, north)}]}, "properties": {"描述": $value}}""")
        }
        // A cross, long east to west: by hand x² averages (900 + 900) / 4 = 450 and y² (100 + 100) / 4 = 50,
        // so the half-axes are √450 = 21.21 m and √50 = 7.07 m and the long one points east (90°).
        point(-30.0, 0.0, "砂岩")
        point(30.0, 0.0, "砂岩")
        point(0.0, -10.0, "砂岩")
        point(0.0, 10.0, "砂岩")
        // Two, and one with no value: too few for an ellipse.
        point(500.0, 0.0, "泥岩")
        point(510.0, 10.0, "泥岩")
        point(800.0, 300.0, null)
        run(Editing.ADD, """{"layer": "采样点", "properties": {"描述": "空"}}""")
        run(Editing.SAVE_ALL)
        val before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            val made = output(run(AnalysisActions.ELLIPSE, """{"layer": "采样点", "group_by": "描述"}"""))
            assertEquals(4, made.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            assertEquals(ToolResult.FLAT, made.getValue(ToolResult.WHY).jsonPrimitive.content)
            val got = features(made.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(1, got.size)
            assertEquals("砂岩", value(got[0], "描述"))
            assertEquals("4", value(got[0], "点数"))
            assertEquals(21.213, value(got[0], "长半轴_米")!!.toDouble(), 0.05)
            assertEquals(7.071, value(got[0], "短半轴_米")!!.toDouble(), 0.05)
            assertEquals(90.0, value(got[0], "长轴方向_度")!!.toDouble(), 0.5)
            val centres = features("采样点_标准差椭圆_中心")
            assertEquals(listOf("砂岩"), centres.map { value(it, "描述") })
            assertEquals(8, features("采样点").size)
            // All on one line (one meridian) with no group: refused.
            run(Workspace.LAYER_CREATE, """{"name": "一条线", "language": "zh"}""")
            run(Editing.START, """{"layer": "一条线"}""")
            for (k in 0..3) run(Editing.ADD, """{"layer": "一条线", "geometry": {"type": "Point", "coordinates": [${metrePoint(0.0, k * 7.3)}]}}""")
            run(Editing.SAVE_ALL)
            assertEquals(AnalysisActions.FLAT, failure(run(AnalysisActions.ELLIPSE, """{"layer": "一条线"}""")))
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun aLineAlongTheEdgeTwoAreasShareCountsInBothAndAFewMillimetresKeepTheirDigits() {
        run(Workspace.CREATE, """{"name": "线长", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "图斑", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "断层"}""")
        val line = { a: String, b: String, n: String -> run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[$a], [$b]]}, "properties": {"名称": "$n"}}""") }
        // Up the edge the west and east squares share, 140 m of which 100 lie on it.
        line(metrePoint(100.0, -20.0), metrePoint(100.0, 120.0), "边上")
        // East from outside the west square, off the grid: 60.1 m of it inside.
        line(metrePoint(-13.7, 20.3), metrePoint(60.1, 20.3), "斜穿")
        // Three tenths of a millimetre inside the small square.
        line(metrePoint(503.0, 5.0), metrePoint(503.0, 5.0003), "极短")
        run(Editing.ADD, """{"layer": "断层", "properties": {"名称": "空"}}""")
        run(Editing.START, """{"layer": "图斑"}""")
        val area = { ring: String, n: String -> run(Editing.ADD, """{"layer": "图斑", "geometry": {"type": "Polygon", "coordinates": [$ring]}, "properties": {"名称": "$n"}}""") }
        area(metreSquare(0.0, 0.0, 100.0), "西")
        area(metreSquare(100.0, 0.0, 100.0), "东")
        area(metreSquare(500.0, 0.0, 10.0), "小")
        run(Editing.ADD, """{"layer": "图斑", "properties": {"名称": "无形"}}""")
        run(Editing.SAVE_ALL)
        val before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            val made = output(run(AnalysisActions.LINE_LENGTH, """{"layer": "断层", "area": "图斑"}"""))
            assertEquals(1, made.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            assertEquals(ToolResult.EMPTY, made.getValue(ToolResult.WHY).jsonPrimitive.content)
            val got = features(made.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(listOf("西", "东", "小", "无形"), got.map { value(it, "名称") })
            // By hand: 100 m on the shared edge in both, and 60.1 m more in the west.
            assertEquals(160.1, value(got[0], "线长_米")!!.toDouble(), 0.01)
            assertEquals(100.0, value(got[1], "线长_米")!!.toDouble(), 0.01)
            assertEquals(0.0003, value(got[2], "线长_米")!!.toDouble(), 0.000001)
            assertEquals(null, value(got[3], "线长_米"))
            assertEquals(4, features("断层").size)
            assertEquals(AnalysisActions.SAME_LAYER, failure(run(AnalysisActions.LINE_LENGTH, """{"layer": "图斑", "area": "图斑"}""")))
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun pointsGoAlongLinesFromTheStartToTheEndAndAChainageIsPutOnlyOnLinesLongEnough() {
        run(Workspace.CREATE, """{"name": "沿线", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "剖面线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "剖面线"}""")
        // 1000 m east, a repeated corner, then 70 m north: 1070 m; and a second line of 50 m.
        run(Editing.ADD, """{"layer": "剖面线", "geometry": {"type": "LineString", "coordinates": [[${metrePoint(0.0, 0.0)}], [${metrePoint(1000.0, 0.0)}], [${metrePoint(1000.0, 0.0)}], [${metrePoint(1000.0, 70.0)}]]}, "properties": {"名称": "长"}}""")
        run(Editing.ADD, """{"layer": "剖面线", "geometry": {"type": "LineString", "coordinates": [[${metrePoint(0.0, 100.0)}], [${metrePoint(50.0, 100.0)}]]}, "properties": {"名称": "短"}}""")
        run(Editing.ADD, """{"layer": "剖面线", "properties": {"名称": "空"}}""")
        run(Editing.SAVE_ALL)
        val xy = { f: JsonObject -> f.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double } }
        val expected = { east: Double, north: Double -> metrePoint(east, north).split(", ").map { it.toDouble() } }
        val before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            val along = output(run(AnalysisActions.POINTS_ALONG, """{"layer": "剖面线", "metres": 300}"""))
            assertEquals(1, along.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            val points = features(along.getValue(ToolResult.LAYER).jsonPrimitive.content)
            // By hand: 0, 300, 600, 900 and the end at 1070 on the long one; 0 and the end at 50 on the short one.
            assertEquals(listOf("长", "长", "长", "长", "长", "短", "短"), points.map { value(it, "名称") })
            val chainages = points.map { value(it, "里程_米")!!.toDouble() }
            listOf(0.0, 300.0, 600.0, 900.0, 1070.0, 0.0, 50.0).zip(chainages).forEach { (want, got) -> assertEquals(want, got, 0.1) }
            xy(points[2]).zip(expected(600.0, 0.0)).forEach { (got, want) -> assertEquals(want, got, 1e-6) }
            xy(points[4]).zip(expected(1000.0, 70.0)).forEach { (got, want) -> assertEquals(want, got, 1e-9) }

            val at = output(run(AnalysisActions.CHAINAGE, """{"layer": "剖面线", "metres": 250}"""))
            assertEquals(2, at.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            assertEquals(ToolResult.SHORT, at.getValue(ToolResult.WHY).jsonPrimitive.content)
            val placed = features(at.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(listOf("长"), placed.map { value(it, "名称") })
            xy(placed[0]).zip(expected(250.0, 0.0)).forEach { (got, want) -> assertEquals(want, got, 1e-6) }
            assertEquals(AnalysisActions.TOO_SHORT, failure(run(AnalysisActions.CHAINAGE, """{"layer": "剖面线", "metres": 5000}""")))
            assertEquals(3, features("剖面线").size)
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun pointsGoOntoTheNearestLineAndLinesMeetWhereTheyCrossOrTouch() {
        run(Workspace.CREATE, """{"name": "投点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "剖面线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        val line = { layer: String, a: String, b: String, n: String -> run(Editing.ADD, """{"layer": "$layer", "geometry": {"type": "LineString", "coordinates": [[$a], [$b]]}, "properties": {"名称": "$n"}}""") }
        run(Editing.START, """{"layer": "剖面线"}""")
        line("剖面线", metrePoint(0.0, 0.0), metrePoint(1000.0, 0.0), "甲")
        line("剖面线", metrePoint(0.0, 500.0), metrePoint(1000.0, 500.0), "乙")
        run(Editing.START, """{"layer": "断层"}""")
        // Two that cross at (50, 50), each touching 甲 at an end; one far from everything.
        line("断层", metrePoint(0.0, 0.0), metrePoint(100.0, 100.0), "F1")
        line("断层", metrePoint(0.0, 100.0), metrePoint(100.0, 0.0), "F2")
        line("断层", metrePoint(3000.0, 3000.0), metrePoint(3010.0, 3020.0), "远")
        run(Editing.ADD, """{"layer": "断层", "properties": {"名称": "空"}}""")
        run(Editing.START, """{"layer": "采样点"}""")
        val point = { east: Double, north: Double, n: String -> run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [${metrePoint(east, north)}]}, "properties": {"点名": "$n"}}""") }
        point(400.0, -30.0, "P1")
        point(300.0, 480.0, "P2")
        point(-100.0, 0.0, "P3")
        run(Editing.ADD, """{"layer": "采样点", "properties": {"点名": "空"}}""")
        run(Editing.SAVE_ALL)
        val xy = { f: JsonObject -> f.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double } }
        val expected = { east: Double, north: Double -> metrePoint(east, north).split(", ").map { it.toDouble() } }
        val before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            val snapped = output(run(AnalysisActions.SNAP, """{"layer": "采样点", "other": "剖面线"}"""))
            assertEquals(1, snapped.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            val on = features(snapped.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(listOf("P1", "P2", "P3"), on.map { value(it, "点名") })
            assertEquals(listOf("甲", "乙", "甲"), on.map { value(it, "剖面线_名称") })
            // By hand: P1 400 m along 甲, 30 m off; P2 300 m along 乙, 20 m off; P3 before 甲's start, 100 m from it.
            listOf(400.0, 300.0, 0.0).zip(on.map { value(it, "里程_米")!!.toDouble() }).forEach { (want, got) -> assertEquals(want, got, 0.05) }
            listOf(30.0, 20.0, 100.0).zip(on.map { value(it, "离线_米")!!.toDouble() }).forEach { (want, got) -> assertEquals(want, got, 0.05) }
            xy(on[0]).zip(expected(400.0, 0.0)).forEach { (got, want) -> assertEquals(want, got, 1e-6) }
            xy(on[2]).zip(expected(0.0, 0.0)).forEach { (got, want) -> assertEquals(want, got, 1e-12) }

            val among = output(run(AnalysisActions.CROSSINGS, """{"layer": "断层"}"""))
            assertEquals(1, among.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            val crossed = features(among.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(listOf("F1" to "F2"), crossed.map { value(it, "名称") to value(it, "断层_名称") })
            xy(crossed[0]).zip(expected(50.0, 50.0)).forEach { (got, want) -> assertEquals(want, got, 1e-9) }

            val withOther = features(output(run(AnalysisActions.CROSSINGS, """{"layer": "断层", "other": "剖面线", "name": "交点"}""")).getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(listOf("F1" to "甲", "F2" to "甲"), withOther.map { value(it, "名称") to value(it, "剖面线_名称") })
            xy(withOther[0]).zip(expected(0.0, 0.0)).forEach { (got, want) -> assertEquals(want, got, 0.0) }
            xy(withOther[1]).zip(expected(100.0, 0.0)).forEach { (got, want) -> assertEquals(want, got, 0.0) }
            // 甲 and 乙 run side by side and never meet.
            assertEquals(AnalysisActions.NOT_MEETING, failure(run(AnalysisActions.CROSSINGS, """{"layer": "剖面线"}""")))
            assertEquals(4, features("断层").size)
            assertEquals(4, features("采样点").size)
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun pointsArePushedByABearingAndDistanceFromFieldsOrGivenAndTextThatIsNoNumberIsCounted() {
        run(Workspace.CREATE, """{"name": "推点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "测站", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "测站", "name": "方位", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "测站", "name": "距", "type": "string"}""")
        run(Editing.START, """{"layer": "测站"}""")
        val station = { east: Double, n: String, bearing: String, distance: String ->
            run(Editing.ADD, """{"layer": "测站", "geometry": {"type": "Point", "coordinates": [${metrePoint(east, 0.0)}]}, "properties": {"点名": "$n", "方位": "$bearing", "距": "$distance"}}""")
        }
        station(0.0, "S1", "90", "100")
        station(300.0, "S2", "12D", "100")
        station(600.0, "S3", "0", "<0.05")
        run(Editing.ADD, """{"layer": "测站", "properties": {"点名": "空"}}""")
        run(Editing.SAVE_ALL)
        val expected = { east: Double, north: Double -> metrePoint(east, north).split(", ").map { it.toDouble() } }
        val before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            val fromFields = output(run(AnalysisActions.PUSH, """{"layer": "测站", "bearing_field": "方位", "distance_field": "距"}"""))
            // "12D" and "<0.05" are no numbers; one has no shape.
            assertEquals(3, fromFields.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            assertEquals(ToolResult.NO_VALUE, fromFields.getValue(ToolResult.WHY).jsonPrimitive.content)
            val pushed = features(fromFields.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(listOf("S1"), pushed.map { value(it, "点名") })
            assertEquals(90.0, value(pushed[0], "方位_度")!!.toDouble())
            // 100 m due east: by the local scale of the ellipsoid, 100 m east of S1 (the way curves south by under a millimetre).
            val at = pushed[0].getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
            at.zip(expected(100.0, 0.0)).forEach { (got, want) -> assertEquals(want, got, 1e-7) }

            val sights = output(run(AnalysisActions.PUSH, """{"layer": "测站", "bearing": 0, "distance": 50, "as_line": true, "name": "视线"}"""))
            assertEquals(1, sights.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            val lines = features("视线")
            assertEquals(listOf("S1", "S2", "S3"), lines.map { value(it, "点名") })
            val ends = lines.map { it.getValue("geometry").jsonObject.getValue("coordinates").jsonArray }
            ends[1].first().jsonArray.map { it.jsonPrimitive.double }.zip(expected(300.0, 0.0)).forEach { (got, want) -> assertEquals(want, got, 1e-12) }
            ends[1].last().jsonArray.map { it.jsonPrimitive.double }.zip(expected(300.0, 50.0)).forEach { (got, want) -> assertEquals(want, got, 1e-7) }
            assertEquals(AnalysisActions.NOT_GIVEN, failure(run(AnalysisActions.PUSH, """{"layer": "测站", "distance": 50}""")))
            // Said outright which of the two counts, the other is as if it were not given.
            val both = """"bearing": 0, "bearing_field": "方位", "distance": 50, "distance_field": "距""""
            val byField = output(run(AnalysisActions.PUSH, """{"layer": "测站", $both, "bearing_by": "field", "distance_by": "field"}"""))
            assertEquals(pushed.map { it["geometry"] }, features(byField.getValue(ToolResult.LAYER).jsonPrimitive.content).map { it["geometry"] })
            val byValue = output(run(AnalysisActions.PUSH, """{"layer": "测站", $both, "bearing_by": "value", "distance_by": "value", "as_line": true}"""))
            assertEquals(lines.map { it["geometry"] }, features(byValue.getValue(ToolResult.LAYER).jsonPrimitive.content).map { it["geometry"] })
            assertEquals(AnalysisActions.NOT_GIVEN, failure(run(AnalysisActions.PUSH, """{"layer": "测站", "bearing": 0, "bearing_by": "field", "distance": 50}""")))
            assertEquals(4, features("测站").size)
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun rasterValuesAreWeighedFromTheFourPixelsRoundEachPointAndPointsOffTheRasterOrOnNoDataKeepAnEmptyValue() {
        // Stored 10 a column and 100 a row down (the last column 45, not 40), scale 0.1 and offset 100 in GDAL's side file,
        // and no data in the bottom left pixel. Every expected value is worked out by hand from the pixel middles: a place
        // at column c, line l (from the top left) is weighed between the pixels whose middles are at c - 0.5 and l - 0.5.
        val dem = File(outside, "取值.asc")
        val rows = (0..4).joinToString("") { r -> (0..4).joinToString(" ") { c -> if (c == 0 && r == 4) "-9999" else if (c == 4) "${45 + 100 * r}" else "${10 * c + 100 * r}" } + "\n" }
        dem.writeText("ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n$rows")
        File(outside, "取值.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        File(outside, "取值.asc.aux.xml").writeText("<PAMDataset><PAMRasterBand band=\"1\"><Offset>100</Offset><Scale>0.1</Scale></PAMRasterBand></PAMDataset>")
        val locale = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            run(Workspace.CREATE, """{"name": "取值", "language": "zh"}""")
            run(RasterActions.ADD, """{"path": ${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(dem.path))}}""")
            run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
            run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "高程", "type": "string"}""")
            run(Editing.START, """{"layer": "采样点"}""")
            for ((name, xy) in listOf(
                // Column 1.75, line 1.3: between stored 10, 20, 110 and 120 at 0.25 across and 0.8 down, 92.5, so 109.25 m
                // (the pixel it lies in alone would say 111).
                "甲" to "116.00175, 40.0037",
                // Column 3.9, line 2.5: on the middle row between 230 and 245 at 0.4, 236, so 123.6 m.
                "乙" to "116.0039, 40.0025",
                // Column 1.2, line 4.6: the pixel to its left has no data, so its own pixel's 410 as it is, 141 m.
                "丙" to "116.0012, 40.0004",
                // In the pixel with no data, and far off the raster: kept with no value.
                "丁" to "116.0005, 40.0005",
                "远" to "-73.9, 40.7",
                // Column 4.9, line 0.2: within half a pixel of the top right corner, level with that pixel's 45, so 104.5 m.
                "角" to "116.0049, 40.0048",
            )) {
                run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"点名": "$name"}}""")
            }
            run(Editing.ADD, """{"layer": "采样点", "properties": {"点名": "无形"}}""")
            run(Editing.SAVE_ALL)
            run(Workspace.LAYER_CREATE, """{"name": "测线", "language": "zh", "template": "field-line"}""")
            assertEquals(AnalysisActions.NOT_POINTS, failure(run(AnalysisActions.SAMPLE, """{"layer": "测线", "raster": "取值"}""")))

            val about = output(run(AnalysisActions.SAMPLE, """{"layer": "采样点", "raster": "取值", "field": "高程"}"""))
            assertEquals("采样点_栅格取值到点", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(3, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "off the raster, no data, no shape")
            assertEquals(ToolResult.OFF_RASTER, about.getValue(ToolResult.WHY).jsonPrimitive.content)
            val made = features("采样点_栅格取值到点").associateBy { value(it, "点名") }
            assertEquals(setOf("甲", "乙", "丙", "丁", "远", "角"), made.keys, "the one with no shape left out")
            val expected = mapOf("甲" to 109.25, "乙" to 123.6, "丙" to 141.0, "角" to 104.5)
            for ((name, height) in expected) assertEquals(height, value(made.getValue(name), "高程2")!!.toDouble(), 1e-6, name)
            assertNull(value(made.getValue("丁"), "高程2"))
            assertNull(value(made.getValue("远"), "高程2"))
            assertNull(value(made.getValue("甲"), "高程"), "the layer's own field stays its own")
            assertEquals(7, features("采样点").size, "the layer stays as it is")
            assertTrue(dem.exists(), "the raster's file is only read")
        } finally {
            java.util.Locale.setDefault(locale)
        }
    }

    @Test
    fun slopeAndAspectComeFromTheEightPixelsRoundAPointMeasuredOnTheEllipsoid() {
        // A plane rising 10 m a column east and 5 m a row down (south), 0.001° pixels at 40° N, with a spike of 9999 in the
        // middle pixel (Horn's method leaves it out) and no data in the top right one. The expected slope and aspect come
        // from the plane, the pixel sizes on the ground from the ellipsoid's radii at the middle row's latitude:
        // east N cos φ Δλ and north M Δφ, worked out here, not by the code under test.
        val dem = File(outside, "坡度.asc")
        val rows = (0..4).joinToString("") { r ->
            (0..4).joinToString(" ") { c -> when { c == 2 && r == 2 -> "9999"; c == 4 && r == 0 -> "-9999"; else -> "${10 * c + 5 * r}" } } + "\n"
        }
        dem.writeText("ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n$rows")
        File(outside, "坡度.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        val a = 6378137.0
        val e2 = 0.0066943799901413165
        val phi = Math.toRadians(40.0025)
        val w = 1 - e2 * Math.sin(phi) * Math.sin(phi)
        val dx = a / Math.sqrt(w) * Math.cos(phi) * Math.toRadians(0.001)
        val dy = a * (1 - e2) / (w * Math.sqrt(w)) * Math.toRadians(0.001)
        val east = 10 / dx
        val north = -5 / dy
        val slope = Math.toDegrees(Math.atan(Math.hypot(east, north)))
        val aspect = (Math.toDegrees(Math.atan2(-east, -north)) + 360) % 360
        val locale = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            run(Workspace.CREATE, """{"name": "坡度", "language": "zh"}""")
            run(RasterActions.ADD, """{"path": ${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(dem.path))}}""")
            run(Workspace.LAYER_CREATE, """{"name": "测点", "language": "zh"}""")
            run(Editing.START, """{"layer": "测点"}""")
            for ((name, xy) in listOf(
                "中" to "116.0021, 40.0023", // the middle pixel, on the spike
                "缺" to "116.0035, 40.0035", // next to the pixel with no data
                "边" to "116.0003, 40.0025", // an edge pixel
                "远" to "100.0, 25.0", // far off the raster
            )) {
                run(Editing.ADD, """{"layer": "测点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"点名": "$name"}}""")
            }
            run(Editing.SAVE_ALL)
            val about = output(run(AnalysisActions.SLOPE, """{"layer": "测点", "raster": "坡度"}"""))
            assertEquals("测点_坡度坡向", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(3, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            assertEquals(ToolResult.OFF_RASTER, about.getValue(ToolResult.WHY).jsonPrimitive.content)
            val made = features("测点_坡度坡向").associateBy { value(it, "点名") }
            assertEquals(slope, value(made.getValue("中"), "坡度_度")!!.toDouble(), 1e-4, "slope")
            assertEquals(aspect, value(made.getValue("中"), "坡向_度")!!.toDouble(), 1e-4, "aspect")
            for (name in listOf("缺", "边", "远")) {
                assertNull(value(made.getValue(name), "坡度_度"), name)
                assertNull(value(made.getValue(name), "坡向_度"), name)
            }
            assertEquals(4, features("测点").size)
        } finally {
            java.util.Locale.setDefault(locale)
        }
    }

    /**
     * One plane of the ground, rising 0.2 m a metre east and falling 0.05 a metre north, as three rasters on UTM zone 50:
     * north up, with the south on top, and turned about 17°. All give one slope and one aspect; the aspect is from true
     * north, which at 116° E 39.75° N lies off the grid's north by (116 − 117)° × sin 39.75° = −0.639°.
     */
    @Test
    fun theAspectIsFromTrueNorthHoweverTheRasterIsLaid() {
        run(Workspace.CREATE, """{"name": "坡向", "language": "zh"}""")
        val (e0, n0) = 414_300.0 to 4_400_300.0
        val layouts = mapOf("正" to listOf(414_000.0, 30.0, 0.0, 4_400_600.0, 0.0, -30.0), "倒" to listOf(414_000.0, 30.0, 0.0, 4_400_000.0, 0.0, 30.0), "转" to listOf(414_000.0, 24.0, 7.5, 4_400_450.0, 7.5, -24.0))
        run(Workspace.LAYER_CREATE, """{"name": "测点", "srs": "EPSG:32650"}""")
        run(Editing.START, """{"layer": "测点"}""")
        output(run(Editing.ADD, """{"layer": "测点", "geometry": {"type": "Point", "coordinates": [$e0, $n0]}}"""))
        run(Editing.SAVE_ALL)
        val (lon, lat) = Crs.transform("EPSG:32650", "EPSG:4490", doubleArrayOf(e0, n0)).toList()
        // Grid north lies this far clockwise of true north.
        val off = Math.toDegrees(Math.atan(Math.tan(Math.toRadians(lon - 117)) * Math.sin(Math.toRadians(lat))))
        val aspect = (Math.toDegrees(Math.atan2(-0.2, 0.05)) + off + 360) % 360
        for ((name, t) in layouts) {
            val dem = TestRasters.make(File(outside, "$name.tif"), "Float32", 20, 20, t.joinToString(", ")) { c, l ->
                val e = t[0] + (c + 0.5) * t[1] + (l + 0.5) * t[2]
                val n = t[3] + (c + 0.5) * t[4] + (l + 0.5) * t[5]
                100 + 0.2 * (e - e0) - 0.05 * (n - n0)
            }
            output(run(RasterActions.ADD, """{"path": ${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(dem.path))}}"""))
            val made = features(output(run(AnalysisActions.SLOPE, """{"layer": "测点", "raster": "$name"}""")).getValue(ToolResult.LAYER).jsonPrimitive.content).single()
            val got = made.getValue("properties").jsonObject.entries.first { it.key.startsWith("坡向") || it.key.startsWith("aspect") }.value.jsonPrimitive.content.toDouble()
            // The grid's scale changes the slope by a few parts in ten thousand, not the way it faces.
            assertEquals(aspect, got, 0.01, name)
            val slope = made.getValue("properties").jsonObject.entries.first { it.key.startsWith("坡度") || it.key.startsWith("slope") }.value.jsonPrimitive.content.toDouble()
            assertEquals(Math.toDegrees(Math.atan(Math.hypot(0.2, 0.05))), slope, 0.01, name)
        }
    }

    @Test
    fun aProfileReadsTheRasterAlongEachLineWithItsChainageAndPointsOffTheRasterKeepNoValue() {
        // Stored 10 a column and 100 a row down, so along the middle row (line 2.5, 200 there) the height rises 10 m a
        // pixel. A line from the first pixel's middle to the last one's, 0.004° across: the value at chainage d of the
        // line's whole length L lies at column 0.5 + 4 d / L, so 200 + 40 d / L (worked out from the plane, not the code).
        val dem = File(outside, "剖面.asc")
        val rows = (0..4).joinToString("") { r -> (0..4).joinToString(" ") { c -> "${10 * c + 100 * r}" } + "\n" }
        dem.writeText("ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n$rows")
        File(outside, "剖面.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        val locale = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            run(Workspace.CREATE, """{"name": "剖面", "language": "zh"}""")
            run(RasterActions.ADD, """{"path": ${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(dem.path))}}""")
            run(Workspace.LAYER_CREATE, """{"name": "剖面线", "language": "zh", "template": "field-line"}""")
            run(Editing.START, """{"layer": "剖面线"}""")
            run(Editing.ADD, """{"layer": "剖面线", "geometry": {"type": "LineString", "coordinates": [[116.0005, 40.0025], [116.0045, 40.0025]]}, "properties": {"名称": "甲"}}""")
            // Running from inside the raster to well off it to the east.
            run(Editing.ADD, """{"layer": "剖面线", "geometry": {"type": "LineString", "coordinates": [[116.0040, 40.0025], [116.0100, 40.0025]]}, "properties": {"名称": "乙"}}""")
            run(Editing.ADD, """{"layer": "剖面线", "properties": {"名称": "无形"}}""")
            run(Editing.SAVE_ALL)
            assertEquals(AnalysisActions.OUT_OF_RANGE, failure(run(AnalysisActions.PROFILE, """{"layer": "剖面线", "raster": "剖面", "metres": 0}""")))
            val about = output(run(AnalysisActions.PROFILE, """{"layer": "剖面线", "raster": "剖面", "metres": 100, "field": "高程"}"""))
            assertEquals("剖面线_高程剖面", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
            val made = features("剖面线_高程剖面")
            val first = made.filter { value(it, "名称") == "甲" }.sortedBy { value(it, "里程_米")!!.toDouble() }
            val length = value(first.last(), "里程_米")!!.toDouble()
            assertEquals(listOf(0.0, 100.0, 200.0, 300.0), first.dropLast(1).map { value(it, "里程_米")!!.toDouble() })
            assertTrue(length in 300.0..400.0, "about 341 m: $length")
            for (f in first) {
                val d = value(f, "里程_米")!!.toDouble()
                assertEquals(200 + 40 * d / length, value(f, "高程")!!.toDouble(), 1e-6, "at $d")
            }
            // The second line's points east of 116.005 are off the raster: kept, no value, counted, with the line with no shape.
            val second = made.filter { value(it, "名称") == "乙" }
            val off = second.count { positions(it).single().first >= 116.005 }
            assertTrue(off >= 4, "$off")
            assertTrue(second.filter { positions(it).single().first >= 116.005 }.all { value(it, "高程") == null })
            assertTrue(second.filter { positions(it).single().first < 116.0049 }.all { value(it, "高程") != null })
            assertEquals(off + 1, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            assertEquals(ToolResult.OFF_RASTER, about.getValue(ToolResult.WHY).jsonPrimitive.content)
            assertEquals(3, features("剖面线").size)
        } finally {
            java.util.Locale.setDefault(locale)
        }
    }

    @Test
    fun heightsInAreasCountThePixelMiddlesWithinEachLeavingOutHolesAndPixelsWithNoData() {
        // Stored 10 a column and 100 a row down, no data at column 3, line 3. The middle of pixel c, l is at
        // 116 + 0.001 (c + 0.5), 40.005 - 0.001 (l + 0.5); each area below is drawn round the middles it should hold, and
        // the figures expected are worked out from those pixels by hand.
        val dem = File(outside, "图斑高程.asc")
        val rows = (0..4).joinToString("") { r -> (0..4).joinToString(" ") { c -> if (c == 3 && r == 3) "-9999" else "${10 * c + 100 * r}" } + "\n" }
        dem.writeText("ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n$rows")
        File(outside, "图斑高程.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        val locale = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            run(Workspace.CREATE, """{"name": "图斑高程", "language": "zh"}""")
            run(RasterActions.ADD, """{"path": ${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(dem.path))}}""")
            run(Workspace.LAYER_CREATE, """{"name": "图斑", "language": "zh", "template": "field-polygon"}""")
            run(Editing.START, """{"layer": "图斑"}""")
            val holed = """{"type": "Polygon", "coordinates": [[[116.0012, 40.0022], [116.0028, 40.0022], [116.0028, 40.0038], [116.0012, 40.0038], [116.0012, 40.0022]],
                [[116.0013, 40.0033], [116.0017, 40.0033], [116.0017, 40.0037], [116.0013, 40.0037], [116.0013, 40.0033]]]}"""
            for ((name, geometry) in listOf(
                "四格" to square(116.0012, 40.0022, 116.0028, 40.0038), // columns 1, 2 and lines 1, 2: 110, 120, 210, 220
                "带洞" to holed, // the same less column 1, line 1: 120, 210, 220
                "缺一格" to square(116.0032, 40.0002, 116.0049, 40.0018), // columns 3, 4 and lines 3, 4 less no data: 340, 430, 440
                "太小" to square(116.0021, 40.0031, 116.0024, 40.0034), // between middles
                "远处" to square(117.0, 41.0, 117.001, 41.001),
            )) {
                run(Editing.ADD, """{"layer": "图斑", "geometry": $geometry, "properties": {"名称": "$name"}}""")
            }
            run(Editing.ADD, """{"layer": "图斑", "properties": {"名称": "无形"}}""")
            run(Editing.SAVE_ALL)
            val about = output(run(AnalysisActions.ZONAL, """{"layer": "图斑", "raster": "图斑高程"}"""))
            assertEquals("图斑_按面统计高程", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(3, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "too small, far off and no shape")
            assertEquals(ToolResult.OFF_RASTER, about.getValue(ToolResult.WHY).jsonPrimitive.content)
            val made = features("图斑_按面统计高程").associateBy { value(it, "名称") }
            fun figures(name: String) = listOf("像元数", "最小值", "最大值", "高差", "平均值").map { value(made.getValue(name), it)?.toDouble() }
            assertEquals(listOf(4.0, 110.0, 220.0, 110.0, 165.0), figures("四格"))
            val h = figures("带洞")
            assertEquals(listOf(3.0, 120.0, 220.0, 100.0), h.take(4))
            assertEquals(550.0 / 3, h[4]!!, 1e-9)
            val n = figures("缺一格")
            assertEquals(listOf(3.0, 340.0, 440.0, 100.0), n.take(4))
            assertEquals(1210.0 / 3, n[4]!!, 1e-9)
            assertEquals(listOf(0.0, null, null, null, null), figures("太小"))
            assertEquals(listOf(0.0, null, null, null, null), figures("远处"))
            assertEquals(setOf("四格", "带洞", "缺一格", "太小", "远处"), made.keys)
        } finally {
            java.util.Locale.setDefault(locale)
        }
    }

    @Test
    fun aLineAlongAContourOfASteepSlopeDoesNotClimbAndOneStraightUpItClimbsTheSlope() {
        // A plane rising 30% towards 30° north of east, in UTM 50N with 30 m pixels, 150 by 150: the height of a pixel is the
        // plane at its middle. Read pixel by pixel (the pixel each place lies in), a 3 km line across the slope along a
        // contour, crossing pixels at a slant, climbed about 220 m in steps; weighed bilinearly it climbs nothing. A
        // 1 km line straight up it rises 0.3 m a metre: 300 m.
        val x0 = 400_000.0
        val y0 = 4_400_000.0
        val east = 0.3 * Math.cos(Math.toRadians(30.0))
        val north = 0.3 * Math.sin(Math.toRadians(30.0))
        fun plane(x: Double, y: Double) = 1000.0 + east * (x - x0) + north * (y - y0)
        val dem = File(outside, "坡面.asc")
        val text = StringBuilder("ncols 150\nnrows 150\nxllcorner $x0\nyllcorner $y0\ncellsize 30\nNODATA_value -9999\n")
        for (r in 0 until 150) text.append((0 until 150).joinToString(" ") { c -> "%.4f".format(java.util.Locale.ROOT, plane(x0 + 30 * (c + 0.5), y0 + 4500 - 30 * (r + 0.5))) }).append("\n")
        dem.writeText(text.toString())
        File(outside, "坡面.prj").writeText(
            """PROJCS["WGS_1984_UTM_Zone_50N",GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],""" +
                """PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]],PROJECTION["Transverse_Mercator"],PARAMETER["False_Easting",500000.0],""" +
                """PARAMETER["False_Northing",0.0],PARAMETER["Central_Meridian",117.0],PARAMETER["Scale_Factor",0.9996],""" +
                """PARAMETER["Latitude_Of_Origin",0.0],UNIT["Meter",1.0]]""",
        )
        val locale = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            run(Workspace.CREATE, """{"name": "爬升", "language": "zh"}""")
            run(RasterActions.ADD, """{"path": ${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(dem.path))}}""")
            run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line", "srs": "EPSG:32650"}""")
            run(Editing.START, """{"layer": "路线"}""")
            // Along the contour, at right angles to the way it rises: (-sin 30°, cos 30°) for 3000 m.
            run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[402500.0, 4400500.0], [401000.0, ${4400500.0 + 3000 * Math.cos(Math.toRadians(30.0))}]]}, "properties": {"名称": "等高"}}""")
            // Straight up it: (cos 30°, sin 30°) for 1000 m.
            run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[401000.0, 4401000.0], [${401000.0 + 1000 * Math.cos(Math.toRadians(30.0))}, 4401500.0]]}, "properties": {"名称": "直上"}}""")
            run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[300000.0, 4400000.0], [300100.0, 4400000.0]]}, "properties": {"名称": "图外"}}""")
            run(Editing.SAVE_ALL)
            val about = output(run(AnalysisActions.CLIMB, """{"layer": "路线", "raster": "坡面", "metres": 10}"""))
            assertEquals("路线_爬升、坡度和步行时间", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(1, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            assertEquals(ToolResult.OFF_RASTER, about.getValue(ToolResult.WHY).jsonPrimitive.content)
            val made = features("路线_爬升、坡度和步行时间").associateBy { value(it, "名称") }
            fun number(line: String, field: String) = value(made.getValue(line), field)!!.toDouble()
            assertTrue(number("等高", "累计爬升_米") < 0.01, "along the contour: ${number("等高", "累计爬升_米")} m")
            assertTrue(number("等高", "累计下降_米") < 0.01, "along the contour: ${number("等高", "累计下降_米")} m")
            assertEquals(plane(402500.0, 4400500.0), number("等高", "起点高程"), 1e-3)
            // 3 km on the ground (UTM's scale here is a little under 1, so a little over 3000 m) at Tobler's level speed.
            val length = number("等高", "长度_米")
            assertTrue(length in 3000.0..3003.0, "$length")
            assertEquals(length / 1000 / (6 * Math.exp(-0.175)) * 60, number("等高", "去程_分钟"), 0.01)
            assertEquals(300.0, number("直上", "累计爬升_米"), 0.01)
            assertEquals(0.0, number("直上", "累计下降_米"), 0.01)
            assertEquals(300.0, number("直上", "终点高程") - number("直上", "起点高程"), 0.01)
            assertEquals(30.0, number("直上", "平均坡度_百分比"), 0.05)
            // Up 30% at 6 e^-1.225 km/h, down it at 6 e^-0.875.
            assertEquals(1.0 / (6 * Math.exp(-1.225)) * 60, number("直上", "去程_分钟"), 0.05)
            assertEquals(1.0 / (6 * Math.exp(-0.875)) * 60, number("直上", "返程_分钟"), 0.05)
            assertNull(value(made.getValue("图外"), "累计爬升_米"))
        } finally {
            java.util.Locale.setDefault(locale)
        }
    }

    @Test
    fun reliefRoundAPointTakesThePixelsWhoseMiddlesLieWithinTheDistancePassingOverNoData() {
        // UTM 50N, 30 m pixels, 5 by 5, stored 10 a column and 100 a row down; no data at column 2 line 2 and in the bottom
        // right corner's three pixels. 40 m round each point, the gaps to the middles worked out by hand:
        // 甲 at column 2.3, line 1.8: pixels (1, 1) 110, (1, 2) 210, (2, 0) 20, (2, 1) 120, (2, 2) no data, (3, 1) 130 are
        // within 40 m (the nearest left out, (3, 2), is 41.7 m off): 20 to 210, 190.
        // 角 at column 0.3, line 0.3: (0, 0) 0, (1, 0) 10, (0, 1) 100 (and (1, 1) 50.9 m off): 0 to 100.
        // 空 in the middle of the corner pixel: it and the two beside it all have no data ((3, 3) is 42.4 m off).
        val x0 = 400_000.0
        val top = 4_400_150.0
        val dem = File(outside, "起伏.asc")
        val gaps = setOf(2 to 2, 4 to 4, 3 to 4, 4 to 3)
        val rows = (0..4).joinToString("") { r -> (0..4).joinToString(" ") { c -> if (c to r in gaps) "-9999" else "${10 * c + 100 * r}" } + "\n" }
        dem.writeText("ncols 5\nnrows 5\nxllcorner $x0\nyllcorner ${top - 150}\ncellsize 30\nNODATA_value -9999\n$rows")
        File(outside, "起伏.prj").writeText(
            """PROJCS["WGS_1984_UTM_Zone_50N",GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],""" +
                """PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]],PROJECTION["Transverse_Mercator"],PARAMETER["False_Easting",500000.0],""" +
                """PARAMETER["False_Northing",0.0],PARAMETER["Central_Meridian",117.0],PARAMETER["Scale_Factor",0.9996],""" +
                """PARAMETER["Latitude_Of_Origin",0.0],UNIT["Meter",1.0]]""",
        )
        fun at(column: Double, line: Double) = "[${x0 + 30 * column}, ${top - 30 * line}]"
        val locale = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            run(Workspace.CREATE, """{"name": "起伏", "language": "zh"}""")
            run(RasterActions.ADD, """{"path": ${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(dem.path))}}""")
            run(Workspace.LAYER_CREATE, """{"name": "测点", "language": "zh", "srs": "EPSG:32650"}""")
            run(Editing.START, """{"layer": "测点"}""")
            for ((name, place) in listOf("甲" to at(2.3, 1.8), "角" to at(0.3, 0.3), "空" to at(4.5, 4.5), "远" to "[300000.0, 4400000.0]")) {
                run(Editing.ADD, """{"layer": "测点", "geometry": {"type": "Point", "coordinates": $place}, "properties": {"点名": "$name"}}""")
            }
            run(Editing.ADD, """{"layer": "测点", "properties": {"点名": "无形"}}""")
            run(Editing.SAVE_ALL)
            val about = output(run(AnalysisActions.RELIEF, """{"layer": "测点", "raster": "起伏", "metres": 40}"""))
            assertEquals("测点_点周围的起伏度", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(3, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "far off, no data round it and no shape")
            assertEquals(ToolResult.OFF_RASTER, about.getValue(ToolResult.WHY).jsonPrimitive.content)
            val made = features("测点_点周围的起伏度").associateBy { value(it, "点名") }
            fun figures(name: String) = listOf("最低高程", "最高高程", "起伏度").map { value(made.getValue(name), it)?.toDouble() }
            assertEquals(listOf(20.0, 210.0, 190.0), figures("甲"))
            assertEquals(listOf(0.0, 100.0, 100.0), figures("角"))
            assertEquals(listOf<Double?>(null, null, null), figures("空"))
            assertEquals(listOf<Double?>(null, null, null), figures("远"))
            assertEquals(setOf("甲", "角", "空", "远"), made.keys)
            // A layer of lines is refused: it holds no points.
            run(Workspace.LAYER_CREATE, """{"name": "线", "language": "zh", "template": "field-line"}""")
            assertEquals(AnalysisActions.NOT_POINTS, failure(run(AnalysisActions.RELIEF, """{"layer": "线", "raster": "起伏"}""")))
        } finally {
            java.util.Locale.setDefault(locale)
        }
    }

    @Test
    fun anInterpolationPassesOverSamplesBelowTheDetectionLimitAndSaysHowMany() {
        // 甲 10 and 乙 20 a hundred metres or so apart on a parallel; 丙 "<0.05" (below the detection limit) and 丁 empty
        // nearer the middle. The middle of 甲 and 乙 weighs them alike: 15. Taken as 0.05, 丙, at about 55 m against their
        // 48 m, would pull it under 11; so 15 shows it was passed over. On 甲 itself: 10.
        val locale = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            run(Workspace.CREATE, """{"name": "插值", "language": "zh"}""")
            run(Workspace.LAYER_CREATE, """{"name": "化验点", "language": "zh"}""")
            run(Workspace.FIELD_ADD, """{"layer": "化验点", "name": "品位", "type": "string"}""")
            run(Workspace.LAYER_CREATE, """{"name": "格点", "language": "zh"}""")
            run(Editing.START, """{"layer": "化验点"}""")
            for ((name, place, grade) in listOf(
                Triple("甲", "[114.0, 30.0]", "10"), Triple("乙", "[114.001, 30.0]", "20"),
                Triple("丙", "[114.0005, 30.0003]", "<0.05"), Triple("丁", "[114.0005, 29.9997]", ""),
            )) {
                run(Editing.ADD, """{"layer": "化验点", "geometry": {"type": "Point", "coordinates": $place}, "properties": {"点名": "$name", "品位": "$grade"}}""")
            }
            run(Editing.START, """{"layer": "格点"}""")
            run(Editing.ADD, """{"layer": "格点", "geometry": {"type": "Point", "coordinates": [114.0005, 30.0]}, "properties": {"点名": "中"}}""")
            run(Editing.ADD, """{"layer": "格点", "geometry": {"type": "Point", "coordinates": [114.0, 30.0]}, "properties": {"点名": "上"}}""")
            run(Editing.ADD, """{"layer": "格点", "properties": {"点名": "无形"}}""")
            run(Editing.SAVE_ALL)
            val about = output(run(AnalysisActions.IDW, """{"layer": "格点", "samples": "化验点", "field": "品位"}"""))
            assertEquals("格点_反距离插值到点", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(3, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "丙 and 丁 with no number, and the point with no place")
            assertEquals(ToolResult.NO_VALUE, about.getValue(ToolResult.WHY).jsonPrimitive.content)
            val made = features("格点_反距离插值到点").associateBy { value(it, "点名") }
            assertEquals(setOf("中", "上"), made.keys)
            assertEquals(15.0, value(made.getValue("中"), "插值_品位")!!.toDouble(), 1e-3)
            assertEquals(10.0, value(made.getValue("上"), "插值_品位")!!.toDouble(), 1e-9)
            assertEquals(AnalysisActions.NO_FIELD, failure(run(AnalysisActions.IDW, """{"layer": "格点", "samples": "化验点", "field": "深度"}""")))
            assertEquals(AnalysisActions.OUT_OF_RANGE, failure(run(AnalysisActions.IDW, """{"layer": "格点", "samples": "化验点", "field": "品位", "power": 9}""")))
        } finally {
            java.util.Locale.setDefault(locale)
        }
    }

    @Test
    fun theQuickestWayOnFootGoesStraightOnTheFlatAndRoundARidgeThroughItsGap() {
        // UTM 50N, 30 m pixels, 21 by 11, flat at 100 m but for a ridge 300 m high down column 10, open only at the bottom
        // line. 甲 and 乙 on line 2 six pixels apart on the flat: straight, six steps, at Tobler's flat speed. 乙 to 丙
        // behind the ridge: down through the gap and back up, slower than straight. 丁 is off the raster.
        val x0 = 400_000.0
        val top = 4_400_330.0
        val dem = File(outside, "山脊.asc")
        val rows = (0..10).joinToString("") { r -> (0..20).joinToString(" ") { c -> if (c == 10 && r < 10) "300" else "100" } + "\n" }
        dem.writeText("ncols 21\nnrows 11\nxllcorner $x0\nyllcorner ${top - 330}\ncellsize 30\nNODATA_value -9999\n$rows")
        File(outside, "山脊.prj").writeText(
            """PROJCS["WGS_1984_UTM_Zone_50N",GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],""" +
                """PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]],PROJECTION["Transverse_Mercator"],PARAMETER["False_Easting",500000.0],""" +
                """PARAMETER["False_Northing",0.0],PARAMETER["Central_Meridian",117.0],PARAMETER["Scale_Factor",0.9996],""" +
                """PARAMETER["Latitude_Of_Origin",0.0],UNIT["Meter",1.0]]""",
        )
        fun at(column: Double, line: Double) = "[${x0 + 30 * column}, ${top - 30 * line}]"
        val locale = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            run(Workspace.CREATE, """{"name": "路线", "language": "zh"}""")
            run(RasterActions.ADD, """{"path": ${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(dem.path))}}""")
            run(Workspace.LAYER_CREATE, """{"name": "计划点", "language": "zh", "srs": "EPSG:32650"}""")
            run(Editing.START, """{"layer": "计划点"}""")
            for ((name, place) in listOf("甲" to at(2.5, 2.5), "乙" to at(8.5, 2.5), "丙" to at(17.5, 2.5), "丁" to "[300000.0, 4400000.0]")) {
                run(Editing.ADD, """{"layer": "计划点", "geometry": {"type": "Point", "coordinates": $place}, "properties": {"点名": "$name"}}""")
            }
            run(Editing.SAVE_ALL)
            val about = output(run(AnalysisActions.ROUTE, """{"layer": "计划点", "raster": "山脊"}"""))
            assertEquals("计划点_最省时的步行路线", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(1, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "the leg to 丁, off the raster")
            assertEquals(ToolResult.OFF_RASTER, about.getValue(ToolResult.WHY).jsonPrimitive.content)
            val made = features("计划点_最省时的步行路线").associateBy { value(it, "段")!!.toDouble().toInt() }
            assertEquals(setOf(1, 2), made.keys)
            val perPixel = 0.030 / (6 * Math.exp(-0.175)) * 60
            val length = value(made.getValue(1), "长度_米")!!.toDouble()
            assertTrue(length in 179.9..180.2, "six pixels a little over 30 m on the ground: $length")
            assertEquals(length / 1000 / (6 * Math.exp(-0.175)) * 60, value(made.getValue(1), "分钟")!!.toDouble(), 1e-6)
            assertEquals(7, positions(made.getValue(1)).size, "the two points and the five pixel middles between")
            // Round through the gap: a vertex on the middle of column 10 on the bottom line.
            val round = positions(made.getValue(2))
            assertTrue(round.any { Math.abs(it.first - (x0 + 315)) < 1e-6 && Math.abs(it.second - (top - 315)) < 1e-6 }, round.toString())
            assertTrue(value(made.getValue(2), "分钟")!!.toDouble() > 1.5 * 9 * perPixel, "slower than nine pixels straight")
            assertEquals(AnalysisActions.NOT_POINTS, failure(run(AnalysisActions.ROUTE, """{"layer": "计划点_最省时的步行路线", "raster": "山脊"}""")))
        } finally {
            java.util.Locale.setDefault(locale)
        }
    }

    @Test
    fun anApparentDipCountsALevelBedWithNoDirection() {
        // A section towards 045: 甲 90/30 dips atan(tan 30° cos 45°) = 22.21° towards 045; 乙 is level with its dip direction
        // left empty: 0 and no way; 丙 dips 30° with no direction: no plane, counted.
        val locale = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            run(Workspace.CREATE, """{"name": "视倾角", "language": "zh"}""")
            run(Workspace.LAYER_CREATE, """{"name": "产状", "language": "zh"}""")
            run(Workspace.FIELD_ADD, """{"layer": "产状", "name": "倾向", "type": "real"}""")
            run(Workspace.FIELD_ADD, """{"layer": "产状", "name": "倾角", "type": "real"}""")
            run(Editing.START, """{"layer": "产状"}""")
            run(Editing.ADD, """{"layer": "产状", "geometry": {"type": "Point", "coordinates": [114.0, 30.0]}, "properties": {"点名": "甲", "倾向": 90, "倾角": 30}}""")
            run(Editing.ADD, """{"layer": "产状", "geometry": {"type": "Point", "coordinates": [114.001, 30.0]}, "properties": {"点名": "乙", "倾角": 0}}""")
            run(Editing.ADD, """{"layer": "产状", "geometry": {"type": "Point", "coordinates": [114.002, 30.0]}, "properties": {"点名": "丙", "倾角": 30}}""")
            run(Editing.SAVE_ALL)
            val about = output(run(AnalysisActions.APPARENT_DIP, """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "azimuth": 45}"""))
            assertEquals("产状_视倾角", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(1, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            assertEquals(ToolResult.NO_VALUE, about.getValue(ToolResult.WHY).jsonPrimitive.content)
            val made = features("产状_视倾角").associateBy { value(it, "点名") }
            assertEquals(Math.toDegrees(Math.atan(Math.tan(Math.toRadians(30.0)) * Math.cos(Math.toRadians(45.0)))), value(made.getValue("甲"), "视倾角")!!.toDouble(), 1e-9)
            assertEquals(45.0, value(made.getValue("甲"), "视倾向")!!.toDouble(), 1e-9)
            assertEquals(0.0, value(made.getValue("乙"), "视倾角")!!.toDouble(), 1e-12)
            assertNull(value(made.getValue("乙"), "视倾向"))
            assertNull(value(made.getValue("丙"), "视倾角"))
            assertEquals(AnalysisActions.NO_FIELD, failure(run(AnalysisActions.APPARENT_DIP, """{"layer": "产状", "dip_direction": "走向", "dip": "倾角", "azimuth": 45}""")))
        } finally {
            java.util.Locale.setDefault(locale)
        }
    }

    @Test
    fun aMeanAttitudeMeetsSteepBedsEitherSideOfTheVerticalAndCountsLevelBeds() {
        // 陡: 8 at 90/85 and 2 at 270/85: the poles turned to one side give 90/86.995 (atan(6 sin 5° / 10 cos 5°) = 3.005° off
        // the vertical; summed as they are they would give 90/81.7). 缓: a level bed with no dip direction and 90/20:
        // half way, 90/10. 平: beds dipping 0.02° and 0.03°: a mean under 0.05°, level, no direction. 坏 dips 30° with no
        // direction: left out.
        val locale = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            run(Workspace.CREATE, """{"name": "平均产状", "language": "zh"}""")
            run(Workspace.LAYER_CREATE, """{"name": "产状", "language": "zh"}""")
            run(Workspace.FIELD_ADD, """{"layer": "产状", "name": "倾向", "type": "real"}""")
            run(Workspace.FIELD_ADD, """{"layer": "产状", "name": "倾角", "type": "real"}""")
            run(Workspace.FIELD_ADD, """{"layer": "产状", "name": "组", "type": "string"}""")
            run(Editing.START, """{"layer": "产状"}""")
            var x = 114.0
            fun add(group: String, dd: Double?, dip: Double) {
                x += 0.0001
                val direction = dd?.let { ", \"倾向\": $it" } ?: ""
                run(Editing.ADD, """{"layer": "产状", "geometry": {"type": "Point", "coordinates": [$x, 30.0]}, "properties": {"组": "$group", "倾角": $dip$direction}}""")
            }
            repeat(8) { add("陡", 90.0, 85.0) }
            repeat(2) { add("陡", 270.0, 85.0) }
            add("缓", null, 0.0)
            add("缓", 90.0, 20.0)
            add("平", 90.0, 0.02)
            add("平", 90.0, 0.03)
            add("坏", null, 30.0)
            run(Editing.SAVE_ALL)
            val about = output(run(AnalysisActions.ATTITUDE_MEAN, """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "by": "组"}"""))
            assertEquals("产状_平均产状", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(1, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            assertEquals(ToolResult.NO_VALUE, about.getValue(ToolResult.WHY).jsonPrimitive.content)
            val made = features("产状_平均产状").associateBy { value(it, "组") }
            assertEquals(setOf("陡", "缓", "平"), made.keys)
            fun number(group: String, field: String) = value(made.getValue(group), field)?.toDouble()
            assertEquals(10.0, number("陡", "个数"))
            assertEquals(90.0, number("陡", "平均倾向")!!, 1e-9)
            assertEquals(90 - Math.toDegrees(Math.atan(6 * Math.sin(Math.toRadians(5.0)) / (10 * Math.cos(Math.toRadians(5.0))))), number("陡", "平均倾角")!!, 1e-9)
            assertEquals(2.0, number("缓", "个数"))
            assertEquals(90.0, number("缓", "平均倾向")!!, 1e-9)
            assertEquals(10.0, number("缓", "平均倾角")!!, 1e-9)
            assertNull(number("平", "平均倾向"))
            assertEquals(0.0, number("平", "平均倾角")!!, 1e-12)
            // The point of 缓 lies between its two beds.
            assertEquals(114.00115, positions(made.getValue("缓")).single().first, 1e-9)
        } finally {
            java.util.Locale.setDefault(locale)
        }
    }

    @Test
    fun aFoldHingeComesFromBothLimbsAndOneLimbGivesNone() {
        // 背斜: beds that all hold a line plunging 20° to 090 (a bed dipping towards dd holds it where tan 20° = tan dip ×
        // cos(dd − 90)), on both limbs: the hinge is 090/20. 单斜: ten beds within two degrees of 120/40, one limb: no point,
        // its ten beds counted. A layer of one limb alone is refused.
        fun holding(dd: Double) = Math.toDegrees(Math.atan(Math.tan(Math.toRadians(20.0)) / Math.cos(Math.toRadians(dd - 90))))
        val locale = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        try {
            run(Workspace.CREATE, """{"name": "褶皱", "language": "zh"}""")
            for (layer in listOf("产状", "单斜层")) {
                run(Workspace.LAYER_CREATE, """{"name": "$layer", "language": "zh"}""")
                run(Workspace.FIELD_ADD, """{"layer": "$layer", "name": "倾向", "type": "real"}""")
                run(Workspace.FIELD_ADD, """{"layer": "$layer", "name": "倾角", "type": "real"}""")
                run(Workspace.FIELD_ADD, """{"layer": "$layer", "name": "褶皱", "type": "string"}""")
            }
            // Edited only once both have their fields: adding a field opens the project again.
            for (layer in listOf("产状", "单斜层")) run(Editing.START, """{"layer": "$layer"}""")
            var x = 114.0
            fun add(layer: String, group: String, dd: Double, dip: Double) {
                x += 0.0001
                run(Editing.ADD, """{"layer": "$layer", "geometry": {"type": "Point", "coordinates": [$x, 30.0]}, "properties": {"褶皱": "$group", "倾向": $dd, "倾角": $dip}}""")
            }
            for (dd in listOf(30.0, 150.0, 10.0, 170.0, 90.0, 61.7)) add("产状", "背斜", dd, holding(dd))
            for (i in 0 until 10) {
                val dd = 120.0 + (i % 3 - 1) * 1.7
                val dip = 40.0 + (i % 4 - 1.5) * 0.9
                add("产状", "单斜", dd, dip)
                add("单斜层", "单斜", dd, dip)
            }
            run(Editing.SAVE_ALL)
            val about = output(run(AnalysisActions.FOLD_AXIS, """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "by": "褶皱"}"""))
            assertEquals("产状_褶皱枢纽", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
            assertEquals(10, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
            assertEquals(ToolResult.ONE_LIMB, about.getValue(ToolResult.WHY).jsonPrimitive.content)
            val made = features("产状_褶皱枢纽").associateBy { value(it, "褶皱") }
            assertEquals(setOf("背斜"), made.keys)
            assertEquals(6.0, value(made.getValue("背斜"), "个数")!!.toDouble())
            assertEquals(90.0, value(made.getValue("背斜"), "枢纽倾伏向")!!.toDouble(), 1e-6)
            assertEquals(20.0, value(made.getValue("背斜"), "枢纽倾伏角")!!.toDouble(), 1e-6)
            assertEquals(AnalysisActions.ONE_LIMB, failure(run(AnalysisActions.FOLD_AXIS, """{"layer": "单斜层", "dip_direction": "倾向", "dip": "倾角"}""")))
        } finally {
            java.util.Locale.setDefault(locale)
        }
    }

    // A layer of more would fill the memory each time its project is opened, and close the app: nobody could even delete it.
    @Test
    fun aResultTooBigToShowIsNotTakenIn() {
        run(Workspace.CREATE, """{"name": "太大", "language": "zh"}""")
        val project = workspace.current!!
        val before = layerNames()
        fun made(name: String, geometry: String, features: Sequence<String>): File = File(outside, name).also { file ->
            VectorDataset.create(file.path, "GPKG").use { ds ->
                ds.createLayer("made", geometry, "EPSG:4490", "[]")
                ds.begin()
                for (g in features) ds.add("made", """{"geometry": $g, "properties": {}}""")
                ds.commit()
            }
        }
        fun take(file: File, name: String) = VectorDataset.open(file.path, update = false, wal = false).use { takeMade(project, it, "made", name) }
        val point = """{"type": "Point", "coordinates": [114.5, 30.5]}"""
        val points = made("points.gpkg", "POINT", generateSequence { point }.take(Limits.FEATURES.toInt() + 1))
        assertFailsWith<TooManyVertices> { take(points, "太多点") }
        fun line(vertices: Long) = (1..vertices).joinToString(",", """{"type": "LineString", "coordinates": [""", "]}") { "[114.5,${30 + it * 1e-6}]" }
        assertFailsWith<TooManyVertices> { take(made("line.gpkg", "LINESTRING", sequenceOf(line(Limits.VERTICES + 1))), "长线") }
        assertEquals(before, layerNames(), "nothing of them left behind")
        // Just under, it is.
        take(made("shorter.gpkg", "LINESTRING", sequenceOf(line(Limits.VERTICES - 10))), "长线")
        assertEquals(1, features("长线").size)
        assertEquals(Limits.VERTICES - 10, positions(features("长线").single()).size.toLong())
    }
}
