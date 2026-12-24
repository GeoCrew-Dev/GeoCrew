package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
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

// Layers drawn by rules (ADR 0006): which of a style's conditions each feature meets first, as layer.features tells the map.
@RunWith(AndroidJUnit4::class)
class StyleRulesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-rules")
    private val journals = File(context.noBackupFilesDir, "journals-rules")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        journals.deleteRecursively()
        workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply { workspace.actions.forEach(::register) }
        run(Workspace.CREATE, """{"name": "规则", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "$LAYER", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "$LAYER", "name": "Au \"ppm\"", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "$LAYER", "name": "深度", "type": "real"}""")
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output?.jsonObject ?: JsonObject(emptyMap())

    private fun add(vararg rows: String) {
        run(Editing.START, """{"layer": "$LAYER"}""")
        for (row in rows) done(run(Editing.ADD, """{"layer": "$LAYER", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {$row}}"""))
    }

    private fun rules(vararg wheres: String) = run(Workspace.LAYER_STYLE, style(*wheres))

    private fun style(vararg wheres: String) =
        """{"layer": "$LAYER", "style": {"color": "#9E9E9E", "rules": [${wheres.joinToString { """{"where": ${JsonPrimitive(it)}, "color": "#E53935"}""" }}]}}"""

    private fun features(params: String = "") = done(run(Workspace.FEATURES, """{"layer": "$LAYER"$params}"""))

    // The rule of each feature by its name; null for one drawn as the rest.
    private fun drawn(params: String = ""): Map<String, Int?> = features(params).let { o ->
        o.getValue("features").jsonArray.associate { f ->
            f.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content to (f.jsonObject["rule"] as? JsonPrimitive)?.content?.toInt()
        }.toSortedMap()
    }

    private fun kept() = workspace.current!!.let { p -> p.styles[p.layers.single { it.name == LAYER }.id]!! }

    private fun wheres() = rulesOf(kept())

    private fun rocks() {
        // Untidy: text that is no number, an empty value, a missing one, a depth of exactly 10, and a very small one.
        add(
            """"点名": "D001", "Au \"ppm\"": "3.5", "深度": 12.5""", """"点名": "D002", "Au \"ppm\"": "<0.05", "深度": 0.0001""",
            """"点名": "D003", "Au \"ppm\"": """"", """"点名": "D004", "深度": 10""",
        )
        run(Editing.SAVE_ALL)
    }

    // Worked out by hand from the values above.
    @Test
    fun eachFeatureGoesByTheFirstRuleItMeetsSavedOrNot() {
        rocks()
        assertTrue(drawn().values.all { it == null }, "a style of one colour names no rule")
        done(rules("\"深度\" > 10", "\"Au \"\"ppm\"\"\" = '<0.05' OR \"深度\" >= 10", "\"深度\" IS NULL"))
        assertEquals("rules", kept().getValue("kind").jsonPrimitive.content)
        // D001 meets the first and the second: the first it is.
        assertEquals(mapOf("D001" to 0, "D002" to 1, "D003" to 2, "D004" to 1), drawn())
        // Unsaved edits go by the same rules, also under a filter, and in other coordinates.
        add(""""点名": "D005", "深度": 11""", """"点名": "D006", "深度": 9""")
        val edited = mapOf("D001" to 0, "D002" to 1, "D003" to 2, "D004" to 1, "D005" to 0, "D006" to null)
        assertEquals(edited, drawn())
        run(Editing.SAVE_ALL)
        assertEquals(edited, drawn())
        done(run(Workspace.LAYER_FILTER, """{"layer": "$LAYER", "filter": "\"深度\" < 10"}"""))
        val under = mapOf("D002" to 1, "D006" to null)
        assertEquals(under, drawn(""", "filtered": true, "srs": "EPSG:4326""""))
        // D002 as it is edited now meets the first, and shows no more; D004 does.
        fun fid(name: String) = features().getValue("features").jsonArray.map { it.jsonObject }.single { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content == name }.getValue("id")
        run(Editing.START, """{"layer": "$LAYER"}""")
        run(Editing.VALUES, """{"layer": "$LAYER", "fid": ${fid("D002")}, "values": {"深度": 11}}""")
        run(Editing.VALUES, """{"layer": "$LAYER", "fid": ${fid("D004")}, "values": {"深度": 3, "Au \"ppm\"": "<0.05"}}""")
        assertEquals(mapOf("D004" to 1, "D006" to null), drawn(""", "filtered": true"""))
        run(Editing.DISCARD_ALL)
        assertEquals(under, drawn(""", "filtered": true"""))
        done(run(Workspace.LAYER_STYLE, """{"layer": "$LAYER", "style": {"color": "#9e9e9e"}}"""))
        assertTrue(drawn().values.all { it == null })
    }

    @Test
    fun changedRulesAreReadAnewAndTheSameOnesAreNot() {
        rocks()
        done(rules("\"深度\" > 10"))
        fun revision(o: JsonObject) = o.getValue("revision").jsonPrimitive.content
        val first = revision(features())
        assertEquals("true", features(""", "revision": ${JsonPrimitive(first)}""")["unchanged"]?.jsonPrimitive?.content)
        // A colour changes how the map draws them, not which rule they meet.
        done(run(Workspace.LAYER_STYLE, style("\"深度\" > 10").replace("#E53935", "#000000")))
        assertEquals(first, revision(features()))
        done(rules("\"深度\" < 10"))
        val now = features(""", "revision": ${JsonPrimitive(first)}""")
        assertNull(now["unchanged"])
        assertNotEquals(first, revision(now))
        assertEquals(mapOf("D001" to null, "D002" to 0, "D003" to null, "D004" to null), drawn())
    }

    @Test
    fun aRuleFollowsItsFieldRenamedAndGoesWithItDeleted() {
        rocks()
        done(rules("\"深度\" > 10", "\"点名\" = '深度' OR \"Au \"\"ppm\"\"\" = '3.5'", "\"深度\" IS NULL"))
        val by = drawn()
        done(run(Workspace.FIELD_RENAME, """{"layer": "$LAYER", "field": "深度", "to": "埋深"}"""))
        assertEquals(listOf("\"埋深\" > 10", "\"点名\" = '深度' OR \"Au \"\"ppm\"\"\" = '3.5'", "\"埋深\" IS NULL"), wheres(), "not the piece of text")
        assertEquals(by, drawn())
        done(run(Workspace.FIELD_DELETE, """{"layer": "$LAYER", "field": "埋深"}"""))
        assertEquals(listOf("\"点名\" = '深度' OR \"Au \"\"ppm\"\"\" = '3.5'"), wheres(), "the rule that has nothing to do with it stays")
        assertEquals(mapOf("D001" to 0, "D002" to null, "D003" to null, "D004" to null), drawn())
        done(run(Workspace.FIELD_DELETE, """{"layer": "$LAYER", "field": "Au \"ppm\""}"""))
        assertEquals("single" to "#9e9e9e", kept().getValue("kind").jsonPrimitive.content to kept().getValue("color").jsonPrimitive.content)
        assertNull(kept()["rules"])
    }

    // As a teammate's newer phone, or an older version, may leave it.
    @Test
    fun aRuleTheLayerCannotUseIsSaidAndTheOthersGoOn() {
        rocks()
        val project = workspace.current!!
        val id = project.layers.single { it.name == LAYER }.id
        val wheres = listOf("\"原来的字段\" > 1", "没有这个函数(\"深度\") > 1", "\"深度\" > 10; DROP TABLE x", "\"深度\" >= 10")
        project.applyStyle(id, Json.parseToJsonElement(style(*wheres.toTypedArray())).jsonObject.getValue("style"))
        assertEquals(listOf(0, 1, 2), features().getValue("rules_broken").jsonArray.map { it.jsonPrimitive.content.toInt() })
        val by = mapOf("D001" to 3, "D002" to null, "D003" to null, "D004" to 3)
        assertEquals(by, drawn())
        add(""""点名": "D005", "深度": 11""")
        assertEquals(by + ("D005" to 3), drawn(), "with unsaved edits too")
    }

    @Test
    fun aStyleTakesOnlyRulesTheLayerCanUse() {
        rocks()
        done(rules("\"深度\" > 10"))
        val before = kept()
        assertEquals("expression_field", assertIs<Outcome.Failed>(rules("\"没有\" > 1")).code)
        for (bad in listOf("\"深度\" >", "1; DROP TABLE \"$LAYER\"")) assertEquals("bad_condition", assertIs<Outcome.Failed>(rules(bad), bad).code)
        assertIs<Outcome.Failed>(rules(""), "a rule that says nothing")
        assertIs<Outcome.Failed>(rules(), "no rule at all")
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "$LAYER", "style": {"field": "点名", "classes": [], "rules": [{"where": "1", "color": "#000000"}]}}"""))
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "$LAYER", "style": {"rules": [{"where": "1", "color": "#000000", "scale": 9}]}}"""))
        assertEquals(before, kept(), "what was set stays")
        done(run(Workspace.LAYER_STYLE, """{"layer": "$LAYER", "style": {"rules": [{"where": " \"深度\" > 1 ", "color": "#00FF0080", "scale": 1.5, "name": "深的"}]}}"""))
        assertEquals(Json.parseToJsonElement("""[{"where": "\"深度\" > 1", "color": "#00ff0080", "scale": 1.5, "name": "深的"}]"""), kept()["rules"])
    }

    // More unsaved features than fit in one query, against the same ones saved.
    @Test
    fun manyFeaturesMeetTheSameRulesEditedAndSaved() {
        done(rules("\"深度\" > 900", "\"深度\" % 7 = 0", "\"点名\" LIKE '%3'"))
        add(*Array(1_000) { """"点名": "P$it", "深度": $it""" })
        val expected = (0 until 1_000).associate { "P$it" to if (it > 900) 0 else if (it % 7 == 0) 1 else if (it % 10 == 3) 2 else null }.toSortedMap()
        assertEquals<Map<String, Int?>>(expected, drawn())
        run(Editing.SAVE_ALL)
        assertEquals<Map<String, Int?>>(expected, drawn())
    }

    private companion object {
        const val LAYER = "野外点"
    }
}
