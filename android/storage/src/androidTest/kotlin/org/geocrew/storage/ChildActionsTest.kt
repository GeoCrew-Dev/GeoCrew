package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
import org.geocrew.nativelib.VectorDataset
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

    // D1 with two attitudes and a sample, D2 with an attitude, and an attitude that is of no point.
    private fun filled() {
        project()
        ok(add(1, "产状", """{"倾向": 135}"""))
        ok(add(1, "产状", """{"倾向": 200}"""))
        ok(add(2, "产状", """{"倾向": 10}"""))
        ok(add(1, "样品", """{"样品编号": "Y1"}"""))
        ok(run(Editing.ADD, """{"layer": "产状", "properties": {"倾向": 77}}"""))
        ok(run(Editing.SAVE_ALL))
    }

    private fun owners(): Map<String, String?> {
        val said = ok(run(ChildActions.OWNERS, """{"layer": "产状"}"""))
        assertEquals(JsonPrimitive("点"), said["of"])
        return said.getValue("rows").jsonObject.mapValues { (_, o) -> (o.jsonObject["name"] as? JsonPrimitive)?.content ?: o.jsonObject["fid"]?.let { "#$it" } }
    }

    /** Whose each record is, as edited: a point renamed, given a new record, or deleted by itself and not saved yet. */
    @Test
    fun aTableSaysWhoseItsRowsAre() {
        filled()
        assertEquals(mapOf<String, String?>("1" to "D1", "2" to "D1", "3" to "D2"), owners())
        ok(run(Editing.VALUES, """{"layer": "点", "fid": 1, "values": {"点名": "D01"}}"""))
        fun fidOf(o: Outcome) = ok(o).getValue("fid").toString()
        val second = fidOf(add(2, "产状", """{"倾向": 11}"""))
        val new = (ok(run(Editing.ADD, """{"layer": "点", "geometry": {"type": "Point", "coordinates": [114.3, 30.5]}, "properties": {}}""")).getValue("fid") as JsonPrimitive).content
        val third = fidOf(add(new.toLong(), "产状", """{"倾向": 12}"""))
        ok(run(Editing.DELETE, """{"layer": "产状", "fid": 2}"""))
        assertEquals(mapOf("1" to "D01", "3" to "D2", second to "D2", third to "#$new"), owners())
        ok(run(Editing.DELETE, """{"layer": "点", "fid": 1}"""))
        assertEquals(null, owners()["1"])
        assertTrue("1" in owners())
        // A layer that holds no records says so.
        assertEquals(kotlinx.serialization.json.JsonNull, ok(run(ChildActions.OWNERS, """{"layer": "点"}"""))["of"])
        // How many are under several at once.
        ok(run(Editing.DISCARD_ALL))
        val counted = ok(run(ChildActions.LIST, """{"layer": "点", "fids": [1, 2]}""")).getValue("tables").jsonArray.map { it.jsonObject }
        assertEquals(mapOf("产状" to "3", "样品" to "1"), counted.associate { (it.getValue("table") as JsonPrimitive).content to it.getValue("count").toString() })
    }

    /** A record's photo is put in with it. */
    @Test
    fun aRecordHasPhotos() {
        project()
        val hash = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
        AttachmentActions(workspace, outside).actions.forEach { if (registry.specs().none { a -> a.id == it.spec.id }) registry.register(it) }
        fun photos(fid: String) = ok(run(AttachmentActions.LIST, """{"layer": "样品", "fid": $fid}""")).getValue("attachments").jsonArray.size
        val fid = ok(run(ChildActions.ADD, """{"layer": "点", "fid": 1, "table": "样品", "values": {"样品编号": "Y1"}, "attachments": [{"file": "$hash", "type": "image/jpeg", "size": 12, "name": "Y1.jpg"}]}""")).getValue("fid").toString()
        assertEquals(1, photos(fid))
        ok(run(Editing.SAVE_ALL))
        assertEquals(1, photos("1"))
    }

    private fun export(params: String) = File((ok(run(Workspace.EXPORT, params)).getValue("path") as JsonPrimitive).content)

    /** In an export each record says whose it is by name, and in a GeoPackage of the points their records come along, tied to them. */
    @Test
    fun anExportSaysWhoseEachRecordIs() {
        filled()
        val csv = export("""{"format": "csv", "layer": "产状"}""").readLines().map { it.trim('\uFEFF').split(',').map { c -> c.trim('"') } }
        val (whose, dip) = listOf("点", "倾向").map(csv.first()::indexOf)
        assertEquals(listOf("D1" to "135", "D1" to "200", "D2" to "10", "" to "77"), csv.drop(1).map { it[whose] to it[dip] })

        fun pairs(ds: VectorDataset): Set<Pair<String?, String?>> {
            val r = rows(ds, "SELECT * FROM gpkgext_relations WHERE related_table_name = '产状'").single()
            assertEquals("点" to "attributes", r["base_table_name"] to r["relation_name"])
            return rows(ds, "SELECT p.\"点名\" AS a, c.\"倾向\" AS b FROM \"${r["mapping_table_name"]}\" m JOIN \"点\" p ON p.fid = m.base_id JOIN \"产状\" c ON c.fid = m.related_id").map { it["a"] to it["b"] }.toSet()
        }
        VectorDataset.open(export("""{"format": "gpkg", "layer": "点"}""").path, update = false).use { ds ->
            assertEquals(setOf("点", "产状", "样品"), ds.layers.filterNot { it.startsWith("geocrew_") }.toSet())
            assertEquals(setOf<Pair<String?, String?>>("D1" to "135", "D1" to "200", "D2" to "10"), pairs(ds))
        }
        // Only what goes with the points picked: nothing of the others' is left in the file.
        val one = export("""{"format": "gpkg", "layer": "点", "fids": [2]}""")
        VectorDataset.open(one.path, update = false).use { ds ->
            assertEquals(setOf<Pair<String?, String?>>("D2" to "10"), pairs(ds))
            assertEquals(1 to 0, rows(ds, "SELECT * FROM \"产状\"").size to rows(ds, "SELECT * FROM \"样品\"").size)
        }
        assertFalse(one.readBytes().toString(Charsets.UTF_8).contains("Y1"))
        // A whole project's is the project: with the tie, and with no column more.
        VectorDataset.open(export("""{"format": "gpkg"}""").path, update = false).use { ds ->
            assertEquals(3, pairs(ds).size)
            assertFalse("点" in rows(ds, "SELECT name FROM pragma_table_info('产状')").map { it["name"] })
        }
        // The project itself is as it was.
        assertFalse(ok(run(Workspace.LAYER_INFO, """{"layer": "产状"}""")).toString().contains("\"name\":\"点\""))
    }

    /** What the filter hides, or is out of view, stays here with its records. */
    @Test
    fun recordsGoWhereTheirPointGoes() {
        filled()
        filter("点", "\"点名\" = 'D2'")
        fun left(params: String) = VectorDataset.open(export(params).path, update = false).use { ds -> rows(ds, "SELECT \"倾向\" AS d FROM \"产状\" ORDER BY fid").map { it["d"] } }
        assertEquals(listOf<String?>("10", "77"), left("""{"format": "gpkg"}"""))
        done(run(Workspace.LAYER_FILTER, """{"layer": "点", "filter": ""}"""))
        // D1 is at 114.1, D2 at 114.2; what is of no point has no place.
        assertEquals(listOf<String?>("135", "200"), left("""{"format": "gpkg", "view": [114.05, 30.4, 114.15, 30.6]}"""))
        val csv = export("""{"format": "csv", "layer": "产状", "view": [114.15, 30.4, 114.25, 30.6]}""").readLines()
        assertEquals(2, csv.size, csv.toString())
    }

    /** The fields that tell whose the records are stay while there are any; and a table that cannot be made leaves no field behind. */
    @Test
    fun theRecordNumbersAreNotLostByMistake() {
        project()
        ok(run(Editing.DISCARD_ALL))
        assertEquals(ChildActions.HELD, why(run(Workspace.FIELD_DELETE, """{"layer": "点", "field": "记录号"}""")))
        assertEquals(ChildActions.HELD, why(run(Workspace.FIELD_DELETE, """{"layer": "产状", "field": "所属记录号"}""")))
        for (table in listOf("产状", "样品")) done(run(Workspace.LAYER_DELETE, """{"layer": "$table"}"""))
        // With none under it any more it is a field like any other; left there, with nothing in it, the next table takes it.
        ok(run(ChildActions.CREATE, """{"layer": "点", "name": "记事", "kind": "note", "language": "zh"}"""))
        fun numbers() = workspace.current!!.target("点").store.fields.count { it.name.startsWith("记录号") }
        assertEquals(1, numbers())
        done(run(Workspace.LAYER_DELETE, """{"layer": "记事"}"""))
        done(run(Workspace.FIELD_DELETE, """{"layer": "点", "field": "记录号"}"""))
        assertIs<Outcome.Failed>(run(ChildActions.CREATE, """{"layer": "点", "name": "点", "kind": "note", "language": "zh"}"""))
        assertEquals(0, numbers())
    }

    /** Ten thousand points, being edited: one's records are added and many deleted without the layer being read for each. */
    @Test
    fun manyPointsDoNotMakeItSlow() {
        project()
        ok(run(Editing.DISCARD_ALL))
        workspace.current!!.data { ds ->
            ds.sql("INSERT INTO \"点\" (\"点名\", \"记录号\") WITH RECURSIVE n(i) AS (SELECT 3 UNION ALL SELECT i + 1 FROM n WHERE i < 10000) SELECT 'D' || i, 'k' || i FROM n")
            ds.sql("INSERT INTO \"产状\" (\"倾向\", \"所属记录号\") SELECT 1, \"记录号\" FROM \"点\" WHERE \"记录号\" IS NOT NULL")
        }
        val from = System.nanoTime()
        ok(add(5, "产状", """{"倾向": 135}"""))
        val some = (3..402).joinToString()
        assertEquals(JsonPrimitive(401), ok(run(ChildActions.DELETE, """{"layer": "点", "fids": [$some]}"""))["records"])
        val seconds = (System.nanoTime() - from) / 1e9
        assertTrue(seconds < 20, "$seconds s; reading the layer for each point took over a minute")
    }
}
