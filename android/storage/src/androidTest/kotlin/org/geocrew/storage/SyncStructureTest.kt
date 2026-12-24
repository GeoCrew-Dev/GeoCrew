package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.sync.Reply
import org.geocrew.core.sync.Transport
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// A shared project's structure and the team's (protocol v1 7.1-7.4): layers and fields made offline go before their
// values, the team's changes of fields come in, and two fields of one name become one, or keep two names.
@RunWith(AndroidJUnit4::class)
class SyncStructureTest {
    // A layer as the server keeps it: its fields, its version, the seq it last changed at, and the ids it no longer has.
    private class Layer(val id: String, val geometryType: String, val crs: String, val fields: MutableList<JsonObject>) {
        var version = 1L
        var seq = 0L
        var deleted = false
        val gone = mutableSetOf<String>()
        var style: JsonObject? = null // as the server keeps it: the value, who set it, when and at which seq
        var form: JsonObject? = null // likewise
    }

    // A server as far as structure goes (protocol v1 5.6, 7.3): layers made, fields added, rows taken; a pull gives the
    // layers changed since, and the rows set for it.
    private class FakeServer : Transport {
        val layers = linkedMapOf<String, Layer>()
        val events = mutableListOf<String>()
        val pushes = mutableListOf<JsonObject>()
        val rows = mutableListOf<Pair<Long, String>>()
        var seq = 0L
        var refuse = false // as for a member without edit_schema
        var mute = false // a change of a layer's fields is made, and the answer lost
        var protocol = 1

        fun json(l: Layer) = buildJsonObject {
            put("id", l.id)
            put("geometry_type", l.geometryType)
            put("crs", l.crs)
            put("fields", JsonArray(l.fields))
            put("schema_version", l.version)
            put("seq", l.seq)
            l.style?.let { put("style", it) }
            l.form?.let { put("form", it) }
            if (l.deleted) put("deleted", buildJsonObject { put("value", true); put("by", "m1"); put("at", "2026-11-28T10:00:00Z"); put("seq", l.seq) }) else put("deleted", JsonNull)
        }

        // Another member's change of layer [id]'s fields, online.
        fun change(id: String, block: MutableList<JsonObject>.() -> Unit) {
            val l = layers.getValue(id)
            val before = l.fields.map { it.text("id") }
            l.fields.block()
            l.gone += before - l.fields.map { it.text("id") }.toSet()
            l.version++
            l.seq = ++seq
        }

        // Layer [id] drawn in [style] by [member].
        fun draw(id: String, style: JsonElement, member: String) {
            val l = layers.getValue(id)
            l.seq = ++seq
            l.style = buildJsonObject { put("value", style); put("by", member); put("at", "2026-12-23T04:00:00Z"); put("seq", l.seq) }
        }

        // Layer [id] given [form] by [member].
        fun ask(id: String, form: JsonElement, member: String) {
            val l = layers.getValue(id)
            l.seq = ++seq
            l.form = buildJsonObject { put("value", form); put("by", member); put("at", "2026-12-24T04:00:00Z"); put("seq", l.seq) }
        }

        override fun send(method: String, path: String, token: String?, body: String?): Reply {
            val o = body?.let { Json.parseToJsonElement(it).jsonObject }
            return when {
                path == "/api/v1/info" ->
                    Reply(200, """{"protocol": $protocol, "version": "0.1.0", "capabilities": ["sync", "create"], "limits": {"max_push_batch": 100, "max_pull_batch": 1000, "max_file_size": 1}}""")
                method == "GET" && path == "/api/v1/workspaces/w1" -> Reply(200, """{"id": "w1", "name": "组", "leader": "m1", "access_version": 1}""")
                path == "/api/v1/workspaces" -> Reply(201, """{"workspace": {"id": "w1", "name": "组", "leader": "m1", "invite_code": "K7QX2MPA"}, "member": {"id": "m1"}, "token": "t1"}""")
                path.endsWith("/schema") -> schema(path.substringAfter("/layers/").substringBefore("/schema"), o!!).also { if (mute) throw IOException("the answer is lost") }
                method == "DELETE" && path.contains("/layers/") -> {
                    if (refuse) return Reply(403, """{"error": "forbidden", "message": "manage_layers is required"}""")
                    val l = layers.getValue(path.substringAfterLast("/"))
                    l.deleted = true
                    l.seq = ++seq
                    events += "delete layer"
                    Reply(200, json(l).toString())
                }
                method == "POST" && path.endsWith("/restore") -> {
                    val l = layers.getValue(path.substringAfter("/layers/").substringBefore("/restore"))
                    l.deleted = false
                    l.seq = ++seq
                    Reply(200, json(l).toString())
                }
                path.endsWith("/layers") -> create(o!!).also { if (mute) throw IOException("the answer is lost") }
                path.endsWith("/rows") -> push(o!!)
                path.contains("/changes?since=") -> pull(path.substringAfter("since=").substringBefore("&").toLong())
                path.endsWith("/members") -> Reply(200, """[{"id": "m1", "nickname": "组长"}, {"id": "m2", "nickname": "李四"}]""")
                else -> Reply(404, """{"error": "not_found", "message": "$path"}""")
            }
        }

        private fun create(o: JsonObject): Reply {
            if (refuse) return Reply(403, """{"error": "forbidden", "message": "edit_schema is required"}""")
            layers[o.text("id")]?.let { return Reply(200, json(it).toString()) }
            val l = Layer(o.text("id"), o.text("geometry_type"), o.text("crs"), o.getValue("fields").jsonArray.map { it.jsonObject }.toMutableList())
            l.seq = ++seq
            layers[l.id] = l
            events += "layer"
            return Reply(200, json(l).toString())
        }

