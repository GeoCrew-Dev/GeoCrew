package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Several records under one feature (ADR 0026).
@RunWith(AndroidJUnit4::class)
class ChildActionsTest : AnalysisBench("children") {
    @Before
    fun register() = ChildActions(workspace).actions.forEach(registry::register)

    // 点: two saved points, D1 and D2; under them 产状 and 样品.
    private fun project() {
        done(run(Workspace.CREATE, """{"name": "一对多", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "点", "template": "field-point", "language": "zh"}"""))
        ok(run(Editing.START, """{"layer": "点"}"""))
        for (n in 1..2) ok(run(Editing.ADD, """{"layer": "点", "geometry": {"type": "Point", "coordinates": [114.$n, 30.5]}, "properties": {"点名": "D$n"}}"""))
        ok(run(Editing.SAVE_ALL))
        ok(run(ChildActions.CREATE, """{"layer": "点", "name": "产状", "kind": "attitude", "language": "zh"}"""))
        ok(run(ChildActions.CREATE, """{"layer": "点", "name": "样品", "kind": "sample", "language": "zh"}"""))
        edit()
    }

    private fun edit() = listOf("点", "产状", "样品").forEach { ok(run(Editing.START, """{"layer": "$it"}""")) }

    private fun ok(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output as? JsonObject ?: JsonObject(emptyMap())

    private fun why(o: Outcome) = assertIs<Outcome.Failed>(o, o.toString()).code

    private fun add(fid: Long, table: String, values: String) = run(ChildActions.ADD, """{"layer": "点", "fid": $fid, "table": "$table", "values": $values}""")

    // What is under point [fid], each record by its [field].
    private fun under(fid: Long, table: String, field: String): List<String?> =
        ok(run(ChildActions.LIST, """{"layer": "点", "fid": $fid}""")).getValue("tables").jsonArray.map { it.jsonObject }.single { it["table"] == JsonPrimitive(table) }
            .getValue("rows").jsonArray.map { (it.jsonObject.getValue("properties").jsonObject[field] as? JsonPrimitive)?.contentOrNull }

    private fun number(fid: Int): String? = value(features("点").single { it["id"] == JsonPrimitive(fid) || it["fid"] == JsonPrimitive(fid) }, "记录号")

    private fun views() = workspace.current!!.data { ds -> rows(ds, "SELECT name FROM sqlite_master WHERE type = 'view'").size to if (rows(ds, "SELECT name FROM sqlite_master WHERE name = 'gpkgext_relations'").isEmpty()) 0 else rows(ds, "SELECT * FROM gpkgext_relations WHERE mapping_table_name LIKE 'geocrew_children%'").size }

    @Test
    fun aPointHasSeveralOfEach() {
        project()
        assertEquals(2 to 2, views())
        ok(add(1, "产状", """{"倾向": 135, "倾角": 40}"""))
        ok(add(1, "产状", """{"倾向": 200, "倾角": 35}"""))
        ok(add(1, "样品", """{"样品编号": "Y1"}"""))
        ok(add(2, "产状", """{"倾向": 10}"""))
        assertEquals(listOf<String?>("135", "200"), under(1, "产状", "倾向"))
        assertEquals(listOf<String?>("Y1"), under(1, "样品", "样品编号"))
        ok(run(Editing.SAVE_ALL))
        assertEquals(listOf<String?>("135", "200"), under(1, "产状", "倾向"))
        assertEquals(listOf<String?>("10"), under(2, "产状", "倾向"))
        assertEquals(emptyList(), under(2, "样品", "样品编号"))
        // Another program finds the same through the relationship.
        val pairs = workspace.current!!.data { ds ->
            val view = rows(ds, "SELECT mapping_table_name AS m FROM gpkgext_relations WHERE related_table_name = '产状'").single().getValue("m")
            rows(ds, "SELECT (base_id + 0) AS b, (related_id + 0) AS r FROM \"$view\" ORDER BY 2").map { it.getValue("b")!!.toDouble().toInt() to it.getValue("r")!!.toDouble().toInt() }
        }
        assertEquals(listOf(1 to 1, 1 to 2, 2 to 3), pairs)
        // The record numbers are marked, for no form to show them.
        fun marked(layer: String) = ok(run(Workspace.LAYER_INFO, """{"layer": "$layer"}""")).getValue("fields").jsonArray.map { it.jsonObject }.filter { "number_of" in it }.map { (it.getValue("name") as JsonPrimitive).content }
        assertEquals(listOf("记录号") to listOf("所属记录号"), marked("点") to marked("产状"))
    }

    /** The first record and the point's number are one step: undone, neither is there; and a point just placed can have records before it is saved. */
    @Test
    fun theFirstRecordIsOneStepWithTheNumber() {
        project()
        ok(add(1, "产状", """{"倾向": 135}"""))
        assertTrue(number(1) != null)
        assertIs<Outcome.Done>(run(ActionRegistry.UNDO, """{"scope": "${Workspace.PROJECT_SCOPE}"}"""))
        assertNull(number(1))
        assertEquals(emptyList(), under(1, "产状", "倾向"))
        assertIs<Outcome.Done>(run(ActionRegistry.REDO, """{"scope": "${Workspace.PROJECT_SCOPE}"}"""))
        assertEquals(listOf<String?>("135"), under(1, "产状", "倾向"))

        val new = (ok(run(Editing.ADD, """{"layer": "点", "geometry": {"type": "Point", "coordinates": [114.3, 30.5]}, "properties": {"点名": "D3"}}""")).getValue("fid") as JsonPrimitive).content.toLong()
        assertTrue(new < 0)
        ok(add(new, "产状", """{"倾向": 77}"""))
        assertEquals(listOf<String?>("77"), under(new, "产状", "倾向"))
        ok(run(Editing.SAVE_ALL))
        assertEquals(listOf<String?>("77"), under(3, "产状", "倾向"))
        assertNotEquals(number(1), number(3))
    }

    @Test
    fun aPointGoesWithItsRecordsAndComesBackWithThem() {
        project()
        for (d in listOf(1, 2)) ok(add(1, "产状", """{"倾向": $d}"""))
        ok(add(2, "产状", """{"倾向": 9}"""))
        ok(run(Editing.SAVE_ALL))
        ok(add(1, "产状", """{"倾向": 3}"""))
        assertEquals(JsonPrimitive(3), ok(run(ChildActions.DELETE, """{"layer": "点", "fids": [1]}"""))["records"])
        assertEquals(listOf<String?>("9"), features("产状").map { value(it, "倾向") })
        assertIs<Outcome.Done>(run(ActionRegistry.UNDO, """{"scope": "${Workspace.PROJECT_SCOPE}"}"""))
        assertEquals(listOf<String?>("1", "2", "3"), under(1, "产状", "倾向"))
        assertEquals(ChildActions.NOT_FOUND, why(run(ChildActions.DELETE, """{"layer": "点", "fids": [1, 99]}""")))
        assertEquals(4, features("产状").size)
    }

    /** Names change and layers go: the relation holds by ids, and the view for other programs is never in the way. */
    @Test
    fun namesChangeAndLayersGo() {
        project()
        ok(add(1, "产状", """{"倾向": 135}"""))
        ok(run(Editing.SAVE_ALL))
        done(run(Workspace.LAYER_RENAME, """{"layer": "产状", "to": "产 状"}"""))
        done(run(Workspace.LAYER_RENAME, """{"layer": "点", "to": "露头"}"""))
        done(run(Workspace.FIELD_RENAME, """{"layer": "露头", "field": "记录号", "to": "编码"}"""))
        done(run(Workspace.FIELD_DELETE, """{"layer": "产 状", "field": "描述"}"""))
        assertEquals(2 to 2, views())
        val listed = ok(run(ChildActions.LIST, """{"layer": "露头", "fid": 1}""")).getValue("tables").jsonArray.map { it.jsonObject }
        assertEquals(setOf("产 状", "样品"), listed.map { (it.getValue("table") as JsonPrimitive).content }.toSet())
        assertEquals(1, listed.sumOf { it.getValue("rows").jsonArray.size })
        done(run(Workspace.LAYER_DELETE, """{"layer": "样品"}"""))
        assertEquals(1 to 1, views())
        // The records' table goes on by itself when the points are gone.
        done(run(Workspace.LAYER_DELETE, """{"layer": "露头"}"""))
        assertEquals(0 to 0, views())
        assertEquals(1, features("产 状").size)
    }

    @Test
    fun whatCannotBeIsRefused() {
        project()
        assertEquals(ChildActions.NESTED, why(run(ChildActions.CREATE, """{"layer": "产状", "name": "照片", "kind": "note"}""")))
        assertEquals(ChildActions.NO_TABLE, why(add(1, "点", "{}")))
        assertEquals(ChildActions.NOT_FOUND, why(add(99, "产状", "{}")))
        workspace.notMine = { _, _ -> setOf(1L) }
        assertEquals(ChildActions.PARENT_READ_ONLY, why(add(1, "产状", "{}")))
        assertEquals(emptyList(), features("产状"))
        ok(add(2, "产状", "{}"))
        ok(run(Editing.STOP, """{"layer": "样品"}"""))
        assertEquals("not-editing", why(add(2, "样品", "{}")))
        assertEquals("unsaved", why(run(ChildActions.CREATE, """{"layer": "点", "name": "照片", "kind": "note"}""")))
    }
}
