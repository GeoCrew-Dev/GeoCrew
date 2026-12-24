package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The field calculator: what a field would be set to, setting it, and going back. */
@RunWith(AndroidJUnit4::class)
class CalculateActionsTest : AnalysisBench("calculate") {
    @Before
    fun register() = CalculateActions(workspace).actions.forEach(registry::register)

    // 样: seven saved samples of 名, 深度 (a number, one without) and 含量 (a text as a laboratory writes it).
    private fun project() {
        done(run(Workspace.CREATE, """{"name": "计算", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "样", "template": "field-point", "language": "zh"}"""))
        for ((name, type) in listOf("深度" to "real", "含量" to "string", "整数" to "integer")) done(run(Workspace.FIELD_ADD, """{"layer": "样", "name": "$name", "type": "$type"}"""))
        ok(run(Editing.START, """{"layer": "样"}"""))
        for ((i, row) in listOf("10" to "1.5", "20" to "<0.05", "30" to "", "null" to "2", "50" to "3.25", "60" to "4", "70" to "O'Neil").withIndex()) {
            ok(run(Editing.ADD, """{"layer": "样", "geometry": {"type": "Point", "coordinates": [114.$i, 30.5]}, "properties": {"点名": "S$i", "深度": ${row.first}, "含量": "${row.second}"}}"""))
        }
        ok(run(Editing.SAVE, """{"layer": "样"}"""))
        ok(run(Editing.STOP, """{"layer": "样"}"""))
    }

    private fun column(field: String) = features("样").associate { value(it, "点名")!! to value(it, field) }

    private fun ok(o: Outcome) = assertIs<Outcome.Done>(o, o.toString())

    private fun json(o: JsonObject, key: String) = o.getValue(key).toString()

    @Test
    fun aLookSaysWhatComesOutAndWhyNotAndChangesNothing() {
        project()
        val before = features("样")
        val look = done(run(CalculateActions.PREVIEW, """{"layer": "样", "field": "整数", "expression": "深度 / 20"}"""))
        assertEquals(listOf("7", "2", """{"empty":1,"not_whole":4}"""), listOf(json(look, "asked"), json(look, "set"), json(look, "left")))
        val first = look.getValue("first").jsonArray.map { it.jsonObject }
        assertEquals(5, first.size)
        assertEquals("""{"fid":1,"name":"S0","value":0.5,"why":"not_whole","old":null}""", first[0].toString())
        assertEquals("1", first[1].getValue("value").jsonPrimitive.content)
        // A laboratory's text: a text that is no number is not taken for 0.
        val text = done(run(CalculateActions.PREVIEW, """{"layer": "样", "field": "深度", "expression": "含量"}"""))
        assertEquals(listOf("4", """{"empty":1,"not_number":2}"""), listOf(json(text, "set"), json(text, "left")))
        assertEquals(before, features("样"))
        assertEquals("not-editing", failure(run(CalculateActions.CALCULATE, """{"layer": "样", "field": "整数", "expression": "1"}""")))
        assertEquals(AnalysisActions.NO_FIELD, failure(run(CalculateActions.PREVIEW, """{"layer": "样", "field": "没有", "expression": "1"}""")))
        for (bad in listOf("深度 +", "没有 + 1", "sum(深度)")) assertTrue(failure(run(CalculateActions.PREVIEW, """{"layer": "样", "expression": "$bad"}""")).isNotEmpty(), bad)
    }

