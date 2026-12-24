package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// A style put on other layers, and kept in a file (ADR 0006).
@RunWith(AndroidJUnit4::class)
class StyleActionsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-style-copies")
    private val journals = File(context.noBackupFilesDir, "journals-style-copies")
    private val online = File(context.noBackupFilesDir, "online-style-copies")
    private val exports = File(root, Projects.EXPORTS)
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        for (f in listOf(root, journals, online)) f.deleteRecursively()
        workspace = Workspace(Projects(root, journals, online = online))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            StyleActions(workspace, exports).actions.forEach(::register)
        }
        done(run(Workspace.CREATE, """{"name": "样式", "language": "zh"}"""))
        layer("断层", "field-line", "类型" to "string", "落差" to "real")
        layer("地层", "field-polygon", "类型" to "real")
        layer("钻孔", "field-point")
    }

    private fun run(action: String, params: String): Outcome = runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output?.jsonObject ?: JsonObject(emptyMap())

    private fun code(o: Outcome) = assertIs<Outcome.Failed>(o, o.toString()).code

    private fun layer(name: String, template: String, vararg fields: Pair<String, String>) {
        done(run(Workspace.LAYER_CREATE, """{"name": "$name", "template": "$template", "language": "zh"}"""))
        for ((f, type) in fields) done(run(Workspace.FIELD_ADD, """{"layer": "$name", "name": "$f", "type": "$type"}"""))
    }

    private fun kept(layer: String) = workspace.current!!.let { p -> p.styles[p.layers.single { it.name == layer }.id] }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    // What was left out, by layer: field:类型, rules*2.
    private fun lost(o: JsonObject) = o.getValue("layers").jsonArray.map { it.jsonObject }.associate { l ->
        l.text("layer") to l.getValue("lost").jsonArray.map { it.jsonObject }.map { it.text("what") + (it.text("name")?.let { n -> ":$n" } ?: "") + (it.text("count")?.let { n -> "*$n" } ?: "") }
    }

    private val byKind = """{"color": "#757575", "width": 2.3, "line": "dash", "field": "类型", "classes": [{"value": "正断层", "color": "#e53935", "width": 5, "line": "dash_dot"}], "label": "落差"}"""

    @Test
    fun aStyleGoesToTheLayersPickedAndWhatTheyCannotTakeIsSaid() {
        layer("次级断层", "field-line", "类型" to "string", "落差" to "real")
        done(run(Workspace.LAYER_STYLE, """{"layer": "断层", "style": $byKind}"""))
        val said = done(run(StyleActions.COPY, """{"layer": "断层", "to": ["次级断层", "钻孔", "次级断层", "断层"]}"""))
        assertEquals(mapOf<String?, List<String>>("次级断层" to emptyList(), "钻孔" to listOf("field:类型", "label:落差")), lost(said))
        assertEquals(kept("断层")!!.filterKeys { it != "fill" && it != "size" }, kept("次级断层")!!.filterKeys { it != "fill" && it != "size" })
        val hole = kept("钻孔")!!
        assertEquals(listOf("single", "#757575", "dash", null, null), listOf("kind", "color", "line", "field", "label").map { hole.text(it) })
        assertNull(kept("地层"), "one not picked stays as it was")
    }

    /** The same field with other words in it: every feature would be drawn as "other", and nobody would know why. */
    @Test
    fun wordsTheStyleHasNoColourForAreSaid() {
        layer("次级断层", "field-line", "类型" to "string")
        done(run(Workspace.LAYER_STYLE, """{"layer": "断层", "style": {"field": "类型", "classes": [{"value": "正断层", "color": "#e53935"}, {"value": "它's", "color": "#1e88e5"}]}}"""))
        fun copied() = lost(done(run(StyleActions.COPY, """{"layer": "断层", "to": ["次级断层"]}""")))["次级断层"]
        fun line(kind: String) = workspace.current!!.data { ds -> ds.sql("INSERT INTO \"次级断层\" (\"类型\") VALUES ('$kind')") }
        line("")
        assertEquals(emptyList(), copied(), "nothing in the field yet")
        line("逆断层")
        assertEquals(listOf("values:类型"), copied())
        line("正断层")
        assertEquals(emptyList(), copied())
    }

    @Test
    fun rangesNeedNumbersAndRulesWhatTheyAskFor() {
        done(run(Workspace.LAYER_STYLE, """{"layer": "地层", "style": {"field": "类型", "ranges": [{"from": 0, "to": 5, "color": "#1e88e5"}], "method": "equal"}}"""))
        assertEquals(listOf("not_numbers:类型"), lost(done(run(StyleActions.COPY, """{"layer": "地层", "to": ["断层"]}""")))["断层"])
        done(run(Workspace.LAYER_STYLE, """{"layer": "断层", "style": {"label_expr": "\"落差\" || '米'", "rules": [{"where": "\"落差\" > 5", "color": "#1e88e5"}, {"where": "length(\"名称\") > 1", "color": "#e53935"}, {"where": "\"类型\" = '正'", "color": "#43a047"}]}}"""))
        // 地层 has 类型 (numbers: the condition can be asked all the same) and 名称, but no 落差.
        assertEquals(listOf("rules*1", "label_words"), lost(done(run(StyleActions.COPY, """{"layer": "断层", "to": ["地层"]}""")))["地层"])
        assertEquals(listOf("#e53935", "#43a047"), kept("地层")!!.getValue("rules").jsonArray.map { it.jsonObject.text("color") })
        assertEquals(AnalysisActions.NO_LAYER, code(run(StyleActions.COPY, """{"layer": "断层", "to": ["地层", "没有"]}""")))
        assertTrue("rules" in kept("地层")!!, "nothing is changed when one of them is not there")
    }

    @Test
    fun aLayerNobodyStyledGivesTheColourItIsSeenIn() {
        // 地层 is the second layer made here after the project's own, if it has any: whatever its place, its colour goes.
        val made = workspace.current!!.layers.single { it.name == "地层" }.made
        done(run(StyleActions.COPY, """{"layer": "地层", "to": ["钻孔"]}"""))
        assertEquals(org.geocrew.core.project.LayerColors.of(made), kept("钻孔")!!.text("color"))
    }

    @Test
    fun aStyleIsKeptInAFileAndUsedInAnotherProject() {
        done(run(Workspace.LAYER_STYLE, """{"layer": "断层", "style": $byKind}"""))
        val file = File(done(run(StyleActions.SAVE, """{"layer": "断层", "language": "zh"}""")).text("path")!!)
        assertEquals("断层 样式.json", file.name)
        val again = File(done(run(StyleActions.SAVE, """{"layer": "断层", "language": "zh"}""")).text("path")!!)
        assertEquals("断层 样式 (2).json", again.name, "one there is not written over")
        assertTrue("2.3" in file.readText() && "2.29" !in file.readText())
        assertEquals(listOf("断层 样式 (2).json", "断层 样式.json"), exports.list()!!.sorted(), "nothing half written is left")

        done(run(Workspace.CREATE, """{"name": "另一个", "language": "zh"}"""))
        layer("断裂", "field-line", "类型" to "string")
        File(exports, "别的.json").writeText("""{"type": "FeatureCollection"}""")
        val listed = done(run(StyleActions.FILES, "{}")).getValue("files").jsonArray.map { it.jsonObject }
        assertEquals(setOf("断层 样式.json", "断层 样式 (2).json"), listed.map { File(it.text("path")!!).name }.toSet())
        assertEquals("断层" to "LINESTRING", listed.first().text("layer") to listed.first().text("geometry"))
        assertEquals(listOf("label:落差"), lost(done(run(StyleActions.USE, """{"layer": "断裂", "path": ${JsonPrimitive(file.path)}}""")))["断裂"])
        assertEquals("dash_dot", kept("断裂")!!.getValue("classes").jsonArray.single().jsonObject.text("line"))
    }

    @Test
    fun aFileThatIsNoStyleChangesNothing() {
        done(run(Workspace.LAYER_STYLE, """{"layer": "断层", "style": $byKind}"""))
        val before = kept("断层")
        exports.mkdirs()
        fun use(name: String, text: String) = code(run(StyleActions.USE, """{"layer": "断层", "path": ${JsonPrimitive(File(exports, name).apply { writeText(text) }.path)}}"""))
        assertEquals(StyleActions.NOT_STYLE, use("a.json", """{"type": "FeatureCollection", "features": []}"""))
        assertEquals(StyleActions.NOT_STYLE, use("b.json", "\u0000\u00ff"))
        assertEquals(StyleActions.NOT_STYLE, use("c.json", "[".repeat(100_000)))
        assertEquals(StyleActions.NEWER, use("d.json", """{"geocrew_style": 9, "style": {"color": "#e53935"}}"""))
        assertEquals(StyleActions.NO_FILE, code(run(StyleActions.USE, """{"layer": "断层", "path": "/nowhere/x.json"}""")))
        assertEquals(before, kept("断层"))
        // One edited by hand past what a style takes is brought within it.
        done(run(StyleActions.USE, """{"layer": "断层", "path": ${JsonPrimitive(File(exports, "e.json").apply { writeText("""{"geocrew_style": 1, "style": {"color": "#e53935", "width": 500, "label_size": 100}}""") }.path)}}"""))
        assertEquals(listOf("20.0", "32.0"), listOf("width", "label_size").map { kept("断层")!!.text(it) })
    }

    @Test
    fun aTeamsOnlineProjectKeepsItsStylesToItself() {
        assertTrue(workspace.createAndOpen("在线", "zh", online = true) is ActionResult.Done)
        layer("断层", "field-line", "类型" to "string")
        layer("次级断层", "field-line", "类型" to "string")
        done(run(Workspace.LAYER_STYLE, """{"layer": "断层", "style": {"field": "类型", "classes": [{"value": "正断层", "color": "#e53935"}]}}"""))
        assertEquals(Workspace.ONLINE_PROJECT, code(run(StyleActions.SAVE, """{"layer": "断层", "language": "zh"}""")))
        assertFalse(exports.exists() && exports.list()!!.isNotEmpty())
        done(run(StyleActions.COPY, """{"layer": "断层", "to": ["次级断层"]}"""))
        assertEquals("类型", kept("次级断层")!!.text("field"), "within the project it goes where the user likes")
    }

    @Test
    fun aLayerBeingEditedTakesOneTooAndKeepsItsEdits() {
        run(Editing.START, """{"layer": "钻孔"}""")
        done(run(Editing.ADD, """{"layer": "钻孔", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "ZK1"}}"""))
        done(run(Workspace.LAYER_STYLE, """{"layer": "断层", "style": $byKind}"""))
        done(run(StyleActions.COPY, """{"layer": "断层", "to": ["钻孔"]}"""))
        assertTrue(workspace.editing.isModified("钻孔"))
        assertEquals("#757575", kept("钻孔")!!.text("color"))
    }
}
