package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.charset.Charset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.junit.Before
import org.junit.runner.RunWith

// Tables without shapes: brought in, looked at, changed, filtered, written out and joined to a layer (ADR 0004).
@RunWith(AndroidJUnit4::class)
class TableImportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-tables")
    private val journals = File(context.noBackupFilesDir, "journals-tables")
    private val online = File(context.noBackupFilesDir, "online-tables")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        for (f in listOf(root, journals, online)) f.deleteRecursively()
        root.mkdirs()
        workspace = Workspace(Projects(root, journals, online = online))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            ImportActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
            AnalysisActions(workspace).actions.forEach(::register)
        }
        done(run(Workspace.CREATE, """{"name": "表格", "language": "zh"}"""))
    }

    @AfterTest
    fun tearDown() {
        runBlocking { registry.invoke(Caller.USER, Workspace.CLOSE, JsonObject(emptyMap())) }
        for (f in listOf(root, journals, online)) f.deleteRecursively()
    }

    private fun run(action: String, params: String): Outcome = runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output as? JsonObject ?: JsonObject(emptyMap())

    private fun code(o: Outcome) = assertIs<Outcome.Failed>(o, o.toString()).code

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun csv(name: String, text: String, charset: Charset = Charsets.UTF_8) = File(root, name).apply { writeBytes(text.toByteArray(charset)) }

    private fun import(file: File) = run(ImportActions.IMPORT, """{"path": ${JsonPrimitive(file.path)}}""")

    private fun rows(layer: String, filtered: Boolean = false) =
        done(run(Workspace.FEATURES, """{"layer": "$layer", "filtered": $filtered}""")).getValue("features").jsonArray.map { it.jsonObject }

    private fun values(layer: String, field: String) = rows(layer).map { (it["properties"] as JsonObject).text(field) }

    private val assays = "样品编号,岩性,品位,日期,fid\n007,灰岩,1.5,2026-12-01,3\n008,\"砂岩,细粒\",,2026-12-02,3\n010,,0.25,,4\n"

    @Test
    fun aCsvFromExcelBecomesATable() {
        val file = csv("化验.csv", assays, Charset.forName("GBK"))
        val looked = done(run(ImportActions.TABLES, """{"path": ${JsonPrimitive(file.path)}}""")).getValue("tables").jsonArray.single().jsonObject
        assertEquals(listOf("化验", "3", "5"), listOf("name", "features", "columns").map { looked.text(it) })
        assertEquals("3", done(import(file)).text(ImportActions.ROWS))
        val project = workspace.current!!
        val layer = project.layers.single { it.name == "化验" }
        assertEquals(NO_SHAPES, layer.geometry)
        assertEquals("化验.csv", project.source("化验"))
        // 007 is a name, not a number; a column called like the layer's own ids takes a number.
        assertEquals(listOf("样品编号" to "string", "岩性" to "string", "品位" to "real", "日期" to "date", "fid 2" to "integer"), project.layerInfoFields("化验").map { it.first to it.second })
        assertEquals(listOf("007", "008", "010"), values("化验", "样品编号"))
        assertEquals(listOf("灰岩", "砂岩,细粒", null), values("化验", "岩性"))
        assertEquals(listOf(1.5, null, 0.25), values("化验", "品位").map { it?.toDouble() })
        assertTrue(rows("化验").all { it["geometry"] == JsonNull || it["geometry"] == null })
        // The team's workspace takes it as the table it is (protocol v1 7.1).
        assertEquals("None", ProjectSync.specs(project).single { it.name == "化验" }.geometryType)
        // There after the project is opened again.
        done(run(Workspace.CLOSE, "{}"))
        done(run(Workspace.OPEN, """{"name": "表格"}"""))
        assertEquals(NO_SHAPES, workspace.current!!.layers.single { it.name == "化验" }.geometry)
    }

    @Test
    fun aTableIsChangedFilteredCopiedAndWrittenOut() {
        done(import(csv("化验.csv", assays)))
        done(run("layer.edit.start", """{"layer": "化验"}"""))
        done(run("feature.add", """{"layer": "化验", "properties": {"样品编号": "011", "品位": 2.5}}"""))
        val first = rows("化验").first().text("id")
        done(run("feature.values", """{"layer": "化验", "fid": $first, "values": {"岩性": "白云岩"}}"""))
        done(run("edits.save", "{}"))
        assertEquals(listOf("白云岩", "砂岩,细粒", null, null), values("化验", "岩性"))
        done(run(Workspace.LAYER_FILTER, """{"layer": "化验", "filter": "\"品位\" > 1"}"""))
        assertEquals(2, rows("化验", filtered = true).size)
        done(run(Workspace.LAYER_FILTER, """{"layer": "化验", "filter": ""}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "空表", "like": "化验", "language": "zh"}"""))
        assertEquals(NO_SHAPES, workspace.current!!.layers.single { it.name == "空表" }.geometry)
        val out = File(done(run(Workspace.EXPORT, """{"format": "csv", "layer": "化验", "language": "zh"}""")).text("path")!!)
        val lines = out.readText().removePrefix("\uFEFF").trim().lines()
        assertEquals("样品编号,岩性,品位,日期", lines.first().replace("\"", "").substringBefore(",fid"))
        assertEquals(5, lines.size)
        // What was written out comes back the same.
        done(run(ImportActions.IMPORT, """{"path": ${JsonPrimitive(out.path)}}"""))
        assertEquals(listOf("007", "008", "010", "011"), values(workspace.current!!.layers.first().name, "样品编号"))
        done(run(Workspace.EXPORT, """{"format": "gpkg", "language": "zh"}"""))
        done(run(Workspace.EXPORT, """{"format": "xlsx", "layer": "化验", "language": "zh"}"""))
    }

    @Test
    fun aTableJoinsALayerByItsField() {
        done(run(Workspace.LAYER_CREATE, """{"name": "采样点", "template": "field-point", "language": "zh"}"""))
        done(run("layer.edit.start", """{"layer": "采样点"}"""))
        for (name in listOf("008", "099")) done(run("feature.add", """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [110.5, 30.5]}, "properties": {"点名": "$name"}}"""))
        done(run("edits.save", "{}"))
        done(import(csv("化验.csv", assays)))
        done(run(AnalysisActions.FIELD_JOIN, """{"layer": "采样点", "field": "点名", "other": "化验", "other_field": "样品编号", "name": "连好的"}"""))
        val joined = rows("连好的")
        assertEquals(listOf("砂岩,细粒", null), joined.map { (it["properties"] as JsonObject).entries.single { (k, _) -> k.endsWith("岩性") }.value.let { v -> (v as? JsonPrimitive)?.contentOrNull } })
        assertTrue(joined.all { it["geometry"] is JsonObject })
    }

    /** The file is opened again to know a new table: what is being edited in another layer goes on, saves, and is read anew. */
    @Test
    fun editsGoOnWhileATableComesIn() {
        val layer = "野外点"
        done(run(Workspace.LAYER_CREATE, """{"name": "$layer", "language": "zh"}"""))
        done(run(Editing.START, """{"layer": "$layer"}"""))
        fun add(name: String) = done(run(Editing.ADD, """{"layer": "$layer", "geometry": {"type": "Point", "coordinates": [108.7, 34.0]}, "properties": {"点名": "$name"}}"""))
        add("D001")
        val before = done(run(Workspace.FEATURES, """{"layer": "$layer"}""")).text("revision")
        done(import(csv("化验.csv", assays)))
        assertEquals(listOf<String?>("D001"), values(layer, "点名"))
        add("D002")
        done(run(Editing.SAVE, """{"layer": "$layer"}"""))
        assertEquals(listOf<String?>("D001", "D002"), values(layer, "点名"))
        assertEquals(3, rows("化验").size)
        assertTrue(before != done(run(Workspace.FEATURES, """{"layer": "$layer"}""")).text("revision"))
    }

    /** A CSV with shapes in it is what it was before: a layer with a place on the map. */
    @Test
    fun aCsvWithShapesIsNoTable() {
        val file = csv("界线.csv", "WKT,名称\n\"LINESTRING (110 30,111 31)\",F1\n")
        assertEquals(0, done(run(ImportActions.TABLES, """{"path": ${JsonPrimitive(file.path)}}""")).getValue("tables").jsonArray.size)
        assertEquals(ImportActions.NOT_TABLE, code(import(csv("空.csv", "名称,岩性\n"))))
        assertEquals(ImportActions.OLD_EXCEL, code(import(csv("旧.xls", "x"))))
        assertEquals(ImportActions.NOT_FOUND, code(run(ImportActions.IMPORT, """{"path": ${JsonPrimitive(csv("化验.csv", assays).path)}, "layers": ["没有"]}""")))
        assertNull(workspace.current!!.layers.firstOrNull { it.name == "化验" })
    }
}