    /** All of a layer with unsaved edits, one of them new: each by its value as edited, back in one step, there again on redo, and in the file once saved. */
    @Test
    fun allAreSetInOneStepAsEdited() {
        project()
        ok(run(Editing.START, """{"layer": "样"}"""))
        ok(run(Editing.VALUES, """{"layer": "样", "fid": 1, "values": {"深度": 100}}"""))
        ok(run(Editing.DELETE, """{"layer": "样", "fid": 7}"""))
        ok(run(Editing.ADD, """{"layer": "样", "geometry": null, "properties": {"点名": "新", "深度": 7}}"""))
        val before = column("整数")
        val set = done(run(CalculateActions.CALCULATE, """{"layer": "样", "field": "整数", "expression": "round(深度) + 1"}"""))
        assertEquals(listOf("7", "6", """{"empty":1}"""), listOf(json(set, "asked"), json(set, "set"), json(set, "left")))
        val after = mapOf("S0" to "101", "S1" to "21", "S2" to "31", "S3" to null, "S4" to "51", "S5" to "61", "新" to "8")
        assertEquals(after, column("整数"))
        ok(run(ActionRegistry.UNDO, """{"scope": "${workspace.editing.scopeOf("样")}"}"""))
        assertEquals(before, column("整数"))
        assertEquals("100.0", column("深度")["S0"]?.toDouble().toString(), "the edit before stays")
        ok(run(ActionRegistry.REDO, """{"scope": "${workspace.editing.scopeOf("样")}"}"""))
        assertEquals(after, column("整数"))
        ok(run(Editing.SAVE, """{"layer": "样"}"""))
        ok(run(Editing.STOP, """{"layer": "样"}"""))
        assertEquals(after, column("整数"))
    }

    /** Worked out again, nothing comes out new: no edit, so no newer one than a teammate's; and only the rows that differ change. */
    @Test
    fun whatIsThereAlreadyIsNoEdit() {
        project()
        ok(run(Editing.START, """{"layer": "样"}"""))
        val again = """{"layer": "样", "field": "整数", "expression": "深度"}"""
        assertEquals("6", json(done(run(CalculateActions.CALCULATE, again)), "set"))
        val edited = done(run(CalculateActions.CALCULATE, again))
        assertEquals(listOf("0", """{"same":6,"empty":1}"""), listOf(json(edited, "set"), json(edited, "left")))
        ok(run(Editing.SAVE, """{"layer": "样"}"""))
        assertEquals("""{"same":6,"empty":1}""", json(done(run(CalculateActions.CALCULATE, again.dropLast(1) + """, "clear": true}""")), "left"))
        assertTrue(workspace.editing.unsaved("样")?.touched.orEmpty().isEmpty(), "nothing waits for a save")
        ok(run(Editing.VALUES, """{"layer": "样", "fid": 2, "values": {"深度": 21}}"""))
        assertEquals("1", json(done(run(CalculateActions.CALCULATE, again)), "set"))
        assertEquals("21", column("整数")["S1"])
    }

    /** Only what the filter shows, or only those picked; one it cannot be worked out for keeps its value unless clear. */
    @Test
    fun onlyThoseAskedForChange() {
        project()
        ok(run(Editing.START, """{"layer": "样"}"""))
        filter("样", "深度 > 25")
        // As edited: S0 comes in, S5 goes out.
        ok(run(Editing.VALUES, """{"layer": "样", "fid": 1, "values": {"深度": 26}}"""))
        ok(run(Editing.VALUES, """{"layer": "样", "fid": 6, "values": {"深度": 1}}"""))
        val set = done(run(CalculateActions.CALCULATE, """{"layer": "样", "field": "整数", "expression": "7", "of": "filtered"}"""))
        assertEquals("4", json(set, "asked"))
        filter("样", "")
        assertEquals(mapOf("S0" to "7", "S1" to null, "S2" to "7", "S3" to null, "S4" to "7", "S5" to null, "S6" to "7"), column("整数"))
        done(run(CalculateActions.CALCULATE, """{"layer": "样", "field": "整数", "expression": "NULL", "fids": [1, 2]}"""))
        assertEquals("7", column("整数")["S0"])
        done(run(CalculateActions.CALCULATE, """{"layer": "样", "field": "整数", "expression": "NULL", "fids": [1, 2], "clear": true}"""))
        assertEquals(listOf(null, "7"), column("整数").let { listOf(it["S0"], it["S2"]) })
    }
}