        private fun schema(id: String, o: JsonObject): Reply {
            if (refuse) return Reply(403, """{"error": "forbidden", "message": "edit_schema is required"}""")
            val l = layers.getValue(id)
            val fields = l.fields.toMutableList()
            val gone = mutableSetOf<String>()
            val ops = o.getValue("ops").jsonArray.map { it.jsonObject }
            // Renames and deletions go from the version the phone has, online only (protocol v1 7.3); adds from any.
            if (ops.any { it.text("op") != "add_field" } && o.getValue("base_version").jsonPrimitive.content.toLong() != l.version) {
                return Reply(409, buildJsonObject { put("error", "stale"); put("message", ""); put("layer", json(l)) }.toString())
            }
            fun taken(name: String, besides: String) = fields.firstOrNull { it.text("id") != besides && it.text("name").trim().equals(name.trim(), ignoreCase = true) }
            for (op in ops) {
                when (op.text("op")) {
                    "rename_field" -> {
                        taken(op.text("name"), op.text("id"))?.let { clash ->
                            return Reply(409, buildJsonObject { put("error", "name_taken"); put("message", ""); put("field", clash) }.toString())
                        }
                        val i = fields.indexOfFirst { it.text("id") == op.text("id") }
                        fields[i] = JsonObject(fields[i] + ("name" to JsonPrimitive(op.text("name"))))
                    }
                    "delete_field" -> {
                        fields.removeAll { it.text("id") == op.text("id") }
                        gone += op.text("id")
                    }
                    "set_options" -> {
                        val i = fields.indexOfFirst { it.text("id") == op.text("id") }
                        fields[i] = JsonObject(fields[i] - "options" + (op["options"]?.let { mapOf("options" to it) } ?: emptyMap()))
                    }
                    else -> {
                        val f = op.getValue("field").jsonObject
                        val had = fields.firstOrNull { it.text("id") == f.text("id") }
                        if (had == f) continue
                        if (had != null || f.text("id") in l.gone) return Reply(409, """{"error": "id_taken", "message": ""}""")
                        taken(f.text("name"), f.text("id"))?.let { clash ->
                            return Reply(409, buildJsonObject { put("error", "name_taken"); put("message", ""); put("field", clash) }.toString())
                        }
                        fields += f
                    }
                }
            }
            events += "schema " + ops.joinToString { op -> (op["field"] as? JsonObject)?.text("name") ?: "${op.text("op")} ${op["name"]?.jsonPrimitive?.content ?: op.text("id")}" }
            l.gone += gone
            if (fields != l.fields) {
                l.fields.clear()
                l.fields += fields
                l.version++
                l.seq = ++seq
            }
            return Reply(200, json(l).toString())
        }

        private fun push(o: JsonObject): Reply {
            val changes = o.getValue("changes").jsonArray.map { it.jsonObject }
            pushes += changes
            events += "rows"
            for (c in changes) {
                ((c["set"] as? JsonObject)?.get("form") as? JsonObject)?.takeIf { c.text("layer") == "layers" }?.let { ask(c.text("row"), it.getValue("value"), "m1") }
                val style = ((c["set"] as? JsonObject)?.get("style") as? JsonObject)?.takeIf { c.text("layer") == "layers" } ?: continue
                draw(c.text("row"), style.getValue("value"), "m1")
            }
            val results = buildJsonArray {
                for (c in changes) add(buildJsonObject { put("id", c.getValue("id")); put("status", "applied"); put("seq", ++seq); put("conflicts", JsonArray(emptyList())) })
            }
            return Reply(200, buildJsonObject { put("results", results); put("seq", seq) }.toString())
        }

        private fun pull(since: Long) = Reply(
            200,
            buildJsonObject {
                put("layers", JsonArray(layers.values.filter { it.seq > since }.map(::json)))
                put("rows", JsonArray(rows.filter { it.first > since }.map { Json.parseToJsonElement(it.second) }))
                put("conflicts", JsonArray(emptyList()))
                put("seq", seq)
                put("more", false)
            }.toString(),
        )
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-structure")
    private val server = FakeServer()
    private lateinit var registry: ActionRegistry
    private lateinit var workspace: Workspace

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        workspace = Workspace(Projects(root, File(context.noBackupFilesDir, "journals-structure").apply { deleteRecursively() }))
        val accounts = File(context.noBackupFilesDir, "sync-structure").apply { deleteRecursively() }
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            SyncActions(workspace, accounts) { _, _ -> server }.actions.forEach(::register)
            ImportActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
        }
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun output(outcome: Outcome): JsonObject {
        assertTrue(outcome is Outcome.Done, outcome.toString())
        return outcome.output.jsonObject
    }

    // A project with layer 野外点 (点名, 描述 and [fields]) and point D001 in it, shared with a team.
    private fun shared(name: String, vararg fields: String) {
        run(Workspace.CREATE, """{"name": "$name", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        for (f in fields) addField(f)
        edit("野外点") { add("野外点", """{"点名": "D001"}""") }
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))
    }

    private fun addField(name: String) = output(run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "$name", "type": "string"}"""))

    // [change] made to [layer] and saved; editing starts first unless it goes on.
    private fun edit(layer: String, change: () -> Unit) {
        run(Editing.START, """{"layer": "$layer"}""")
        change()
        output(run(Editing.SAVE, """{"layer": "$layer"}"""))
    }

    private fun add(layer: String, properties: String) =
        output(run(Editing.ADD, """{"layer": "$layer", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": $properties}"""))

    private fun setValues(layer: String, point: String, values: String) =
        output(run(Editing.VALUES, """{"layer": "$layer", "fid": ${feature(layer, point).fid}, "values": $values}"""))

    private fun feature(layer: String, point: String) =
        workspace.current!!.target(layer).store.features().first { it.properties["点名"]?.jsonPrimitive?.contentOrNull == point }

    private val layerId get() = workspace.current!!.layers.single { it.name == "野外点" }.id

    private fun ids(layer: String = "野外点") = workspace.current!!.fieldIds(layer)

    private fun structure() = output(run(SyncActions.STATUS)).getValue("structure").jsonPrimitive.int

    // The values sent for field [id], in the order they went.
    private fun sent(id: String) =
        server.pushes.mapNotNull { c -> ((c["set"] as? JsonObject)?.get(id) as? JsonObject)?.get("value")?.jsonPrimitive?.contentOrNull }

    private fun field(id: String, name: String, type: String) = buildJsonObject { put("id", id); put("name", name); put("type", type) }

    @Test
    fun aFieldAddedOfflineGoesBeforeItsValues() {
        shared("加字段")
        addField("岩性")
        assertEquals(1, structure())
        edit("野外点") { add("野外点", """{"点名": "D002", "岩性": "花岗岩"}""") }
        server.events.clear()
        val now = output(run(SyncActions.NOW))
        assertEquals(listOf("schema 岩性", "rows"), server.events, "the field before the rows with its values")
        val id = ids().getValue("岩性")
        assertEquals(field(id, "岩性", "string"), server.layers.getValue(layerId).fields.last())
        assertEquals(listOf("花岗岩"), sent(id))
        assertEquals(0, now.getValue("structure").jsonPrimitive.int)
        assertEquals(0, structure())
    }

