package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The attribute table: finding and replacing in a column, and how it is laid out. */
@RunWith(AndroidJUnit4::class)
class TableActionsTest : AnalysisBench("table") {
    @Before
    fun register() = TableActions(workspace).actions.forEach(registry::register)

    private fun project() {
        done(run(Workspace.CREATE, """{"name": "表", "language": "zh"}"""))
        layer("点", "field-point", listOf("灰岩" to 10, "灰岩、灰岩" to 20, "GK灰岩" to 30, "" to 40, "砂岩 100% \$1" to 50).map { (t, d) -> """"类": ${if (t.isEmpty()) "null" else "\"$t\""}, "深度": $d.5""" to null })
        // Making it left it being edited.
        ok(run(Editing.STOP, """{"layer": "点"}"""))
    }

    private fun column(field: String) = features("点").map { value(it, field) }

    private fun ok(o: Outcome) = assertIs<Outcome.Done>(o, o.toString())

    private fun json(o: JsonObject, key: String) = o.getValue(key).toString()

    @Test
    fun aTextIsReplacedInOneStepAndOnlyWhereItIs() {
        project()
        val before = column("类")
        val ask = """{"layer": "点", "field": "类", "find": "灰岩", "with": "石灰岩"}"""
        val look = done(run(TableActions.PREVIEW, ask))
        assertEquals(listOf("3", "3", "{}"), listOf(json(look, "asked"), json(look, "set"), json(look, "left")))
        assertEquals("""{"fid":2,"value":"石灰岩、石灰岩","old":"灰岩、灰岩"}""", look.getValue("first").jsonArray[1].toString())
        assertEquals(before, column("类"), "looking changes nothing")
        assertEquals("not-editing", failure(run(TableActions.REPLACE, ask)))
        ok(run(Editing.START, """{"layer": "点"}"""))
        ok(run(TableActions.REPLACE, ask))
        assertEquals(listOf("石灰岩", "石灰岩、石灰岩", "GK石灰岩", null, "砂岩 100% \$1"), column("类"))
        ok(run(ActionRegistry.UNDO, """{"scope": "${workspace.editing.scopeOf("点")}"}"""))
        assertEquals(before, column("类"))
        // Only where it is the whole value; and signs mean only themselves.
        ok(run(TableActions.REPLACE, ask.dropLast(1) + """, "whole": true}"""))
        ok(run(TableActions.REPLACE, """{"layer": "点", "field": "类", "find": "100% ${'$'}1", "with": "${'$'}0\\"}"""))
        ok(run(TableActions.REPLACE, """{"layer": "点", "field": "类", "find": "gk", "with": "", "ignore_case": true}"""))
        ok(run(Editing.SAVE_ALL))
        assertEquals(listOf("石灰岩", "灰岩、灰岩", "灰岩", null, "砂岩 \$0\\"), column("类"))
    }

    /** Nothing left of a value is no value; a number that would be none stays, and is said; what a field cannot take as text is refused. */
    @Test
    fun aNumberStaysANumber() {
        project()
        ok(run(Editing.START, """{"layer": "点"}"""))
        ok(run(Editing.VALUES, """{"layer": "点", "fid": 5, "values": {"深度": 105}}"""))
        val look = done(run(TableActions.PREVIEW, """{"layer": "点", "field": "深度", "find": "0.5", "with": "m"}"""))
        assertEquals(listOf("4", "0", """{"not_number":4}"""), listOf(json(look, "asked"), json(look, "set"), json(look, "left")), "105, as edited, has no 0.5 in it")
        ok(run(TableActions.REPLACE, """{"layer": "点", "field": "深度", "find": "10", "with": "7", "fids": [1, 5]}"""))
        assertEquals(listOf("7.5", "20.5", "30.5", "40.5", "75"), column("深度").map { it?.removeSuffix(".0") })
        ok(run(TableActions.REPLACE, """{"layer": "点", "field": "深度", "find": "20.5", "with": "", "whole": true}"""))
        assertEquals(null, column("深度")[1])
        done(run(Workspace.CREATE, """{"name": "别的", "language": "zh"}""").let { if (it is Outcome.Done) it else { ok(run(Editing.SAVE_ALL)); run(Workspace.CREATE, """{"name": "别的", "language": "zh"}""") } })
        done(run(Workspace.LAYER_CREATE, """{"name": "点", "template": "field-point", "language": "zh"}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": "点", "name": "采了", "type": "boolean"}"""))
        assertEquals(CalculateActions.NOT_EDITABLE, failure(run(TableActions.PREVIEW, """{"layer": "点", "field": "采了", "find": "是", "with": "否"}""")))
        assertEquals(AnalysisActions.NO_FIELD, failure(run(TableActions.PREVIEW, """{"layer": "点", "field": "没有", "find": "是", "with": "否"}""")))
    }

    /** What the filter hides is left alone when only what it shows is asked for. */
    @Test
    fun onlyWhatTheFilterShows() {
        project()
        filter("点", "深度 > 15")
        ok(run(Editing.START, """{"layer": "点"}"""))
        assertEquals("2", json(done(run(TableActions.REPLACE, """{"layer": "点", "field": "类", "find": "灰岩", "with": "白云岩", "of": "filtered"}""")), "set"))
        filter("点", "")
        assertEquals("灰岩", column("类")[0])
    }

    /** The layout is there again when the project is, follows a field that is renamed, and is in no file until something is changed. */
    @Test
    fun aLayoutIsKeptInTheProject() {
        project()
        fun look() = done(run(TableActions.LOOK, """{"layer": "点"}""")).getValue("look")
        fun tables() = workspace.current!!.data { ds -> rows(ds, "SELECT name FROM sqlite_master WHERE name = 'geocrew_layer_table'").size }
        assertEquals("{}", look().toString())
        assertEquals(0, tables(), "looking writes nothing")
        val set = """{"pinned":["类"],"hidden":["fid"],"widths":{"类":300},"totals":true,"group":"类","sorts":[{"column":"深度","ascending":false}]}"""
        ok(run(TableActions.LOOK, """{"layer": "点", "look": $set}"""))
        done(run(Workspace.OPEN, """{"name": "表"}"""))
        assertEquals(set, look().toString())
        done(run(Workspace.FIELD_RENAME, """{"layer": "点", "field": "类", "to": "岩性"}"""))
        assertEquals(set.replace("类", "岩性"), look().toString())
        done(run(Workspace.LAYER_DELETE, """{"layer": "点"}"""))
        assertTrue(workspace.current!!.data { ds -> rows(ds, "SELECT layer_id FROM geocrew_layer_table") }.isEmpty())
        assertEquals(CalculateActions.NO_LAYER, failure(run(TableActions.LOOK, """{"layer": "点"}""")))
    }
}
