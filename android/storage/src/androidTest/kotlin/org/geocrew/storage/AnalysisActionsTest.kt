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
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        journals.deleteRecursively()
        workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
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
}