    @Test
    fun whatTheServerRefusesWaitsHereWithItsValues() {
        shared("没权限")
        server.refuse = true
        addField("岩性")
        output(run(Workspace.LAYER_CREATE, """{"name": "泉点", "language": "zh"}"""))
        edit("野外点") { setValues("野外点", "D001", """{"描述": "露头", "岩性": "灰岩"}""") }
        edit("泉点") { add("泉点", """{"点名": "S001"}""") }
        val spring = workspace.current!!.layers.single { it.name == "泉点" }.id
        output(run(SyncActions.NOW))
        val rock = ids().getValue("岩性")
        assertEquals(listOf("露头"), sent(ids().getValue("描述")), "the rest goes")
        assertEquals(emptyList(), sent(rock))
        assertTrue(server.pushes.none { it.text("layer") == spring })
        assertEquals(2, structure())
        // Shown as not sent: the layer, and the field in a shared one.
        fun unsent(info: JsonObject) = info["unsent"] == JsonPrimitive(true)
        val point = output(run(Workspace.LAYER_INFO, """{"layer": "野外点"}"""))
        assertEquals(setOf("岩性"), point.getValue("fields").jsonArray.map { it.jsonObject }.filter(::unsent).map { it.text("name") }.toSet())
        assertTrue(!unsent(point) && unsent(output(run(Workspace.LAYER_INFO, """{"layer": "泉点"}"""))))

        // Once the server takes them, the layer and the field go, and then what waited in them.
        server.refuse = false
        server.events.clear()
        output(run(SyncActions.NOW))
        assertEquals(listOf("layer", "schema 岩性", "rows"), server.events)
        assertEquals(listOf("灰岩"), sent(rock))
        assertTrue(server.pushes.any { it.text("layer") == spring })
        assertEquals(0, structure())
        assertTrue(output(run(Workspace.LAYER_INFO, """{"layer": "野外点"}""")).getValue("fields").jsonArray.none { it.jsonObject.containsKey("unsent") })
    }

    @Test
    fun aLayerImportedOfflineGoesWithItsFeatures() {
        shared("导入")
        val file = File(context.cacheDir, "点位.geojson").apply {
            writeText(
                """{"type": "FeatureCollection", "features": [
                    {"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"名称": "A1"}},
                    {"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.31, 30.61]}, "properties": {"名称": "A2"}}]}""",
            )
        }
        output(run(ImportActions.IMPORT, buildJsonObject { put("path", file.path) }.toString()))
        val imported = workspace.current!!.layers.single { it.name == "点位" }.id
        output(run(SyncActions.NOW))
        assertTrue(imported in server.layers)
        val name = ids("点位").getValue("名称")
        assertEquals(setOf("A1", "A2"), server.pushes.filter { it.text("layer") == imported }.mapNotNull { (it["set"] as? JsonObject)?.get(name)?.jsonObject?.text("value") }.toSet())
    }

    @Test
    fun theTeamsFieldsComeInAddedRenamedAndDeleted() {
        shared("团队改结构", "产状")
        val describe = ids().getValue("描述")
        server.change(layerId) {
            replaceAll { if (it.text("id") == describe) field(describe, "备注", "string") else it }
            removeAll { it.text("name") == "产状" }
            add(field("fA", "岩性", "string"))
            add(field("fB", " fid ", "real")) // a name this phone cannot give a field as it is
        }
        val at = """"by": "m2", "at": "2026-11-28T10:00:00Z", "seq": ${server.seq}"""
        server.rows += server.seq to """{"layer": "$layerId", "id": "r9", "conflicted": false, "deleted": null, "fields": {
            "fA": {"value": "砂岩", $at}, "geom": {"value": {"type": "Point", "coordinates": [114.4, 30.6]}, $at}}}"""
        output(run(SyncActions.NOW))
        assertEquals(mapOf("点名" to ids()["点名"], "备注" to describe, "岩性" to "fA", "fid 2" to "fB"), ids())
        assertEquals(setOf("点名", "备注", "岩性", "fid 2"), workspace.current!!.target("野外点").store.fields.map { it.name }.toSet())
        assertTrue(workspace.current!!.target("野外点").store.features().any { it.properties["岩性"]?.jsonPrimitive?.contentOrNull == "砂岩" }, "the value came with its field")
    }

    @Test
    fun aFieldMadeTwiceOfflineBecomesOne() {
        shared("同名同类")
        addField("岩性")
        edit("野外点") { setValues("野外点", "D001", """{"岩性": "花岗岩"}""") }
        server.change(layerId) { add(field("fB", "岩性 ", "string")) }
        val now = output(run(SyncActions.NOW))
        assertEquals("fB", ids()["岩性"], "the team's id, for this phone's values too")
        assertEquals(listOf("花岗岩"), sent("fB"))
        assertEquals(1, server.layers.getValue(layerId).fields.count { it.text("name").trim() == "岩性" })
        assertEquals(JsonArray(emptyList()), now.getValue("renamed"))
        assertEquals(0, structure())
    }

    // The server's version is kept for the team page (releases.md section 6); one of a newer protocol is asked nothing
    // more (protocol v1 3.3).
    @Test
    fun theServersVersionIsKeptAndANewerProtocolStopsTheSync() {
        shared("版本")
        output(run(SyncActions.NOW))
        assertEquals("0.1.0", output(run(SyncActions.STATUS))["server_version"]?.jsonPrimitive?.content)
        server.protocol = 2
        val pushes = server.pushes.size
        assertEquals(SyncActions.APP_TOO_OLD, (run(SyncActions.NOW) as Outcome.Failed).code)
        assertEquals(pushes, server.pushes.size, "nothing sent")
    }

    // Options are of a field's kind (protocol v1 7.4): a field made twice offline with other options keeps two names.
    @Test
    fun aFieldWithOtherOptionsGivesItsNameUp() {
        shared("同名异选项")
        addField("岩性")
        output(run(Workspace.FIELD_OPTIONS, """{"layer": "野外点", "field": "岩性", "options": ["花岗岩"]}"""))
        server.change(layerId) { add(JsonObject(field("fD", "岩性", "string") + ("options" to buildJsonArray { add(JsonPrimitive("灰岩")) }))) }
        output(run(SyncActions.NOW))
        assertEquals("fD", ids()["岩性"])
        assertEquals(listOf("灰岩"), options("岩性"), "the team's, with its options")
        assertEquals(listOf("花岗岩"), options("岩性 2"))
        val mine = server.layers.getValue(layerId).fields.last()
        assertEquals("岩性 2", mine.text("name"))
        assertEquals(buildJsonArray { add(JsonPrimitive("花岗岩")) }, mine["options"], "this phone's went with its options")
    }

    // A text field's options change with the team, online, and the team's come in (protocol v1 7.2, 7.3).
    @Test
    fun optionsChangeWithTheTeam() {
        shared("改选项", "岩性")
        val rock = ids().getValue("岩性")
        val set = """{"layer": "野外点", "field": "岩性", "options": ["花岗岩", "灰岩"]}"""
        assertEquals(Workspace.ONLINE_ONLY, (run(Workspace.FIELD_OPTIONS, set) as Outcome.Failed).code)
        output(run(SyncActions.FIELD_OPTIONS, set))
        fun theirs() = server.layers.getValue(layerId).fields.single { it.text("id") == rock }["options"]
        assertEquals(buildJsonArray { add(JsonPrimitive("花岗岩")); add(JsonPrimitive("灰岩")) }, theirs())
        assertEquals(listOf("花岗岩", "灰岩"), options("岩性"))
        output(run(SyncActions.FIELD_OPTIONS, """{"layer": "野外点", "field": "岩性"}"""))
        assertNull(theirs(), "none: taken off there")
        assertNull(options("岩性"))

        server.change(layerId) {
            val i = indexOfFirst { it.text("id") == rock }
            // Another client's, with an option twice and a blank one.
            this[i] = JsonObject(this[i] + ("options" to buildJsonArray { add(JsonPrimitive("砂岩")); add(JsonPrimitive("砂岩")); add(JsonPrimitive(" ")) }))
        }
        output(run(SyncActions.NOW))
        assertEquals(listOf("砂岩"), options("岩性"), "another member's come in")
        output(run(SyncActions.NOW))

        // A field added here goes with its options.
        addField("颜色")
        output(run(Workspace.FIELD_OPTIONS, """{"layer": "野外点", "field": "颜色", "options": ["红", "灰"]}"""))
        output(run(SyncActions.NOW))
        assertEquals(buildJsonArray { add(JsonPrimitive("红")); add(JsonPrimitive("灰")) }, server.layers.getValue(layerId).fields.single { it.text("name") == "颜色" }["options"])
    }

