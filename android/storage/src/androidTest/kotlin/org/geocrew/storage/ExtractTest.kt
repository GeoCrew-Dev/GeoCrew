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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Attachment
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.sync.Level
import org.geocrew.core.sync.MyAccess
import org.geocrew.core.sync.Workspace as Rules
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Features of a layer saved as a layer of their own: by a condition, by the layer's filter, or picked by hand (analysis.extract).
@RunWith(AndroidJUnit4::class)
class ExtractTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-extract")
    private val online = File(context.noBackupFilesDir, "online-extract")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        for (folder in listOf(root, online)) folder.deleteRecursively()
        workspace = Workspace(Projects(root, File(context.noBackupFilesDir, "journals-extract").apply { deleteRecursively() }, online))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            AnalysisActions(workspace).actions.forEach(::register)
            AttachmentActions(workspace, root).actions.forEach(::register)
        }
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output as? JsonObject ?: JsonObject(emptyMap())

    private fun failure(o: Outcome): String = assertIs<Outcome.Failed>(o, o.toString()).code

    private fun json(s: String) = JsonPrimitive(s).toString()

    private fun extract(more: String, layer: String = LAYER): Outcome = run(AnalysisActions.EXTRACT, """{"layer": ${json(layer)}$more}""")

    private fun names(): List<String> = workspace.current!!.layers.map { it.name }

    private fun features(layer: String): List<JsonObject> =
        done(run(Workspace.FEATURES, """{"layer": ${json(layer)}}""")).getValue("features").jsonArray.map { it.jsonObject }

    // Each feature of [layer]: its shape and values, by the value of 样号 (编号 in a team's).
    private fun held(layer: String, key: String = "样\"号"): Map<String, Pair<String, String>> = features(layer).associate { f ->
        val p = f.getValue("properties").jsonObject
        p.getValue(key).jsonPrimitive.content to (f["geometry"].toString() to p.toString())
    }

    private fun fid(layer: String, name: String): Long =
        features(layer).single { it.getValue("properties").jsonObject.getValue("样\"号").jsonPrimitive.content == name }.getValue("id").jsonPrimitive.long

    private fun attachments(layer: String, fid: Long) =
        done(run(AttachmentActions.LIST, """{"layer": ${json(layer)}, "fid": $fid}""")).getValue("attachments").jsonArray.map { it.jsonObject }

    /*
     * A layer of areas with untidy ones: B1 has a hole, B2 is in two parts, B3 has no shape, B4 is a ring of 3000 corners;
     * depths of 0.0001, -3 and none; one kind is empty and one is a text with a quote in it. B1 has two files, B4 one of
     * the same and B2 none. By hand: 灰岩 are B1 and B3; not 灰岩, the empty one with them, are B2 and B4.
     */
    private fun project() {
        done(run(Workspace.CREATE, """{"name": "提取", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": ${json(LAYER)}, "language": "zh", "template": "field-polygon"}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": ${json(LAYER)}, "name": ${json("样\"号")}, "type": "string"}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": ${json(LAYER)}, "name": "岩性", "type": "string"}"""))
        done(run(Workspace.FIELD_OPTIONS, """{"layer": ${json(LAYER)}, "field": "岩性", "options": ["灰岩", "页'岩", "页岩"]}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": ${json(LAYER)}, "name": "深度", "type": "real"}"""))
        done(run(Workspace.LAYER_STYLE, """{"layer": ${json(LAYER)}, "style": {"color": "#e53935", "size": 9}}"""))
        val a = file("一.txt", "第一个文件")
        val b = file("二.txt", "第二个文件")
        val corners = (0 until 3000).map { i -> 2 * Math.PI * i / 3000 }.map { t -> "[${114.5 + 0.01 * Math.cos(t)}, ${30.5 + 0.01 * Math.sin(t)}]" }
        done(run(Editing.START, """{"layer": ${json(LAYER)}}"""))
        fun add(name: String, kind: String?, depth: String?, shape: String?, files: List<String>) = done(
            run(
                Editing.ADD,
                """{"layer": ${json(LAYER)}, ${shape?.let { "\"geometry\": $it, " }.orEmpty()}"properties": {${json("样\"号")}: "$name"""" +
                    """${kind?.let { ", \"岩性\": ${json(it)}" }.orEmpty()}${depth?.let { ", \"深度\": $it" }.orEmpty()}}, "attachments": [${files.joinToString()}]}""",
            ),
        )
        add("B1", "灰岩", "0.0001", """{"type": "Polygon", "coordinates": [${square(114.0, 1.0)}, ${square(114.2, 0.3, 30.1)}]}""", listOf(a, b))
        add("B2", "页'岩", "-3", """{"type": "MultiPolygon", "coordinates": [[${square(115.5, 0.1)}], [${square(116.0, 0.2)}]]}""", emptyList())
        add("B3", "灰岩", null, null, emptyList())
        add("B4", null, "12", """{"type": "Polygon", "coordinates": [[${(corners + corners.first()).joinToString()}]]}""", listOf(a))
        done(run(Editing.SAVE_ALL))
        done(run(Editing.STOP, """{"layer": ${json(LAYER)}}"""))
    }

    private fun square(x: Double, side: Double, y: Double = 30.0) = "[[$x, $y], [${x + side}, $y], [${x + side}, ${y + side}], [$x, ${y + side}], [$x, $y]]"

    private fun file(name: String, text: String): String {
        val f = File(context.cacheDir, name).apply { writeText(text) }
        return done(run(AttachmentActions.IMPORT, """{"path": ${json(f.path)}}""")).toString()
    }

    @Test
    fun whatMeetsTheConditionIsALayerMadeAlikeWithItsPhotosKeptOnce() {
        project()
        val before = held(LAYER)
        val files = File(root, "工程/提取/附件").listFiles()!!.map { it.name }.sorted()
        val made = done(extract(""", "filter": "\"岩性\" = '灰岩'", "name": "灰岩""""))
        assertEquals("灰岩", made.getValue(ToolResult.LAYER).jsonPrimitive.content)
        assertEquals(0, made.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
        assertNull(made[ToolResult.SAVED_ONLY])
        assertEquals(before.filterKeys { it in setOf("B1", "B3") }, held("灰岩"), "their shapes and values to the letter")

        // Made alike: fields with their list, CRS, kind of shape and look.
        fun about(layer: String) = done(run(Workspace.LAYER_INFO, """{"layer": ${json(layer)}}""")).getValue("fields")
        assertEquals(about(LAYER), about("灰岩"))
        val listed = made.getValue("layers").jsonArray.map { it.jsonObject }.associateBy { it.getValue("name").jsonPrimitive.content }
        for (key in listOf("srs", "geometry", "style")) assertEquals(listed.getValue(LAYER)[key], listed.getValue("灰岩")[key], key)

        // Both files of B1, in their order, as attachments of their own; no file is there twice.
        val old = attachments(LAYER, fid(LAYER, "B1"))
        val new = attachments("灰岩", fid("灰岩", "B1"))
        for (key in listOf("name", "file", "type", "size")) assertEquals(old.map { it[key] }, new.map { it[key] }, key)
        assertEquals(listOf("一.txt", "二.txt"), new.map { it.getValue("name").jsonPrimitive.content })
        assertTrue(old.map { it["id"] }.intersect(new.map { it["id"] }.toSet()).isEmpty(), "each has its own")
        assertEquals(emptyList(), attachments("灰岩", fid("灰岩", "B3")))
        assertEquals(files, File(root, "工程/提取/附件").listFiles()!!.map { it.name }.sorted())

        // The first layer is as it was, and stays so with its photos when the new one goes.
        assertEquals(before, held(LAYER))
        done(run(Workspace.LAYER_DELETE, """{"layer": "灰岩"}"""))
        assertEquals(old, attachments(LAYER, fid(LAYER, "B1")))
        assertEquals(listOf(LAYER), names())
    }

    @Test
    fun theFilterThePickedAndTheConditionEachNarrowItDown() {
        project()
        // Not 灰岩, what is empty with it; then of those what the layer's own filter shows (a number below, no number not).
        val not = "(\"岩性\" IS NULL OR \"岩性\" <> '灰岩')"
        assertEquals(setOf("B2", "B4"), held(done(extract(""", "filter": ${json(not)}, "name": "不是灰岩"""")).getValue(ToolResult.LAYER).jsonPrimitive.content).keys)
        done(run(Workspace.LAYER_FILTER, """{"layer": ${json(LAYER)}, "filter": "\"深度\" < 5"}"""))
        assertEquals(setOf("B2"), held(done(extract(""", "filter": ${json(not)}, "name": "浅的"""")).getValue(ToolResult.LAYER).jsonPrimitive.content).keys)
        // As the layer's menu runs it: its own filter for the condition. The new layer has none.
        assertEquals(setOf("B1", "B2"), held(done(extract(""", "filter": "\"深度\" < 5", "name": "筛出的"""")).getValue(ToolResult.LAYER).jsonPrimitive.content).keys)
        assertNull(LayerFilters.of(workspace.current!!, "筛出的"))
        // As the table runs it: rows picked, one of them twice; with no name it has the layer's.
        val b1 = fid(LAYER, "B1")
        val picked = done(extract(""", "fids": [$b1, ${fid(LAYER, "B2")}, $b1]""")).getValue(ToolResult.LAYER).jsonPrimitive.content
        assertEquals("${LAYER}_extract", picked)
        assertEquals(setOf("B1", "B2"), held(picked).keys)
        // A name taken is numbered; a field's name with a quote in it is one all the same.
        val quoted = done(extract(""", "filter": ${json("\"样\"\"号\" = 'B1'")}, "name": "浅的"""")).getValue(ToolResult.LAYER).jsonPrimitive.content
        assertNotEquals("浅的", quoted)
        assertEquals(setOf("B1"), held(quoted).keys)
    }

    @Test
    fun nothingIsMadeWhenNothingCanBeTakenAndEachReasonHasItsCode() {
        project()
        val before = names()
        fun refused(code: String, more: String, layer: String = LAYER) {
            assertEquals(code, failure(extract(more, layer)), more)
            assertEquals(before, names(), "$code: nothing is made")
        }
        refused(AnalysisActions.NO_CONDITION, "")
        refused(AnalysisActions.NO_CONDITION, """, "filter": "  """")
        refused(AnalysisActions.NONE_MEET, """, "filter": "\"深度\" > 1000"""")
        refused(AnalysisActions.NONE_MEET, """, "filter": "\"岩性\" = '页岩'", "fids": [${fid(LAYER, "B1")}]""")
        // SQLite would read the first as a piece of text and find every feature.
        refused(AnalysisActions.EXPRESSION_FIELD, """, "filter": ${json("\"岩 性\" <> ''")}""")
        for (bad in listOf("岩石 = '灰岩'", "\"深度\" >", "1 = 1; DROP TABLE x", "(\"深度\" > 1")) refused(AnalysisActions.BAD_CONDITION, """, "filter": ${json(bad)}""")
        refused(AnalysisActions.NONE_SAVED, """, "fids": [987654]""")
        refused(AnalysisActions.NONE_SAVED, """, "fids": []""")
        refused(AnalysisActions.NO_LAYER, """, "filter": "1 = 1"""", layer = "没有这个")
        assertEquals(4, features(LAYER).size)
        // And the next one runs.
        assertEquals(1, held(done(extract(""", "filter": "\"深度\" = 12"""")).getValue(ToolResult.LAYER).jsonPrimitive.content).size)
    }

    @Test
    fun aLayerWithUnsavedEditsGivesWhatWasSavedAndSaysSo() {
        project()
        val saved = held(LAYER)
        val b1 = fid(LAYER, "B1")
        val b3 = fid(LAYER, "B3")
        done(run(Editing.START, """{"layer": ${json(LAYER)}}"""))
        done(run(Editing.VALUES, """{"layer": ${json(LAYER)}, "fid": $b1, "values": {"岩性": "页岩", "深度": 77}}"""))
        done(run(Editing.DELETE, """{"layer": ${json(LAYER)}, "fid": $b3}"""))
        val added = done(run(Editing.ADD, """{"layer": ${json(LAYER)}, "properties": {${json("样\"号")}: "B5", "岩性": "灰岩"}}""")).getValue("fid").jsonPrimitive.long
        val edited = held(LAYER)

        val made = done(extract(""", "filter": "\"岩性\" = '灰岩'", "name": "保存过的灰岩""""))
        assertEquals(JsonPrimitive(true), made[ToolResult.SAVED_ONLY])
        assertEquals(saved.filterKeys { it in setOf("B1", "B3") }, held("保存过的灰岩"))
        // Picked in the table: one changed and one new, which was never saved.
        val picked = done(extract(""", "fids": [$b1, $added], "name": "选的""""))
        assertEquals(JsonPrimitive(true), picked[ToolResult.SAVED_ONLY])
        assertEquals(saved.filterKeys { it == "B1" }, held("选的"))
        assertEquals(AnalysisActions.NONE_SAVED, failure(extract(""", "fids": [$added]""")))
        // The edits are still there to save.
        assertEquals(edited, held(LAYER))
        done(run(Editing.SAVE_ALL))
        assertEquals(setOf("B1", "B2", "B4", "B5"), held(LAYER).keys)
    }

    // A team's project in the app's files, as KeepingTest makes one: D1 is this member's and D2 and D3 others', all sent; D4 is made here and still to send.
    private fun teamProject(): String {
        assertTrue(workspace.createAndOpen("在线", "zh", online = true) is ActionResult.Done)
        done(run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}"""))
        val project = checkNotNull(workspace.current)
        project.data { Outbox.ensureRows(it) }
        project.link("w1")
        done(run(Editing.START, """{"layer": "野外点"}"""))
        fun add(name: String) = done(run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.1, 30.6]}, "properties": {"点名": "$name"}}"""))
        for (name in listOf("D1", "D2", "D3")) add(name)
        done(run(Editing.SAVE, """{"layer": "野外点"}"""))
        project.data { ds ->
            ds.sql("DELETE FROM ${ProjectFormat.OUTBOX_TABLE}")
            ds.sql("UPDATE ${ProjectFormat.ROWS_TABLE} SET owner = 'other', seq = 7")
            val d1 = rows(ds, "SELECT (fid + 0) AS f FROM 野外点 WHERE 点名 = 'D1'").single()["f"]
            ds.sql("UPDATE ${ProjectFormat.ROWS_TABLE} SET owner = 'me' WHERE fid = $d1")
        }
        add("D4")
        done(run(Editing.SAVE, """{"layer": "野外点"}"""))
        return project.layers.single { it.name == "野外点" }.id
    }

    @Test
    fun inATeamsOnlineProjectOnlyWhatMayStayIsTaken() {
        val layer = teamProject()
        fun rules(level: Level) {
            val access = MyAccess(1, false, mapOf(Rules.KEEP_ROWS to level), mapOf(layer to mapOf(Rules.KEEP_ROWS to level)))
            workspace.current!!.data { Keeping.record(it, "me", access, 3, System.currentTimeMillis()) }
        }
        fun run(more: String) = extract(more, layer = "野外点")
        fun points(o: Outcome) = held(done(o).getValue(ToolResult.LAYER).jsonPrimitive.content, "点名").keys
        val all = """, "filter": "\"点名\" LIKE 'D%'""""
        assertEquals(AnalysisActions.NOT_KEPT, failure(run(all)), "with no rules known, nothing stays")
        rules(Level.NONE)
        assertEquals(AnalysisActions.NOT_KEPT, failure(run(all)))
        for (level in listOf(Level.OWN, Level.TEAM)) {
            rules(level)
            val o = run(all)
            assertEquals(2 to ToolResult.TEAMMATE, done(o).getValue(ToolResult.LEFT_OUT).jsonPrimitive.int to done(o).getValue(ToolResult.WHY).jsonPrimitive.content)
            assertEquals(setOf("D1", "D4"), points(o), "$level: one's own, sent or not")
            assertEquals(AnalysisActions.TEAMMATES, failure(run(""", "filter": "\"点名\" = 'D2'"""")))
        }
        rules(Level.ALL)
        assertEquals(setOf("D1", "D2", "D3", "D4"), points(run(all)))
        assertEquals(setOf("D1", "D2", "D3", "D4"), held("野外点", "点名").keys)
    }

    /** Copied into another layer a teammate's feature would become this member's, to keep: not so where the team keeps it. */
    @Test
    fun inATeamsOnlineProjectOnlyWhatMayStayIsCopiedToAnotherLayer() {
        val layer = teamProject()
        done(run(Workspace.LAYER_CREATE, """{"name": "挑出来的", "like": "野外点"}"""))
        fun rules(level: Level) {
            val access = MyAccess(1, false, mapOf(Rules.KEEP_ROWS to level), mapOf(layer to mapOf(Rules.KEEP_ROWS to level)))
            workspace.current!!.data { Keeping.record(it, "me", access, 3, System.currentTimeMillis()) }
        }
        for (l in listOf("野外点", "挑出来的")) run(Editing.START, """{"layer": "$l"}""")
        val fids = listOf("D1", "D2", "D4").associateWith { name -> features("野外点").single { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content == name }.getValue("id").jsonPrimitive.long }
        fun copy(vararg names: String) = run(Editing.COPY, """{"layer": "野外点", "fids": [${names.joinToString { "${fids[it]}" }}], "to": "挑出来的"}""")
        rules(Level.NONE)
        assertEquals(Editing.NOT_COPIED, failure(copy("D1")))
        rules(Level.OWN)
        assertEquals(Editing.NOT_COPIED, failure(copy("D1", "D2")), "D2 is a teammate's")
        assertEquals(emptySet(), held("挑出来的", "点名").keys)
        done(copy("D1", "D4"))
        assertEquals(setOf("D1", "D4"), held("挑出来的", "点名").keys)
        rules(Level.ALL)
        done(copy("D2"))
        assertEquals(setOf("D1", "D2", "D4"), held("挑出来的", "点名").keys)
        assertEquals(setOf("D1", "D2", "D3", "D4"), held("野外点", "点名").keys, "all are where they were")
    }

    private companion object {
        // A name with a comma, which GDAL reads as two layers.
        const val LAYER = "地层, 一"
    }
}
