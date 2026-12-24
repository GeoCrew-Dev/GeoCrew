package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// A layer too big for the phone's memory is not read; its project opens, and it can be exported, renamed and deleted.
@RunWith(AndroidJUnit4::class)
class BigLayersTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-big")
    private val journals = File(context.noBackupFilesDir, "journals-big")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        journals.deleteRecursively()
        start(Workspace(Projects(root, journals)))
    }

    private fun start(w: Workspace) {
        workspace = w
        registry = ActionRegistry().apply { workspace.actions.forEach(::register) }
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output as? JsonObject ?: JsonObject(emptyMap())

    private fun code(o: Outcome): String = assertIs<Outcome.Failed>(o, o.toString()).code

    private fun names(layer: String): List<String> = done(run(Workspace.FEATURES, """{"layer": "$layer", "filtered": true}""")).getValue("features").jsonArray
        .map { it.jsonObject.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content }

    // A closed ring of [n] sides round (114.3, 30.6).
    private fun ring(n: Int, radius: Double): String = (0..n).joinToString(", ", "[", "]") { i ->
        val a = Math.PI * 2 * (i % n) / n
        "[${114.3 + radius * cos(a)}, ${30.6 + radius * sin(a)}]"
    }

    @Test
    fun aLayerTooBigForTheMemoryIsNotReadAndCanStillBeExportedRenamedAndDeleted() {
        done(run(Workspace.CREATE, """{"name": "太大了", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "小的", "template": "field-polygon", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "大的", "template": "field-polygon", "language": "zh"}"""))
        run(Editing.START, """{"layer": "小的"}""")
        run(Editing.START, """{"layer": "大的"}""")
        done(run(Editing.ADD, """{"layer": "小的", "geometry": {"type": "Polygon", "coordinates": [${ring(4, 0.1)}]}, "properties": {"名称": "一块地"}}"""))
        // An area with a hole, of 2 x 2001 vertices; one in two parts, one of them in the other's direction; one with no geometry.
        done(run(Editing.ADD, """{"layer": "大的", "geometry": {"type": "Polygon", "coordinates": [${ring(2000, 0.1)}, ${ring(2000, 0.05)}]}, "properties": {"名称": "有洞的"}}"""))
        done(run(Editing.ADD, """{"layer": "大的", "properties": {"名称": "没有位置"}}"""))
        done(run(Editing.ADD, """{"layer": "大的", "geometry": {"type": "Polygon", "coordinates": [${ring(3, 0.0001)}]}, "properties": {"名称": "很小的"}}"""))
        done(run(Editing.SAVE_ALL))
        val size = workspace.current!!.size("大的")
        assertEquals(3, size.features)
        // 4002 and 4 vertices, and the little GeoPackage writes before each geometry's.
        assertTrue(size.vertices in 4006..4030, size.toString())
        assertEquals(3 * 1536 + size.vertices * 16, size.memory)
        done(run(Workspace.CLOSE))

        // Room for exactly this much: read. For a byte less: not.
        start(Workspace(Projects(root, journals), room = size.memory))
        done(run(Workspace.OPEN, """{"name": "太大了"}"""))
        assertEquals(listOf("有洞的", "没有位置", "很小的"), names("大的"))
        done(run(Workspace.CLOSE))
        start(Workspace(Projects(root, journals), room = size.memory - 1))
        done(run(Workspace.OPEN, """{"name": "太大了"}"""))
        assertEquals(Workspace.TOO_BIG, code(run(Workspace.FEATURES, """{"layer": "大的", "srs": "EPSG:4490", "filtered": true}""")))
        assertEquals(listOf("一块地"), names("小的"), "the others show")
        val info = done(run(Workspace.LAYER_INFO, """{"layer": "大的", "extent": true}"""))
        assertEquals(JsonPrimitive(true), info["too_big"])
        assertEquals("3", info.getValue("count").jsonPrimitive.content)
        assertEquals(null, done(run(Workspace.LAYER_INFO, """{"layer": "小的"}"""))["too_big"])

        // The map opens every layer for editing; with a filter that leaves little enough of it, that is read; and an export keeps to it.
        done(run(Editing.START, """{"layer": "大的"}"""))
        done(run(Editing.STOP, """{"layer": "大的"}"""))
        done(run(Workspace.LAYER_FILTER, """{"layer": "大的", "filter": "\"名称\" <> '有洞的'"}"""))
        assertEquals("2", done(run(Workspace.LAYER_INFO, """{"layer": "大的"}""")).getValue("filtered").jsonPrimitive.content)
        assertEquals(listOf("没有位置", "很小的"), names("大的"))
        assertEquals(null, done(run(Workspace.LAYER_INFO, """{"layer": "大的"}"""))["too_big"], "it is on the map")
        assertEquals(Workspace.TOO_BIG, code(run(Workspace.FEATURES, """{"layer": "大的"}""")), "the whole of it is not")
        // One it leaves out can be asked for by itself.
        val one = done(run(Workspace.FEATURES, """{"layer": "大的", "filtered": true, "fids": [1]}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("有洞的", one.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content)
        done(run(Workspace.LAYER_FILTER, """{"layer": "大的", "filter": "\"名称\" IS NOT NULL"}"""))
        assertEquals(Workspace.TOO_BIG, code(run(Workspace.FEATURES, """{"layer": "大的", "filtered": true}""")), "all of it")
        done(run(Workspace.LAYER_FILTER, """{"layer": "大的", "filter": "\"名称\" <> '有洞的'"}"""))
        val part = File(done(run(Workspace.EXPORT, """{"format": "geojson", "layer": "大的"}""")).getValue("path").jsonPrimitive.content).readText()
        assertTrue("很小的" in part && "没有位置" in part && "有洞的" !in part, part.take(500))
        done(run(Workspace.LAYER_FILTER, """{"layer": "大的", "filter": ""}"""))
        val whole = File(done(run(Workspace.EXPORT, """{"format": "geojson", "layer": "大的"}""")).getValue("path").jsonPrimitive.content).readText()
        assertTrue("有洞的" in whole)

        done(run(Workspace.LAYER_RENAME, """{"layer": "大的", "to": "很大的"}"""))
        done(run(Workspace.LAYER_DELETE, """{"layer": "很大的"}"""))
        assertEquals(listOf("小的"), workspace.current!!.layers.map { it.name })
        assertEquals(listOf("一块地"), names("小的"))
    }
}