    // Field [name]'s options here.
    private fun options(name: String) = output(run(Workspace.LAYER_INFO, """{"layer": "野外点"}""")).getValue("fields").jsonArray.map { it.jsonObject }
        .single { it.text("name") == name }["options"]?.jsonArray?.map { it.jsonPrimitive.content }

    @Test
    fun aFieldOfAnotherTypeGivesItsNameUp() {
        shared("同名异类")
        addField("岩性")
        edit("野外点") { setValues("野外点", "D001", """{"岩性": "花岗岩"}""") }
        server.change(layerId) { add(field("fC", "岩性", "integer")) }
        val now = output(run(SyncActions.NOW))
        val renamed = now.getValue("renamed").jsonArray.single().jsonObject
        assertEquals(listOf("野外点", "岩性", "岩性 2"), listOf("layer", "from", "to").map { renamed.text(it) })
        val mine = ids().getValue("岩性 2")
        assertEquals("fC", ids()["岩性"], "the team's came in")
        assertEquals(field(mine, "岩性 2", "string"), server.layers.getValue(layerId).fields.last())
        assertEquals(listOf("花岗岩"), sent(mine))
        assertEquals("花岗岩", feature("野外点", "D001").properties["岩性 2"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun aNameTheTeamGaveAnotherFieldIsGivenUpHere() {
        shared("改名撞名")
        addField("岩性")
        val describe = ids().getValue("描述")
        val mine = ids().getValue("岩性")
        server.change(layerId) { replaceAll { if (it.text("id") == describe) field(describe, "岩性", "string") else it } }
        val now = output(run(SyncActions.NOW))
        assertEquals("岩性 2", now.getValue("renamed").jsonArray.single().jsonObject.text("to"))
        assertEquals(mapOf("岩性" to describe, "岩性 2" to mine), ids().filterKeys { it.startsWith("岩性") })
        assertTrue(server.layers.getValue(layerId).fields.any { it.text("id") == mine && it.text("name") == "岩性 2" })
    }

    @Test
    fun namesTheTeamSwappedComeInBoth() {
        shared("互换", "产状")
        val describe = ids().getValue("描述")
        val dip = ids().getValue("产状")
        server.change(layerId) {
            replaceAll {
                when (it.text("id")) {
                    describe -> field(describe, "产状", "string")
                    dip -> field(dip, "描述", "string")
                    else -> it
                }
            }
        }
        output(run(SyncActions.NOW))
        assertEquals(dip, ids()["描述"])
        assertEquals(describe, ids()["产状"])
    }

    private fun filter(expression: String) =
        output(run(Workspace.LAYER_FILTER, """{"layer": "野外点", "filter": ${JsonPrimitive(expression)}}"""))

    private fun filter() = LayerFilters.of(workspace.current!!, "野外点")

    // A filter is this phone's own, and follows the fields all the same when the team changes them.
    @Test
    fun aFilterFollowsTheFieldsTheTeamChanges() {
        shared("筛选跟着走", "产状")
        val describe = ids().getValue("描述")
        val dip = ids().getValue("产状")
        fun rename(vararg to: Pair<String, String>) = server.change(layerId) {
            replaceAll { f -> to.firstOrNull { it.first == f.text("id") }?.let { field(it.first, it.second, "string") } ?: f }
        }
        filter("\"描述\" = 'a' OR \"产状\" = '\"描述\"'")
        rename(describe to "产状", dip to "描述") // swapped
        val out = output(run(SyncActions.NOW))
        assertEquals("\"产状\" = 'a' OR \"描述\" = '\"描述\"'", filter())
        assertNull(out["filters_unsure"])
        filter("描述 IS NULL")
        rename(dip to "备注")
        assertEquals(listOf("野外点"), output(run(SyncActions.NOW)).getValue("filters_unsure").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("描述 IS NULL", filter())
        // Deleted there: a filter that does not use it stays, one that does goes.
        filter("\"备注\" IS NULL")
        server.change(layerId) { removeAll { it.text("id") == describe } }
        assertNull(output(run(SyncActions.NOW))["filters_cleared"])
        assertEquals("\"备注\" IS NULL", filter())
        server.change(layerId) { removeAll { it.text("id") == dip } }
        assertEquals(listOf("野外点"), output(run(SyncActions.NOW)).getValue("filters_cleared").jsonArray.map { it.jsonPrimitive.content })
        assertNull(filter())
        assertEquals(1, workspace.current!!.target("野外点").store.features().size)
    }

    @Test
    fun aFilterFollowsAChangeMadeWithTheTeamAndStaysWhenTheTeamRefusesIt() {
        shared("一起改名", "产状")
        filter("\"产状\" IS NULL")
        val rename = """{"layer": "野外点", "field": "产状", "to": "倾向"}"""
        server.refuse = true
        assertTrue(run(SyncActions.FIELD_RENAME, rename) is Outcome.Failed)
        assertTrue(run(SyncActions.FIELD_DELETE, """{"layer": "野外点", "field": "产状"}""") is Outcome.Failed)
        assertEquals("\"产状\" IS NULL", filter())
        server.refuse = false
        assertNull(output(run(SyncActions.FIELD_RENAME, rename))["filters_unsure"])
        assertEquals("\"倾向\" IS NULL", filter())
        assertEquals("野外点", output(run(SyncActions.FIELD_DELETE, """{"layer": "野外点", "field": "倾向"}""")).getValue("filters_cleared").jsonArray.single().jsonPrimitive.content)
        assertNull(filter())
    }

    // A field of this phone's that gives its name up to one of the team's takes the filter with it: it meant this phone's.
    private fun style(field: String, label: String = "点名") = """{"color": "#757575", "field": "$field", "classes": [{"value": "灰岩", "color": "#1e88e5"}], "label": "$label"}"""

    private fun draw(field: String, label: String = "点名") = output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": ${style(field, label)}}"""))

    // The field the layer is coloured by and the one that labels it: here, and as the team has it.
    private fun drawnBy() = workspace.current!!.styles.getValue(layerId).let { it.text("field") to it.text("label") }

    private fun teamDrawnBy() = server.layers.getValue(layerId).style!!.getValue("value").jsonObject.let { it.text("field") to it.text("label") }

    // A style names fields by their names, which the rename changes: it has to go to the team again.
    @Test
    fun aStyleFollowsAFieldRenamedWithTheTeamForEveryone() {
        shared("样式跟着改名", "岩性")
        draw("岩性", "描述")
        output(run(SyncActions.NOW))
        assertEquals("岩性" to "描述", teamDrawnBy())
        for ((from, to) in listOf("岩性" to "岩石", "描述" to "备注")) output(run(SyncActions.FIELD_RENAME, """{"layer": "野外点", "field": "$from", "to": "$to"}"""))
        assertEquals("岩石" to "备注", drawnBy())
        repeat(2) {
            output(run(SyncActions.NOW))
            assertEquals("岩石" to "备注", drawnBy(), "as before the sync")
            assertEquals("岩石" to "备注", teamDrawnBy())
        }
        output(run(SyncActions.FIELD_DELETE, """{"layer": "野外点", "field": "岩石"}"""))
        output(run(SyncActions.NOW))
        assertEquals("" to "备注", drawnBy())
        assertEquals("" to "备注", teamDrawnBy())
    }

    // What each class has of its own, and the labels' look (ADR 0006, 2026-12-24): a teammate's phone gets the whole of it, and a
    // key only a newer phone knows comes in and is drawn round, not refused.
    @Test
    fun whatAStyleSaysOfItsClassesAndLabelsGoesToTheTeamAndComesBack() {
        shared("样式细节", "岩性")
        val look = """"size": 12.5, "shape": "square", "line": "dash_dot", "stroke": "#00000000", "pattern": "limestone""""
        val style = """{"color": "#757575", "line": "dash", "stroke": "#000000", "pattern": "sand", "field": "岩性", "classes": [{"value": "灰岩", "color": "#1e88e5", $look}],
            "label_expr": "\"点名\" || ' ' || \"岩性\"", "label_halo": "#ffffff", "label_offset": [4.0, -8.5]}"""
        output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": $style}"""))
        output(run(SyncActions.NOW))
        val sent = server.layers.getValue(layerId).style!!.getValue("value").jsonObject
        assertEquals(workspace.current!!.styles.getValue(layerId), sent)
        assertEquals(Json.parseToJsonElement("""[{"value": "灰岩", "color": "#1e88e5", $look}]"""), sent["classes"])
        assertEquals("sand" to "\"点名\" || ' ' || \"岩性\"", sent.text("pattern") to sent.text("label_expr"))

        // Back from a teammate, with a pattern and a key this version has not heard of.
        server.draw(layerId, JsonObject(sent + ("pattern" to JsonPrimitive("a-rock-of-later")) + ("glow" to JsonPrimitive(3))), "m2")
        output(run(SyncActions.NOW))
        val came = workspace.current!!.styles.getValue(layerId)
        assertEquals("a-rock-of-later" to "3", came.text("pattern") to came.text("glow"))
        assertEquals("D001", output(run(Workspace.FEATURES, """{"layer": "野外点"}""")).getValue("features").jsonArray.single().jsonObject.getValue("properties").jsonObject.text("点名"))
    }

