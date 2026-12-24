package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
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

// What a style can say since each class can have a look of its own and labels can be worded by an expression (ADR 0006).
@RunWith(AndroidJUnit4::class)
class StyleLooksTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-looks")
    private val journals = File(context.noBackupFilesDir, "journals-looks")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        journals.deleteRecursively()
        workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply { workspace.actions.forEach(::register) }
        done(run(Workspace.CREATE, """{"name": "样式", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "$LAYER", "language": "zh"}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": "$LAYER", "name": "岩性", "type": "string"}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": "$LAYER", "name": "深度", "type": "real"}"""))
    }

    private fun run(action: String, params: String): Outcome = runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output?.jsonObject ?: JsonObject(emptyMap())

    private fun style(style: String) = run(Workspace.LAYER_STYLE, """{"layer": "$LAYER", "style": $style}""")

    private fun kept() = workspace.current!!.let { p -> p.styles[p.layers.single { it.name == LAYER }.id]!! }

    private fun add(vararg rows: String) {
        run(Editing.START, """{"layer": "$LAYER"}""")
        for (row in rows) done(run(Editing.ADD, """{"layer": "$LAYER", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {$row}}"""))
    }

    private fun features(params: String = "") = done(run(Workspace.FEATURES, """{"layer": "$LAYER"$params}"""))

    private fun words(params: String = "") = features(params).getValue("features").jsonArray.associate {
        it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content to (it.jsonObject["label"] as? JsonPrimitive)?.content
    }

    @Test
    fun whatAClassARangeOrARuleHasOfItsOwnIsKept() {
        val look = """"size": 12.0, "width": 5.0, "shape": "square", "line": "dash_dot", "stroke": "#000000", "pattern": "limestone", "mark": "thrust", "mark_left": true"""
        done(style("""{"color": "#E53935", "pattern": "shale", "mark": "normal", "mark_left": true, "line": "dash", "stroke": "#00000000", "field": "岩性", "classes": [{"value": "灰岩", "color": "#1E88E5", "scale": 1.5, $look}, {"value": "砂岩", "color": "#1E88E5"}]}"""))
        assertEquals(listOf("shale", "normal", "true"), listOf("pattern", "mark", "mark_left").map { kept().getValue(it).jsonPrimitive.content })
        assertEquals("dash" to "#00000000", kept().getValue("line").jsonPrimitive.content to kept().getValue("stroke").jsonPrimitive.content)
        assertEquals(
            Json.parseToJsonElement("""[{"value": "灰岩", "color": "#1e88e5", "scale": 1.5, $look}, {"value": "砂岩", "color": "#1e88e5"}]"""),
            kept()["classes"],
        )
        done(style("""{"field": "深度", "ranges": [{"from": 0, "to": 10, "color": "#1e88e5", $look}]}"""))
        assertEquals("square", kept().getValue("ranges").jsonArray.single().jsonObject.getValue("shape").jsonPrimitive.content)
        done(style("""{"rules": [{"where": "\"深度\" > 5", "color": "#1e88e5", "name": "深的", $look}]}"""))
        assertEquals("dash_dot", kept().getValue("rules").jsonArray.single().jsonObject.getValue("line").jsonPrimitive.content)
    }

    @Test
    fun whatNobodyCanDrawIsRefused() {
        fun rule(look: String) = style("""{"rules": [{"where": "1", "color": "#1e88e5", $look}]}""")
        for (look in listOf(""""size": 0""", """"size": "8"""", """"width": 21""", """"shape": "star"""", """"line": "wavy"""", """"stroke": "red"""", """"opacity": 1""", """"pattern": "marble cake"""", """"mark": "zigzag"""", """"mark_left": 1""")) {
            assertFalse(rule(look) is Outcome.Done, look)
        }
        for (style in listOf(""""pattern": "none"""", """"mark": "none"""", """"line": "wavy"""", """"stroke": "red"""", """"label_halo": "none"""", """"label_offset": [1]""", """"label_offset": [1, 99]""", """"label_expr": " """")) {
            assertFalse(style("{$style}") is Outcome.Done, style)
        }
    }

    @Test
    fun labelsWordedByAnExpressionAreGivenSavedOrNot() {
        add(""""点名": "K1", "岩性": "灰岩", "深度": 12""", """"点名": "K2", "深度": 3""")
        done(run(Editing.SAVE, """{"layer": "$LAYER"}"""))
        done(style("""{"label_expr": "\"点名\" || ' ' || \"岩性\" || ' ' || CAST(\"深度\" AS INTEGER)", "label_halo": "#FFFFFF", "label_offset": [4, -8.5]}"""))
        assertEquals("#ffffff", kept().getValue("label_halo").jsonPrimitive.content)
        assertEquals(Json.parseToJsonElement("[4.0, -8.5]"), kept()["label_offset"])
        assertEquals(mapOf("K1" to "K1 灰岩 12", "K2" to null), words(), "nothing to say where a part is empty, as in SQL")
        add(""""点名": "K3", "岩性": "页岩", "深度": 7""")
        assertEquals("K3 页岩 7", words()["K3"], "one not saved yet has its label too")
        done(run(Workspace.LAYER_FILTER, """{"layer": "$LAYER", "filter": "\"深度\" > 10"}"""))
        assertEquals(mapOf<String, String?>("K1" to "K1 灰岩 12"), words(""", "filtered": true"""))
    }

    @Test
    fun aLabelsExpressionFollowsItsFieldsAndIsSaidWhenItCannotBeUsed() {
        add(""""点名": "K1", "岩性": "灰岩"""")
        done(run(Editing.SAVE, """{"layer": "$LAYER"}"""))
        assertIs<Outcome.Failed>(style("""{"label_expr": "\"没有\" || 1"}"""))
        done(style("""{"label_expr": "\"岩性\" || '!'"}"""))
        val before = features().getValue("revision")
        done(run(Workspace.FIELD_RENAME, """{"layer": "$LAYER", "field": "岩性", "to": "岩石"}"""))
        assertEquals("\"岩石\" || '!'", kept().getValue("label_expr").jsonPrimitive.content)
        assertEquals("灰岩!", words()["K1"])
        assertNotEquals(before, features().getValue("revision"))
        // As another app, or the team, might leave it.
        workspace.current!!.let { p -> p.data { ds -> ds.sql("UPDATE geocrew_layer_style SET style = '{\"label_expr\": \"\\\"埋深\\\" || 1\"}'") } }
        assertTrue(features().getValue("label_broken").jsonPrimitive.content.toBoolean())
        assertEquals(mapOf<String, String?>("K1" to null), words())
        done(style("""{"label_expr": "\"岩石\" || '!'"}"""))
        done(run(Workspace.FIELD_DELETE, """{"layer": "$LAYER", "field": "岩石"}"""))
        assertNull(workspace.current!!.styles.values.firstOrNull { "label_expr" in it }, "a label with nothing left to say goes with its field")
    }

    private companion object {
        const val LAYER = "野外点"
    }
}