    // What the form fills in and asks for goes to the team whole, by the fields' ids, follows a rename in its expressions, and comes back from
    // a teammate with what only a newer phone knows left in.
    @Test
    fun whatAFormAsksForGoesToTheTeamAndComesBack() {
        shared("默认值和检查", "岩性")
        FormActions(workspace) { null }.actions.forEach(registry::register)
        output(run(Workspace.FIELD_RULE, """{"layer": "野外点", "field": "岩性", "default": {"kind": "last"}, "required": true, "check": "\"岩性\" <> '土'"}"""))
        output(run(SyncActions.NOW))
        fun sent() = server.layers.getValue(layerId).form!!.getValue("value").jsonObject
        assertEquals(workspace.current!!.forms.getValue(layerId), sent())
        val id = ids().getValue("岩性")
        assertEquals(Json.parseToJsonElement("""{"fields": {"$id": {"default": {"kind": "last"}, "required": true, "check": "\"岩性\" <> '土'"}}}"""), sent())

        output(run(SyncActions.FIELD_RENAME, """{"layer": "野外点", "field": "岩性", "to": "岩石"}"""))
        repeat(2) { output(run(SyncActions.NOW)) }
        assertEquals(Json.parseToJsonElement("""{"fields": {"$id": {"default": {"kind": "last"}, "required": true, "check": "\"岩石\" <> '土'"}}}"""), sent())

        server.ask(layerId, Json.parseToJsonElement("""{"tabs": 2, "fields": {"$id": {"unique": true}}}"""), "m2")
        output(run(SyncActions.NOW))
        assertEquals(Json.parseToJsonElement("""{"unique": true}"""), output(run(Workspace.LAYER_INFO, """{"layer": "野外点"}""")).getValue("fields").jsonArray.map { it.jsonObject }.single { it.text("name") == "岩石" }["rule"])
        output(run(Workspace.FIELD_RULE, """{"layer": "野外点", "field": "岩石"}"""))
        output(run(SyncActions.NOW))
        assertEquals(Json.parseToJsonElement("""{"tabs": 2}"""), sent())
        server.ask(layerId, JsonNull, "m2")
        output(run(SyncActions.NOW))
        assertEquals(emptyMap(), workspace.current!!.forms)
    }

    /** Records under a point (ADR 0026): the table goes to the team saying whose it is, the first record writes the point's id in the team on it; one a teammate made comes in as one. */
    @Test
    fun recordsGoToTheTeamAndATeammatesTableComesIn() {
        shared("一对多")
        ChildActions(workspace).actions.forEach(registry::register)
        output(run(SyncActions.NOW))
        output(run(ChildActions.CREATE, """{"layer": "野外点", "name": "产状", "kind": "attitude", "language": "zh"}"""))
        output(run(SyncActions.NOW))
        val child = workspace.current!!.layers.single { it.name == "产状" }.id
        val point = workspace.current!!.rowId(layerId, feature("野外点", "D001").fid)!!
        assertEquals("None", server.layers.getValue(child).geometryType)
        val said = server.layers.getValue(child).form!!.getValue("value").jsonObject.getValue("child_of").jsonObject
        assertEquals(listOf(layerId, ids("产状").getValue("所属记录号"), ids().getValue("记录号")), listOf("layer", "field", "key").map { said.text(it) })
        for (l in listOf("野外点", "产状")) output(run(Editing.START, """{"layer": "$l"}"""))
        output(run(ChildActions.ADD, """{"layer": "野外点", "fid": ${feature("野外点", "D001").fid}, "table": "产状", "values": {"倾向": 135}}"""))
        output(run(Editing.SAVE_ALL))
        output(run(SyncActions.NOW))
        assertEquals(listOf(point), sent(said.text("key")))
        assertEquals(listOf(point), sent(said.text("field")))

        val (theirs, link, note) = List(3) { java.util.UUID.randomUUID().toString() }
        server.layers[theirs] = Layer(theirs, "None", "EPSG:4490", mutableListOf(field(note, "记事", "string"), field(link, "所属", "string")))
        server.ask(theirs, Json.parseToJsonElement("""{"child_of": {"layer": "$layerId", "field": "$link", "key": "${said.text("key")}"}}"""), "m2")
        output(run(SyncActions.NOW))
        val come = workspace.current!!.layers.single { it.id == theirs }
        assertEquals(NO_SHAPES, come.geometry)
        assertEquals(setOf("产状", come.name), output(run(ChildActions.LIST, """{"layer": "野外点"}""")).getValue("tables").jsonArray.map { it.jsonObject.text("table") }.toSet())
        // It takes rows at once, though the file was open when it came.
        for (l in listOf("野外点", come.name)) run(Editing.START, """{"layer": "$l"}""")
        output(run(ChildActions.ADD, """{"layer": "野外点", "fid": ${feature("野外点", "D001").fid}, "table": "${come.name}", "values": {"记事": "下雨"}}"""))
        output(run(Editing.SAVE_ALL))
    }

    /** Two phones without a network give the same point its first record, then both sync, the teammate's first: both records are under it, on the server's word and on this phone. */
    @Test
    fun twoPhonesGiveOnePointItsFirstRecordOffline() {
        shared("各加一条")
        ChildActions(workspace).actions.forEach(registry::register)
        output(run(SyncActions.NOW))
        output(run(ChildActions.CREATE, """{"layer": "野外点", "name": "产状", "kind": "attitude", "language": "zh"}"""))
        output(run(SyncActions.NOW))
        val child = workspace.current!!.layers.single { it.name == "产状" }.id
        val fid = feature("野外点", "D001").fid
        val point = workspace.current!!.rowId(layerId, fid)!!
        val (key, link, dip) = listOf(ids().getValue("记录号"), ids("产状").getValue("所属记录号"), ids("产状").getValue("倾向"))
        for (l in listOf("野外点", "产状")) output(run(Editing.START, """{"layer": "$l"}"""))
        output(run(ChildActions.ADD, """{"layer": "野外点", "fid": $fid, "table": "产状", "values": {"倾向": 135}}"""))
        output(run(Editing.SAVE_ALL))

        // The teammate's phone, by the same rule, wrote the point's id in the team on it, and on a record of its own.
        val theirs = java.util.UUID.randomUUID().toString()
        fun row(layer: String, id: String, values: Map<String, String>) =
            """{"layer": "$layer", "id": "$id", "conflicted": false, "deleted": null, "fields": {${values.entries.joinToString { (f, v) -> """"$f": {"value": $v, "by": "m2", "at": "2026-12-24T10:00:00Z", "seq": ${server.seq}}""" }}}}"""
        server.seq++
        server.rows += server.seq to row(layerId, point, mapOf(key to "\"$point\""))
        server.rows += server.seq to row(child, theirs, mapOf(link to "\"$point\"", dip to "310"))
        repeat(2) { output(run(SyncActions.NOW)) }
        assertEquals(setOf(point), (sent(key) + sent(link)).toSet())
        val under = output(run(ChildActions.LIST, """{"layer": "野外点", "fid": $fid}""")).getValue("tables").jsonArray.single().jsonObject.getValue("rows").jsonArray
        assertEquals(setOf("135", "310"), under.map { it.jsonObject.getValue("properties").jsonObject.text("倾向") }.toSet())
    }

    // A layer the team took, the answer lost, drawn otherwise before the next sync: the team hears how.
    @Test
    fun aStyleSetBeforeALayersArrivalIsHeardOfGoes() {
        shared("图层的回答丢了")
        output(run(Workspace.LAYER_CREATE, """{"name": "泉点", "language": "zh"}"""))
        val spring = workspace.current!!.layers.single { it.name == "泉点" }.id
        server.mute = true
        assertIs<Outcome.Failed>(run(SyncActions.NOW))
        server.mute = false
        assertTrue(spring in server.layers)
        output(run(Workspace.LAYER_STYLE, """{"layer": "泉点", "style": ${style("描述")}}"""))
        repeat(2) { output(run(SyncActions.NOW)) }
        assertEquals("描述", server.layers.getValue(spring).style!!.getValue("value").jsonObject.text("field"))
        assertEquals("描述", workspace.current!!.styles.getValue(spring).text("field"))
    }

    // The team made the change, and this phone hears of it with the next sync only.
    @Test
    fun aStyleFollowsAFieldRenamedThoughTheAnswerWasLost() {
        shared("改名的回答丢了", "岩性")
        draw("岩性", "描述")
        output(run(SyncActions.NOW))
        output(run(SyncActions.NOW))
        server.mute = true
        assertIs<Outcome.Failed>(run(SyncActions.FIELD_RENAME, """{"layer": "野外点", "field": "岩性", "to": "岩石"}"""))
        assertTrue("岩性" in ids())
        server.mute = false
        repeat(2) { output(run(SyncActions.NOW)) }
        assertEquals("岩石" to "描述", drawnBy())
        assertEquals("岩石" to "描述", teamDrawnBy())
    }

    @Test
    fun aStyleFollowsAFieldATeammateRenamed() {
        shared("队友改名", "岩性")
        draw("岩性")
        output(run(SyncActions.NOW))
        val rock = ids().getValue("岩性")
        fun rename(to: String) = server.change(layerId) { replaceAll { if (it.text("id") == rock) field(rock, to, "string") else it } }
        // The teammate's phone sends the style anew only with its next sync: till then the team's has the old name.
        rename("岩石")
        output(run(SyncActions.NOW))
        assertEquals("岩石" to "点名", drawnBy())
        server.draw(layerId, Json.parseToJsonElement(style("岩石").replace("#1e88e5", "#e53935")), "m2")
        output(run(SyncActions.NOW))
        assertEquals("岩石" to "点名", drawnBy())
        assertTrue("#e53935" in workspace.current!!.styles.getValue(layerId).toString(), "what the teammate changes in it comes in")

        // Drawn anew here before the rename is heard of: it went with the old name, and goes again with the new one.
        draw("岩石", "描述")
        rename("岩性分类")
        output(run(SyncActions.NOW))
        assertEquals("岩性分类" to "描述", drawnBy())
        output(run(SyncActions.NOW))
        assertEquals("岩性分类" to "描述", drawnBy())
        assertEquals("岩性分类" to "描述", teamDrawnBy())
        val went = server.pushes.size
        output(run(SyncActions.NOW))
        assertEquals(went, server.pushes.size, "once is enough")
    }

    // A field the team took from this phone, which never got the answer, and a teammate has deleted since: it goes here
    // too, rather than wait for good; the one added after it goes to the team.
    @Test
    fun aFieldTakenAndDeletedBeforeThisPhoneHeardGoes() {
        shared("回答丢了")
        addField("化石")
        addField("厚度")
        val fossil = ids().getValue("化石")
        val layer = server.layers.getValue(layerId)
        layer.gone += fossil
        edit("野外点") { add("野外点", """{"点名": "D7", "化石": "三叶虫", "厚度": "3"}""") }
        output(run(SyncActions.NOW))
        assertEquals(setOf("点名", "描述", "厚度"), ids().keys)
        assertEquals(setOf("点名", "描述", "厚度"), layer.fields.map { it.text("name") }.toSet())
        output(run(SyncActions.NOW))
        val status = output(run(SyncActions.STATUS))
        assertEquals(0 to 0, structure() to status.getValue("waiting").jsonPrimitive.int)
        // Its value went, for the team's record of what was put in a deleted field (protocol v1 6.4).
        assertTrue(server.pushes.any { c -> (c["set"] as? JsonObject)?.containsKey(fossil) == true })
    }

    // A style a teammate set that this phone has not heard of when it changes the field: that is the one that follows.
    @Test
    fun aStyleOnlyTheTeamHasFollowsAFieldChangedHere() {
        shared("没听说的样式", "岩性", "产状")
        server.draw(layerId, Json.parseToJsonElement(style("岩性", "产状")), "m2")
        output(run(SyncActions.FIELD_RENAME, """{"layer": "野外点", "field": "岩性", "to": "岩石"}"""))
        assertEquals("岩石" to "产状", drawnBy())
        output(run(SyncActions.NOW))
        assertEquals("岩石" to "产状", teamDrawnBy())
        server.draw(layerId, Json.parseToJsonElement(style("产状", "岩石")), "m2")
        output(run(SyncActions.FIELD_DELETE, """{"layer": "野外点", "field": "产状"}"""))
        output(run(SyncActions.NOW))
        assertEquals("" to "岩石", drawnBy())
        assertEquals("" to "岩石", teamDrawnBy())
    }

    // A field the team deleted or renamed, heard of only after a field of this phone's own went: it is still deleted or renamed here.
    @Test
    fun aFieldAddedHereHidesNoChangeOfTheTeams() {
        shared("同时改结构", "岩性", "产状")
        val rock = ids().getValue("岩性")
        val describe = ids().getValue("描述")
        server.change(layerId) {
            removeAll { it.text("id") == rock }
            replaceAll { if (it.text("id") == describe) field(describe, "备注", "string") else it }
        }
        addField("化石")
        output(run(SyncActions.NOW))
        assertEquals(setOf("点名", "备注", "产状", "化石"), ids().keys)
        assertEquals(0, structure(), "nothing left to send")
        output(run(SyncActions.FIELD_RENAME, """{"layer": "野外点", "field": "化石", "to": "古生物"}"""))
        assertEquals(setOf("点名", "备注", "产状", "古生物"), server.layers.getValue(layerId).fields.map { it.text("name") }.toSet())
    }

    // A style sent by a phone that had not heard of a change of the fields: here it follows the change; its sender,
    // that hears of the change too, sends it anew.
    @Test
    fun aStyleBehindTheFieldsFollowsThem() {
        shared("样式落在后面", "岩性", "产状")
        val rock = ids().getValue("岩性")
        val lie = ids().getValue("产状")
        server.change(layerId) {
            replaceAll { if (it.text("id") == rock) field(rock, "岩石", "string") else it }
            removeAll { it.text("id") == lie }
        }
        server.draw(layerId, Json.parseToJsonElement(style("岩性", "产状")), "m2")
        output(run(SyncActions.NOW))
        assertEquals("岩石", drawnBy().first)
        assertTrue(drawnBy().second in setOf("", "点名"), "labelled by ${drawnBy().second}")
        val went = server.pushes.size
        // The change of the fields heard of long before the style.
        server.draw(layerId, Json.parseToJsonElement(style("产状", "岩石")), "m2")
        output(run(SyncActions.NOW))
        assertEquals("" to "岩石", drawnBy())
        assertEquals(went, server.pushes.size, "not for this phone to send")
    }

    // A style sent by a field the team has put another in the place of, with edits unsaved that keep the pull waiting: the
    // sync that brings the change of the fields in sends the style as it is by then, though another one sent it.
    @Test
    fun aStyleSentBeforeAPullThatWaitedGoesAnew() {
        shared("先传后拉", "岩性", "产状")
        val rock = ids().getValue("岩性")
        server.change(layerId) {
            removeAll { it.text("id") == rock }
            add(field("another", "岩性", "string"))
        }
        draw("岩性")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.1, 30.1]}, "properties": {"点名": "D9"}}""")
        output(run(SyncActions.NOW))
        assertEquals("岩性", teamDrawnBy().first)
        assertEquals(rock, ids().getValue("岩性"), "nothing comes in while edits are unsaved")
        output(run(Editing.SAVE, """{"layer": "野外点"}"""))
        output(run(SyncActions.NOW))
        assertEquals("another", ids().getValue("岩性"))
        assertEquals("", drawnBy().first)
        output(run(SyncActions.NOW))
        assertEquals(drawnBy(), teamDrawnBy())
    }

    // A field made offline whose name the team has given another: the style drawn by it goes with the name it ends up with.
    @Test
    fun aStyleByAFieldThatGaveItsNameUpGoesWithTheNewName() {
        shared("样式让名字")
        server.change(layerId) { add(field("fA", "岩性", "real")) }
        addField("岩性")
        draw("岩性")
        output(run(SyncActions.NOW))
        assertEquals("岩性 2" to "点名", drawnBy())
        assertEquals("岩性 2" to "点名", teamDrawnBy())
    }

    @Test
    fun aFilterFollowsAFieldThatGaveItsNameUp() {
        shared("让出名字")
        addField("岩性")
        filter("\"岩性\" = '灰岩'")
        server.change(layerId) { add(field("fA", "岩性", "real")) }
        output(run(SyncActions.NOW))
        assertEquals("\"岩性 2\" = '灰岩'", filter())
    }

    @Test
    fun aSharedFieldIsRenamedAndDeletedWithTheTeamOnline() {
        shared("在线改", "产状")
        val describe = ids().getValue("描述")
        val dip = ids().getValue("产状")
        val rename = """{"layer": "野外点", "field": "描述", "to": "备注"}"""
        assertEquals(Workspace.ONLINE_ONLY, (run(Workspace.FIELD_RENAME, rename) as Outcome.Failed).code)
        output(run(SyncActions.FIELD_RENAME, rename))
        assertEquals(describe, ids()["备注"])
        assertTrue(server.layers.getValue(layerId).fields.any { it.text("id") == describe && it.text("name") == "备注" })

        // A value in it not sent yet goes no more: the field is gone, here and there.
        edit("野外点") { setValues("野外点", "D001", """{"产状": "120/35"}""") }
        output(run(SyncActions.FIELD_DELETE, """{"layer": "野外点", "field": "产状"}"""))
        assertNull(ids()["产状"])
        assertTrue(server.layers.getValue(layerId).fields.none { it.text("id") == dip })
        output(run(SyncActions.NOW))
        assertEquals(emptyList(), sent(dip))
        assertEquals(0, output(run(SyncActions.STATUS)).getValue("waiting").jsonPrimitive.int)
    }

    @Test
    fun aChangeTheTeamOvertookBringsTheLayerInToDoItAgain() {
        shared("过期")
        server.change(layerId) { add(field("fA", "岩性", "string")) }
        val rename = """{"layer": "野外点", "field": "描述", "to": "备注"}"""
        assertEquals(SyncActions.STALE, (run(SyncActions.FIELD_RENAME, rename) as Outcome.Failed).code)
        assertEquals("fA", ids()["岩性"], "the layer as the team has it now")
        assertNull(ids()["备注"])
        output(run(SyncActions.FIELD_RENAME, rename))
        assertTrue(server.layers.getValue(layerId).fields.any { it.text("name") == "备注" })

        // A name another field of the team's has, though not here yet.
        server.change(layerId) { add(field("fB", "样品编号", "string")) }
        server.layers.getValue(layerId).version-- // as if this phone had the version: only the name stands in the way
        assertEquals(SyncActions.NAME_TAKEN, (run(SyncActions.FIELD_RENAME, """{"layer": "野外点", "field": "备注", "to": "样品编号"}""") as Outcome.Failed).code)
    }

    @Test
    fun aSharedLayerIsDeletedThereAndHereWithWhatItHadToSend() {
        shared("删图层")
        output(run(Workspace.LAYER_CREATE, """{"name": "泉点", "language": "zh"}"""))
        output(run(SyncActions.NOW))
        val spring = workspace.current!!.layers.single { it.name == "泉点" }.id
        edit("泉点") { add("泉点", """{"点名": "S001"}""") }
        assertEquals(1, output(run(SyncActions.STATUS)).getValue("waiting").jsonPrimitive.int)
        val delete = """{"layer": "泉点"}"""
        assertEquals(Workspace.ONLINE_ONLY, (run(Workspace.LAYER_DELETE, delete) as Outcome.Failed).code)
        output(run(SyncActions.LAYER_DELETE, delete))
        assertTrue(server.layers.getValue(spring).deleted)
        assertTrue(workspace.current!!.layers.none { it.id == spring })
        assertEquals(0, output(run(SyncActions.STATUS)).getValue("waiting").jsonPrimitive.int, "its new point goes nowhere")
        val pushes = server.pushes.size
        output(run(SyncActions.NOW))
        assertTrue(server.pushes.drop(pushes).none { it.text("layer") == spring })
    }

    @Test
    fun aLayerTheTeamDeletedIsHiddenHereAndComesBackRestored() {
        shared("团队删图层")
        val point = layerId
        server.layers.getValue(point).apply { deleted = true; seq = ++server.seq }
        output(run(SyncActions.NOW))
        assertTrue(workspace.current!!.layers.none { it.id == point }, "hidden with its features")
        assertTrue(workspace.current!!.hiddenLayers() == setOf(point))

        // Listed as the team deleted it, and brought back from here: restored there, shown again by the sync after.
        val listed = output(run(SyncActions.DELETED_LAYERS)).getValue("layers").jsonArray.single().jsonObject
        assertEquals(point to "野外点", listed.getValue("id").jsonPrimitive.content to listed.getValue("name").jsonPrimitive.content)
        output(run(SyncActions.LAYER_RESTORE, """{"id": "$point"}"""))
        assertTrue(!server.layers.getValue(point).deleted)
        output(run(SyncActions.NOW))
        assertEquals(listOf("D001"), workspace.current!!.target("野外点").store.features().map { it.properties["点名"]?.jsonPrimitive?.contentOrNull })
        assertTrue(workspace.current!!.hiddenLayers().isEmpty())
        assertTrue(output(run(SyncActions.DELETED_LAYERS)).getValue("layers").jsonArray.isEmpty())
    }

    @Test
    fun eachFeatureKnowsWhoLastEditedIt() {
        shared("编辑者")
        // A teammate's point comes in.
        val describe = ids().getValue("描述")
        server.seq++
        val at = """"by": "m2", "at": "2026-11-28T10:00:00Z", "seq": ${server.seq}"""
        server.rows += server.seq to """{"layer": "$layerId", "id": "r9", "conflicted": false, "deleted": null, "fields": {
            "$describe": {"value": "李四的点", $at}, "geom": {"value": {"type": "Point", "coordinates": [114.4, 30.6]}, $at}}}"""
        output(run(SyncActions.NOW))
        fun editors() = output(run(SyncActions.EDITORS, """{"layer": "野外点"}""")).getValue("editors").jsonArray.map { it.jsonObject }
            .associate { e -> e.getValue("fid").jsonPrimitive.long to (e["nickname"]?.jsonPrimitive?.content ?: "mine") }
        val mine = feature("野外点", "D001").fid
        val theirs = workspace.current!!.target("野外点").store.features().single { it.fid != mine }.fid
        assertEquals(mapOf(mine to "mine", theirs to "李四"), editors())

        // Edited here, it is this phone's.
        edit("野外点") { output(run(Editing.VALUES, """{"layer": "野外点", "fid": $theirs, "values": {"描述": "改过"}}""")) }
        assertEquals(mapOf(mine to "mine", theirs to "mine"), editors())
    }

    @Test
    fun whatTheTeamHasChangesWithTheTeamOnly() {
        shared("拦截")
        val shared = listOf(
            Workspace.FIELD_RENAME to """{"layer": "野外点", "field": "描述", "to": "备注"}""",
            Workspace.FIELD_DELETE to """{"layer": "野外点", "field": "描述"}""",
            Workspace.LAYER_DELETE to """{"layer": "野外点"}""",
        )
        for ((action, params) in shared) assertEquals(Workspace.ONLINE_ONLY, (run(action, params) as Outcome.Failed).code, action)
        assertNull(ids()["备注"])

        // What the workspace has not got yet is this phone's own; deleted, what it had to send goes nowhere.
        addField("岩性")
        edit("野外点") { setValues("野外点", "D001", """{"岩性": "灰岩"}""") }
        val rock = ids().getValue("岩性")
        output(run(Workspace.FIELD_RENAME, """{"layer": "野外点", "field": "岩性", "to": "岩石"}"""))
        output(run(Workspace.FIELD_DELETE, """{"layer": "野外点", "field": "岩石"}"""))
        output(run(Workspace.LAYER_CREATE, """{"name": "泉点", "language": "zh"}"""))
        edit("泉点") { add("泉点", """{"点名": "S001"}""") }
        output(run(Workspace.LAYER_DELETE, """{"layer": "泉点"}"""))
        assertEquals(0, structure())
        assertEquals(0, output(run(SyncActions.STATUS)).getValue("waiting").jsonPrimitive.int)
        output(run(SyncActions.NOW))
        assertEquals(emptyList(), sent(rock))
    }
}

private fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
