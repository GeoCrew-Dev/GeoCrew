package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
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
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.sync.Level
import org.geocrew.core.sync.MyAccess
import org.geocrew.core.sync.Narrowed
import org.geocrew.core.sync.Reply
import org.geocrew.core.sync.SyncClient
import org.geocrew.core.sync.Transport
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Joining a team's workspace, and the workspace's changes coming into the project (protocol v1 3.4, 8.2, 8.4).
@RunWith(AndroidJUnit4::class)
class SyncPullTest {
    // A server whose pulls give the pages set for each since; pushes it takes, keeping them.
    private class FakeServer : Transport {
        val pages = mutableMapOf<Long, String>()
        val backfills = mutableMapOf<String, String>() // pulls with layers=, by "since|layers"
        var backfillFails = false
        var workspaceInfo: String? = null // GET /workspaces/w2, when set
        var accessInfo: String? = null // GET /workspaces/w2/access, when set
        val pulls = mutableListOf<String>()
        val pushes = mutableListOf<JsonObject>()
        val resolved = mutableListOf<Pair<String, String>>()
        val files = mutableMapOf<String, ByteArray>()
        val fetched = mutableListOf<String>()
        var mute = false // changes are taken, and the answer lost
        var whilePulling: (() -> Unit)? = null // done once, while the next pull waits on this server

        override fun fetch(path: String, token: String?, from: Long, open: (whole: Boolean) -> OutputStream): Reply {
            val sha = path.substringAfterLast("/")
            fetched += sha
            val bytes = files[sha] ?: return Reply(404, """{"error": "not_uploaded", "message": "not up yet"}""")
            open(true).use { it.write(bytes) }
            return Reply(200, "")
        }

        override fun send(method: String, path: String, token: String?, body: String?): Reply = when {
            path == "/api/v1/info" -> Reply(200, """{"protocol": 1, "capabilities": ["sync"], "limits": {"max_push_batch": 100, "max_pull_batch": 100, "max_file_size": 1}}""")
            path == "/api/v1/join" -> Reply(200, """{"workspace": {"id": "w2", "name": "野外组", "leader": "m1"}, "member": {"id": "m2"}, "token": "t2"}""")
            path.contains("/changes?since=") -> {
                pulls += path
                whilePulling?.let { whilePulling = null; it() }
                val since = path.substringAfter("since=").substringBefore("&").toLong()
                val empty = """{"layers": [], "rows": [], "conflicts": [], "seq": $since, "more": false}"""
                if ("&layers=" in path && backfillFails) {
                    Reply(500, """{"error": "internal", "message": "down"}""")
                } else if ("&layers=" in path) {
                    Reply(200, backfills["$since|" + path.substringAfter("&layers=").substringBefore("&")] ?: empty)
                } else {
                    Reply(200, pages[since] ?: empty)
                }
            }
            path.endsWith("/rows") -> {
                val changes = Json.parseToJsonElement(body!!).jsonObject.getValue("changes").jsonArray.map { it.jsonObject }
                pushes += changes
                if (mute) throw IOException("the answer is lost")
                val results = buildJsonArray {
                    for (c in changes) add(buildJsonObject { put("id", c.getValue("id")); put("status", "applied"); put("seq", 100); put("conflicts", JsonArray(emptyList())) })
                }
                Reply(200, buildJsonObject { put("results", results); put("seq", 100) }.toString())
            }
            path.endsWith("/members") -> Reply(200, """[{"id": "m1", "nickname": "张三"}, {"id": "m2", "nickname": "李四"}]""")
            path == "/api/v1/workspaces/w2" && workspaceInfo != null -> Reply(200, workspaceInfo!!)
            path == "/api/v1/workspaces/w2/access" && accessInfo != null -> Reply(200, accessInfo!!)
            path.endsWith("/resolve") -> {
                val id = path.substringAfter("/conflicts/").substringBefore("/")
                resolved += id to Json.parseToJsonElement(body!!).jsonObject.getValue("choose").jsonPrimitive.content
                Reply(200, """{"conflict": {"id": "$id", "layer": "L1", "row": "r1", "seq": 7, "resolved": true, "kind": "value", "field": "f1"}}""")
            }
            else -> Reply(404, """{"error": "not_found", "message": "$path"}""")
        }
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-pull")
    private val server = FakeServer()
    private lateinit var registry: ActionRegistry
    private lateinit var workspace: Workspace

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        workspace = Workspace(Projects(root, File(context.noBackupFilesDir, "journals-pull").apply { deleteRecursively() }))
        val accounts = File(context.noBackupFilesDir, "sync-pull").apply { deleteRecursively() }
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            SyncActions(workspace, accounts, lock = this) { _, _ -> server }.actions.forEach(::register)
        }
    }

    // Another action, run while sync.now waits on the server: it may not wait on sync.now, which waits on it.
    private fun meanwhile(action: String, params: String = "{}"): Outcome = runBlocking {
        withTimeout(10_000) { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }
    }

    // Joined to a workspace of one layer, 野外点 (L1), with one row, r1 (D001), pulled to seq 5.
    private fun joined() {
        val layer = """{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 1, "seq": 1,
            "name": ${field("野外点", 1)}, "deleted": null,
            "fields": [{"id": "f1", "name": "点名", "type": "string"}, {"id": "f2", "name": "描述", "type": "string"}]}"""
        server.pages[0] = """{"layers": [$layer], "rows": [{"layer": "L1", "id": "r1", "conflicted": false, "deleted": null,
            "fields": {"f1": ${field("D001", 2)}, "geom": ${point(114.3, 2)}}}], "conflicts": [], "seq": 5, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        // What a teammate changed since: r1 renamed, and a new row, r2.
        server.pages[5] = """{"layers": [], "rows": [
            {"layer": "L1", "id": "r1", "conflicted": false, "deleted": null, "fields": {"f1": ${field("D001-改", 9)}}},
            {"layer": "L1", "id": "r2", "conflicted": false, "deleted": null, "fields": {"f1": ${field("D002", 9)}, "geom": ${point(114.4, 9)}}}],
            "conflicts": [], "seq": 9, "more": false}"""
    }

    private fun pulledTo(): Long? = workspace.current!!.data { ds ->
        rows(ds, "SELECT value FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = '${ProjectFormat.PULLED_KEY}'").firstOrNull()?.get("value")?.toLongOrNull()
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun output(outcome: Outcome): JsonObject {
        assertTrue(outcome is Outcome.Done, outcome.toString())
        return outcome.output.jsonObject
    }

    private fun field(value: String, seq: Long) = """{"value": "$value", "by": "m1", "at": "2026-11-28T10:00:00Z", "seq": $seq}"""

    private fun value(json: String, seq: Long) = """{"value": $json, "by": "m1", "at": "2026-11-28T10:00:00Z", "seq": $seq}"""

    private fun point(x: Double, seq: Long) = """{"value": {"type": "Point", "coordinates": [$x, 30.6]}, "by": "m1", "at": "2026-11-28T10:00:00Z", "seq": $seq}"""

    // The feature that row [row] is, by its 点名 and 描述 and longitude.
    private fun feature(row: String): Triple<String?, String?, Double>? {
        val project = workspace.current!!
        val layer = project.layers.single()
        val fid = project.data { Outbox.fidOf(it, layer.id, row) } ?: return null
        val f = project.target(layer.name).store.feature(fid) ?: return null
        val x = f.geometry!!.getValue("coordinates").jsonArray[0].jsonPrimitive.double
        return Triple(f.properties["点名"]?.jsonPrimitive?.contentOrNull, f.properties["描述"]?.jsonPrimitive?.contentOrNull, x)
    }

    @Test
    fun aMemberJoinsAndTheWorkspaceComesIn() {
        val layer = """{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 1, "seq": 1,
            "name": ${field("野外点", 1)}, "deleted": null,
            "fields": [{"id": "f1", "name": "点名", "type": "string"}, {"id": "f2", "name": "描述", "type": "string"}]}"""
        server.pages[0] = """{"layers": [$layer], "rows": [{"layer": "L1", "id": "r1", "conflicted": false, "deleted": null,
            "fields": {"f1": ${field("D001", 2)}, "geom": ${point(114.3, 2)}}}], "conflicts": [], "seq": 5, "more": true}"""
        server.pages[5] = """{"layers": [], "rows": [{"layer": "L1", "id": "r2", "conflicted": false, "deleted": null,
            "fields": {"f1": ${field("D002", 6)}, "f2": ${field("片麻岩", 6)}, "geom": ${point(114.4, 6)}}}],
            "conflicts": [{"id": "k1", "layer": "L1", "row": "r1", "seq": 7, "resolved": false, "kind": "value", "field": "f1",
              "kept": ${field("D001", 2)}, "lost": ${field("D009", 7)}}], "seq": 8, "more": false}"""

        val joined = output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        assertEquals(2, joined.getValue("pulled").jsonPrimitive.int)
        val project = workspace.current!!
        assertEquals("野外组", project.name, "a project named after the workspace")
        val made = project.layers.single()
        assertEquals("L1" to "野外点", made.id to made.name)
        assertEquals(mapOf("点名" to "f1", "描述" to "f2"), project.fieldIds("野外点"))
        assertEquals(Triple("D001", null, 114.3), feature("r1"))
        assertEquals(Triple("D002", "片麻岩", 114.4), feature("r2"))
        val conflict = project.data { rows(it, "SELECT row, kind, lost FROM geocrew_conflicts WHERE id = 'k1'") }.single()
        assertEquals("r1" to "value", conflict["row"] to conflict["kind"])
        assertTrue(conflict["lost"]!!.contains("D009"))
        assertEquals(true, output(run(SyncActions.STATUS)).getValue("linked").jsonPrimitive.content.toBoolean())

        // Others' changes come in: a value and a move, and a deletion.
        server.pages[8] = """{"layers": [], "rows": [
            {"layer": "L1", "id": "r1", "conflicted": false, "deleted": null, "fields": {"f1": ${field("D001-改", 9)}, "geom": ${point(114.31, 9)}}},
            {"layer": "L1", "id": "r2", "conflicted": false, "deleted": {"value": true, "by": "m1", "at": "2026-11-28T10:00:00Z", "seq": 9}, "fields": {"f1": ${field("D002", 6)}}}],
            "conflicts": [], "seq": 9, "more": false}"""
        val synced = output(run(SyncActions.NOW))
        assertEquals(2, synced.getValue("pulled").jsonPrimitive.int)
        assertEquals(Triple("D001-改", null, 114.31), feature("r1"))
        assertNull(feature("r2"), "deleted there, deleted here")
        assertTrue(server.pushes.isEmpty(), "what came in is not sent back")

        // A field this phone has yet to send keeps its value; the others come in.
        run(Editing.START, """{"layer": "野外点"}""")
        val fid = project.data { Outbox.fidOf(it, "L1", "r1") }!!
        run(Editing.VALUES, """{"layer": "野外点", "fid": $fid, "values": {"描述": "本机"}}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        server.pages[9] = """{"layers": [], "rows": [
            {"layer": "L1", "id": "r1", "conflicted": false, "deleted": null, "fields": {"f1": ${field("D001-再改", 10)}, "f2": ${field("远端", 10)}}}],
            "conflicts": [], "seq": 10, "more": false}"""
        val account = SyncAccount("http://fake", "w2", "m2", "t2")
        ProjectSync(project, SyncClient(server), account).pull(100)
        assertEquals(Triple("D001-再改", "本机", 114.31), feature("r1"))

        // Its change goes from the seq the row was at when it was edited: the server sees 远端 came alongside and keeps the later.
        run(SyncActions.NOW)
        val change = server.pushes.single()
        assertEquals("r1" to 9L, change.getValue("row").jsonPrimitive.content to change.getValue("base_seq").jsonPrimitive.long)
        assertEquals(setOf("f2"), change.getValue("set").jsonObject.keys)
    }

    @Test
    fun anEditStartedWhileAPullWaitsKeepsThePageOutTillItIsSaved() {
        joined()
        val fid = workspace.current!!.data { Outbox.fidOf(it, "L1", "r1") }!!
        val meantime = ArrayList<Outcome>()
        server.whilePulling = {
            meantime += meanwhile(Editing.START, """{"layer": "野外点"}""")
            meantime += meanwhile(Editing.VALUES, """{"layer": "野外点", "fid": $fid, "values": {"描述": "花岗岩"}}""")
        }
        val synced = output(run(SyncActions.NOW))
        meantime.forEach { assertTrue(it is Outcome.Done, it.toString()) }
        // The page waits: nothing of it written, the pull not marked further, the edit as the geologist made it.
        assertEquals(JsonNull, synced.getValue("pulled"))
        assertEquals(Triple("D001", null, 114.3), feature("r1"))
        assertNull(feature("r2"))
        assertEquals(5L, pulledTo())
        assertEquals("花岗岩", workspace.editing.features("野外点")?.single { it.fid == fid }?.properties?.get("描述")?.jsonPrimitive?.contentOrNull)

        // Saved, then synced: the edit goes, the page comes, the edit stays.
        output(run(Editing.SAVE, """{"layer": "野外点"}"""))
        assertEquals(2, output(run(SyncActions.NOW)).getValue("pulled").jsonPrimitive.int)
        assertTrue(server.pulls.last().contains("since=5"), server.pulls.toString())
        assertEquals(Triple("D001-改", "花岗岩", 114.3), feature("r1"))
        assertEquals(Triple("D002", null, 114.4), feature("r2"))
        assertEquals(setOf("f2"), server.pushes.single().getValue("set").jsonObject.keys)
        assertEquals(9L, pulledTo())
    }

    @Test
    fun aSecondSyncWhileOneWaitsIsBusyAndDoesNothing() {
        joined()
        var second: Outcome? = null
        server.whilePulling = { second = meanwhile(SyncActions.NOW) }
        val pullsBefore = server.pulls.size
        assertEquals(2, output(run(SyncActions.NOW)).getValue("pulled").jsonPrimitive.int)
        assertEquals(SyncActions.BUSY, (second as? Outcome.Failed)?.code, second.toString())
        assertEquals(pullsBefore + 1, server.pulls.size, "the second asked the server nothing")
        // Once the first is done, a sync goes again.
        assertTrue(run(SyncActions.NOW) is Outcome.Done)
    }

    // A field added opens the project's file again: the same project, so the sync goes on with it.
    @Test
    fun aFieldAddedWhileAPullWaitsDoesNotStopTheSync() {
        joined()
        var added: Outcome? = null
        server.whilePulling = { added = meanwhile(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "岩性", "type": "string"}""") }
        assertEquals(2, output(run(SyncActions.NOW)).getValue("pulled").jsonPrimitive.int)
        assertTrue(added is Outcome.Done, added.toString())
        assertEquals("D001-改", feature("r1")?.first)
        assertTrue("岩性" in workspace.current!!.fieldIds("野外点"))
        assertEquals(9L, pulledTo())
    }

    // The team's new name for the layer ends the undo history when it is taken, not what the user does after it.
    @Test
    fun anEditMadeAfterAPageRenamedALayerCanStillBeUndone() {
        joined()
        val fid = workspace.current!!.data { Outbox.fidOf(it, "L1", "r1") }!!
        server.pages[5] = """{"layers": [{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 1, "seq": 8,
            "name": ${field("露头点", 8)}, "deleted": null,
            "fields": [{"id": "f1", "name": "点名", "type": "string"}, {"id": "f2", "name": "描述", "type": "string"}]}],
            "rows": [], "conflicts": [], "seq": 8, "more": true}"""
        val meantime = ArrayList<Outcome>()
        server.whilePulling = {
            server.whilePulling = {
                meantime += meanwhile(Editing.START, """{"layer": "露头点"}""")
                meantime += meanwhile(Editing.VALUES, """{"layer": "露头点", "fid": $fid, "values": {"描述": "改错了"}}""")
            }
        }
        output(run(SyncActions.NOW))
        assertEquals(2, meantime.size)
        meantime.forEach { assertTrue(it is Outcome.Done, it.toString()) }
        assertTrue(registry.canUndo(Workspace.PROJECT_SCOPE))
        assertTrue(run(ActionRegistry.UNDO, """{"scope": "${Workspace.PROJECT_SCOPE}"}""") is Outcome.Done)
        assertTrue(!workspace.editing.isModified("露头点"))
    }

    @Test
    fun aLayerRenamedOrDeletedWhileAPullWaitsCrashesNothing() {
        joined()
        var renamed: Outcome? = null
        server.whilePulling = { renamed = meanwhile(Workspace.LAYER_RENAME, """{"layer": "野外点", "to": "露头点"}""") }
        val first = run(SyncActions.NOW)
        assertTrue(renamed != null)
        assertTrue(first is Outcome.Done, first.toString())
        assertTrue(workspace.current != null)

        var deleted: Outcome? = null
        val name = workspace.current!!.layers.single().name
        server.pages[9] = """{"layers": [], "rows": [{"layer": "L1", "id": "r3", "conflicted": false, "deleted": null,
            "fields": {"f1": ${field("D003", 10)}, "geom": ${point(114.5, 10)}}}], "conflicts": [], "seq": 10, "more": false}"""
        server.whilePulling = { deleted = meanwhile(Workspace.LAYER_DELETE, """{"layer": "$name"}""") }
        val second = run(SyncActions.NOW)
        assertTrue(deleted != null)
        assertTrue(second is Outcome.Done || (second as Outcome.Failed).code != "error", second.toString())
        // The project still opens and syncs.
        val project = workspace.current!!.name
        run(Workspace.CLOSE)
        output(run(Workspace.OPEN, """{"name": "$project"}"""))
        val third = run(SyncActions.NOW)
        assertTrue(third is Outcome.Done || (third as Outcome.Failed).code != "error", third.toString())
    }

    @Test
    fun layersSeenAnewArePulledAgainFromTheStart() {
        fun layer(id: String, name: String) = """{"id": "$id", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 1, "seq": 1,
            "name": ${field(name, 1)}, "deleted": null, "fields": [{"id": "f1", "name": "点名", "type": "string"}]}"""
        fun row(layer: String, id: String, seq: Long) =
            """{"layer": "$layer", "id": "$id", "conflicted": false, "deleted": null, "fields": {"f1": ${field(id, seq)}, "geom": ${point(114.3, seq)}}}"""
        // Joined while only 野外点 showed; 钻孔 and its holes were there already, hidden from this member.
        server.pages[0] = """{"layers": [${layer("L1", "野外点")}], "rows": [${row("L1", "r1", 2)}], "conflicts": [], "seq": 5, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        val project = workspace.current!!

        // 钻孔 shows now (protocol v1 10.4): its layer and rows are older than seq 5, so only a pull from the start brings them.
        server.backfills["0|L2"] = """{"layers": [${layer("L2", "钻孔")}], "rows": [${row("L2", "h1", 3)}], "conflicts": [], "seq": 3, "more": true}"""
        server.backfills["3|L2"] = """{"layers": [], "rows": [${row("L2", "h2", 4)}], "conflicts": [], "seq": 5, "more": false}"""
        val sync = ProjectSync(project, SyncClient(server), SyncAccount("http://fake", "w2", "m2", "t2"))
        sync.queueBackfill(setOf("L2"))
        val pulled = sync.pull(100)
        assertEquals(2, pulled.rows)
        assertEquals(setOf("L1", "L2"), project.layers.map { it.id }.toSet())
        assertTrue(project.data { Outbox.fidOf(it, "L2", "h1") } != null && project.data { Outbox.fidOf(it, "L2", "h2") } != null)
        project.data { ds ->
            val kept = rows(ds, "SELECT key, value FROM ${ProjectFormat.PROJECT_TABLE}").associate { it["key"] to it["value"] }
            assertEquals("5", kept[ProjectFormat.PULLED_KEY], "the backfill's seq is not the project's")
            assertNull(kept[ProjectFormat.BACKFILL_KEY], "done, so no longer queued")
        }

        // Done once: the next pull asks for no layers.
        server.pulls.clear()
        sync.pull(100)
        assertTrue(server.pulls.none { "layers=" in it }, server.pulls.toString())
    }

    @Test
    fun accessWidenedOnTheMembersPageIsStillPulledAgain() {
        fun layer(id: String, name: String) = """{"id": "$id", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 1, "seq": 1,
            "name": ${field(name, 1)}, "deleted": null, "fields": [{"id": "f1", "name": "点名", "type": "string"}]}"""
        fun row(layer: String, id: String, seq: Long) =
            """{"layer": "$layer", "id": "$id", "conflicted": false, "deleted": null, "fields": {"f1": ${field(id, seq)}, "geom": ${point(114.3, seq)}}}"""
        fun access(version: Int, layers: String) =
            """{"access_version": $version, "leader": false, "permissions": {"view_rows": "all", "keep_rows": "all"}, "layers": {$layers}}"""
        server.workspaceInfo = """{"id": "w2", "name": "野外组", "leader": "m1", "access_version": 1}"""
        server.accessInfo = access(1, """"L1": {"view_rows": "all"}""")
        server.pages[0] = """{"layers": [${layer("L1", "野外点")}], "rows": [${row("L1", "r1", 2)}], "conflicts": [], "seq": 5, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        val project = workspace.current!!

        // 钻孔 shows now. The members page comes to know it first and keeps the new access: the next sync still pulls it
        // again from the start (protocol v1 10.4), though it finds the access it has unchanged.
        server.workspaceInfo = """{"id": "w2", "name": "野外组", "leader": "m1", "access_version": 2}"""
        server.accessInfo = access(2, """"L1": {"view_rows": "all"}, "L2": {"view_rows": "all"}""")
        server.backfills["0|L2"] = """{"layers": [${layer("L2", "钻孔")}], "rows": [${row("L2", "h1", 3)}], "conflicts": [], "seq": 5, "more": false}"""
        output(run(SyncActions.MEMBERS))
        output(run(SyncActions.NOW))
        assertTrue(project.data { Outbox.fidOf(it, "L2", "h1") } != null, server.pulls.toString())
    }

    private fun shared(id: String, name: String) = """{"id": "$id", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 1, "seq": 1,
        "name": ${field(name, 1)}, "deleted": null, "fields": [{"id": "f1", "name": "点名", "type": "string"}]}"""

    // Row [id] of [layer], made by member [owner]; this phone is m2.
    private fun made(layer: String, id: String, owner: String, seq: Long) =
        """{"layer": "$layer", "id": "$id", "owner": "$owner", "conflicted": false, "deleted": null, "fields": {"f1": ${field(id, seq)}, "geom": ${point(114.3, seq)}}}"""

    private fun photo(id: String, layer: String, row: String, seq: Long) = """{"layer": "attachments", "id": "$id", "conflicted": false, "deleted": null,
        "fields": {"target_layer": ${value("\"$layer\"", seq)}, "target_row": ${value("\"$row\"", seq)}, "file": ${value("\"${"0".repeat(64)}\"", seq)},
        "thumb": ${value("null", seq)}, "type": ${value("\"image/jpeg\"", seq)}, "size": ${value("18", seq)},
        "name": ${value("\"$id.jpg\"", seq)}, "meta": ${value("null", seq)}}}"""

    // This member's access at [version], seeing [layers] (id to view_rows).
    private fun accessSeeing(version: Int, layers: Map<String, String>) =
        """{"access_version": $version, "leader": false, "permissions": {"view_rows": "all", "keep_rows": "all"}, "layers": {""" +
            layers.entries.joinToString { (id, view) -> """"$id": {"view_layer": true, "view_rows": "$view"}""" } + "}}"

    private fun here(layer: String, row: String): Boolean {
        val project = workspace.current!!
        val l = project.layers.first { it.id == layer }
        val fid = project.data { Outbox.fidOf(it, layer, row) } ?: return false
        return project.target(l.name).store.feature(fid) != null
    }

    private fun attachments(): List<String?> = workspace.current!!.data { rows(it, "SELECT uuid FROM geocrew_attachments ORDER BY uuid") }.map { it["uuid"] }

    @Test
    fun rowsOfOthersGoWhenOnlyOnesOwnShowAndOnesOwnStay() {
        server.workspaceInfo = """{"id": "w2", "name": "野外组", "leader": "m1", "access_version": 1}"""
        server.accessInfo = accessSeeing(1, mapOf("L1" to "all", "L2" to "all"))
        server.pages[0] = """{"layers": [${shared("L1", "野外点")}, ${shared("L2", "钻孔")}], "rows": [
            ${made("L1", "r1", "m1", 2)}, ${made("L1", "r2", "m2", 3)}, ${made("L2", "h1", "m1", 4)},
            ${photo("a1", "L1", "r1", 5)}, ${photo("a2", "L1", "r2", 5)}], "conflicts": [], "seq": 5, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        assertTrue(here("L1", "r1") && here("L1", "r2") && here("L2", "h1"))
        assertEquals(listOf("a1", "a2"), attachments())

        // 野外点 now shows this member only the rows they made (protocol v1 10.4 step 2): 张三's goes, with its photo.
        server.workspaceInfo = """{"id": "w2", "name": "野外组", "leader": "m1", "access_version": 2}"""
        server.accessInfo = accessSeeing(2, mapOf("L1" to "own", "L2" to "all"))
        output(run(SyncActions.NOW))
        assertFalse(here("L1", "r1"), "张三's row goes")
        assertTrue(here("L1", "r2"), "one's own stays")
        assertTrue(here("L2", "h1"), "a layer still seen whole keeps everyone's rows")
        assertEquals(listOf("a2"), attachments(), "the photo on one's own row stays")
        val project = workspace.current!!
        assertNull(project.data { Outbox.fidOf(it, "L1", "r1") }, "its row id goes too")
        assertEquals(setOf("L1", "L2"), project.layers.map { it.id }.toSet())
        project.data { ds ->
            val kept = rows(ds, "SELECT key, value FROM ${ProjectFormat.PROJECT_TABLE}").associate { it["key"] to it["value"] }
            assertNull(kept[ProjectFormat.NARROWED_KEY], "done, so no longer queued")
        }

        // Done once: the next sync takes nothing more.
        output(run(SyncActions.NOW))
        assertTrue(here("L1", "r2") && here("L2", "h1"))
        // Off this phone only: the team's copy is never told to go.
        assertTrue(server.pushes.isEmpty(), "nothing is sent: ${server.pushes}")
    }

    @Test
    fun aLayerNoLongerSeenLosesTheOthersRows() {
        server.workspaceInfo = """{"id": "w2", "name": "野外组", "leader": "m1", "access_version": 1}"""
        server.accessInfo = accessSeeing(1, mapOf("L1" to "all", "L2" to "all"))
        server.pages[0] = """{"layers": [${shared("L1", "野外点")}, ${shared("L2", "钻孔")}], "rows": [
            ${made("L1", "r1", "m1", 2)}, ${made("L2", "h1", "m1", 3)}, ${made("L2", "h2", "m2", 4)}, ${photo("a1", "L2", "h1", 5)}],
            "conflicts": [], "seq": 5, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        assertTrue(here("L2", "h1") && here("L2", "h2"))

        // 钻孔 is no longer seen at all.
        server.workspaceInfo = """{"id": "w2", "name": "野外组", "leader": "m1", "access_version": 2}"""
        server.accessInfo = accessSeeing(2, mapOf("L1" to "all"))
        output(run(SyncActions.NOW))
        assertFalse(here("L2", "h1"), "张三's hole goes")
        assertTrue(attachments().isEmpty(), "with its photo")
        assertTrue(here("L2", "h2"), "the hole this member made stays")
        assertTrue(here("L1", "r1"), "other layers are not touched")
        assertEquals(setOf("L1", "L2"), workspace.current!!.layers.map { it.id }.toSet(), "the layer itself stays")
        output(run(SyncActions.NOW))
        assertTrue(server.pushes.isEmpty(), "nothing is sent: ${server.pushes}")
    }

    @Test
    fun aRowNoLongerSeenWithAnEditNotSentStaysTheEditMarkedNotAccepted() {
        server.pages[0] = """{"layers": [${shared("L1", "野外点")}], "rows": [
            ${made("L1", "r1", "m1", 2)}, ${made("L1", "r2", "m1", 3)}, ${made("L1", "r3", "m2", 4)}], "conflicts": [], "seq": 5, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        val project = workspace.current!!
        // This member edited 张三's r1 and has not sent it yet when only their own rows come to show.
        val r1 = project.data { Outbox.fidOf(it, "L1", "r1") }!!
        run(Editing.START, """{"layer": "野外点"}""")
        output(run(Editing.VALUES, """{"layer": "野外点", "fid": $r1, "values": {"点名": "改过"}}"""))
        output(run(Editing.SAVE, """{"layer": "野外点"}"""))
        val sync = ProjectSync(project, SyncClient(server), SyncAccount("http://fake", "w2", "m2", "t2"))
        val now = MyAccess(2, false, mapOf("view_rows" to Level.ALL), mapOf("L1" to mapOf("view_layer" to Level.ALL, "view_rows" to Level.OWN)))
        ProjectSync.queueNarrowing(project, Narrowed(ownOnly = setOf("L1")), now)
        sync.pull(100)

        assertTrue(here("L1", "r1"), "the row with the edit stays")
        assertEquals("改过", project.target("野外点").store.feature(r1)!!.properties["点名"]?.jsonPrimitive?.contentOrNull, "and so does the edit")
        assertFalse(here("L1", "r2"), "张三's other row goes")
        assertTrue(here("L1", "r3"), "one's own stays")
        val refused = Rejected.list(project).single().jsonObject
        assertEquals("forbidden", refused.getValue("reason").jsonPrimitive.content, "not accepted, not dropped (protocol v1 4.6)")
        assertEquals(listOf("点名"), refused.getValue("fields").jsonArray.map { it.jsonPrimitive.content })
        assertTrue(project.data { Outbox.pending(it) }.isEmpty(), "sent no more")
    }

    @Test
    fun rowsThatComeBeforeTheirLayerAreNotLost() {
        // 野外点 was renamed at seq 6, so the page with its first row (seq 2) does not carry it (protocol v1 8.2).
        val layer = """{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 1, "seq": 6,
            "name": ${field("野外点", 6)}, "deleted": null, "fields": [{"id": "f1", "name": "点名", "type": "string"}]}"""
        fun row(id: String, seq: Long) =
            """{"layer": "L1", "id": "$id", "conflicted": false, "deleted": null, "fields": {"f1": ${field(id, seq)}, "geom": ${point(114.3, seq)}}}"""
        server.pages[0] = """{"layers": [], "rows": [${row("r1", 2)}], "conflicts": [], "seq": 5, "more": true}"""
        server.pages[5] = """{"layers": [$layer], "rows": [${row("r2", 7)}], "conflicts": [], "seq": 8, "more": false}"""
        server.backfills["0|L1"] = """{"layers": [$layer], "rows": [${row("r1", 2)}, ${row("r2", 7)}], "conflicts": [], "seq": 8, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        val project = workspace.current!!
        assertTrue(project.data { Outbox.fidOf(it, "L1", "r1") } != null, "pulled again from the start once its layer was made")
        assertTrue(project.data { Outbox.fidOf(it, "L1", "r2") } != null)
        project.data { ds ->
            val kept = rows(ds, "SELECT key, value FROM ${ProjectFormat.PROJECT_TABLE}").associate { it["key"] to it["value"] }
            assertEquals("8", kept[ProjectFormat.PULLED_KEY])
            assertNull(kept[ProjectFormat.BACKFILL_KEY], "done, so no longer queued")
        }
    }

    @Test
    fun aBackfillThatFailsWaitsAndThePullStands() {
        val layer = """{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 1, "seq": 1,
            "name": ${field("野外点", 1)}, "deleted": null, "fields": [{"id": "f1", "name": "点名", "type": "string"}]}"""
        fun row(id: String, seq: Long) =
            """{"layer": "L1", "id": "$id", "conflicted": false, "deleted": null, "fields": {"f1": ${field(id, seq)}, "geom": ${point(114.3, seq)}}}"""
        server.pages[0] = """{"layers": [$layer], "rows": [${row("r1", 2)}], "conflicts": [], "seq": 5, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        val project = workspace.current!!

        server.backfillFails = true
        server.pages[5] = """{"layers": [], "rows": [${row("r2", 6)}], "conflicts": [], "seq": 6, "more": false}"""
        val sync = ProjectSync(project, SyncClient(server), SyncAccount("http://fake", "w2", "m2", "t2"))
        sync.queueBackfill(setOf("L2"))
        assertEquals(1, sync.pull(100).rows, "the pull before the backfill stands")
        project.data { ds ->
            val kept = rows(ds, "SELECT key, value FROM ${ProjectFormat.PROJECT_TABLE}").associate { it["key"] to it["value"] }
            assertEquals("6", kept[ProjectFormat.PULLED_KEY])
            assertEquals("L2", kept[ProjectFormat.BACKFILL_KEY], "left for the next sync")
        }
    }

    @Test
    fun aPlaceInConflictComesInTheCrsAsked() {
        val layer = """{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 1, "seq": 1,
            "name": ${field("野外点", 1)}, "deleted": null, "fields": [{"id": "f1", "name": "点名", "type": "string"}]}"""
        server.pages[0] = """{"layers": [$layer], "rows": [{"layer": "L1", "id": "r1", "conflicted": true, "deleted": null,
            "fields": {"f1": ${field("D001", 2)}, "geom": ${point(114.3, 2)}}}],
            "conflicts": [{"id": "k2", "layer": "L1", "row": "r1", "seq": 7, "resolved": false, "kind": "value", "field": "geom",
              "kept": ${point(114.3, 2)}, "lost": ${point(114.4, 7)}}], "seq": 8, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        fun lost(params: String) = output(run(SyncActions.CONFLICTS, params)).getValue("conflicts").jsonArray.single().jsonObject
            .getValue("lost").jsonObject.getValue("value").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
        assertEquals(listOf(114.4, 30.6), lost("{}"), "in the layer's CRS")
        // In Web Mercator: about 12.73 million metres east, 3.58 million north.
        val (x, y) = lost("""{"srs": "EPSG:3857"}""")
        assertTrue(x in 1.27e7..1.28e7 && y in 3.5e6..3.65e6, "$x $y")
    }

    // The team has a deletion of this phone's, refused as the row was changed meanwhile, and the answer was lost: the row
    // comes in with a pull after the deletion is answered for, not with settling a conflict before, which would go past it.
    @Test
    fun settlingAConflictPullsNothingPastAChangeWithNoAnswer() {
        fun page(rows: String, seq: Long) = """{"layers": [], "rows": [$rows], "conflicts": [], "seq": $seq, "more": false}"""
        fun row(seq: Long, name: String) = """{"layer": "L1", "id": "r1", "conflicted": true, "deleted": null, "fields": {"f1": ${field(name, seq)}, "geom": ${point(114.3, seq)}}}"""
        server.pages[0] = """{"layers": [${shared("L1", "野外点")}], "rows": [${made("L1", "r1", "m1", 2)}, ${made("L1", "r2", "m1", 2)}],
            "conflicts": [{"id": "k1", "layer": "L1", "row": "r2", "seq": 3, "resolved": false, "kind": "value", "field": "f1",
              "kept": ${field("r2", 2)}, "lost": {"value": "D009", "by": "m2", "at": "2026-11-28T09:00:00Z", "seq": 3}}], "seq": 3, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.DELETE, """{"layer": "野外点", "fid": ${workspace.current!!.data { Outbox.fidOf(it, "L1", "r1") }}}""")
        output(run(Editing.SAVE, """{"layer": "野外点"}"""))
        server.mute = true
        assertEquals(SyncActions.OFFLINE, (run(SyncActions.NOW) as Outcome.Failed).code)
        server.mute = false
        server.pages[3] = page(row(4, "队友改过"), 4)
        val settled = output(run(SyncActions.RESOLVE, """{"conflict": "k1", "choose": "lost"}"""))
        assertTrue(settled["pulled"] is JsonNull, settled.toString())
        output(run(SyncActions.NOW))
        assertTrue(here("L1", "r1"), "back, as the team kept it")
    }

    @Test
    fun aConflictIsListedAndSettled() {
        val layer = """{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 1, "seq": 1,
            "name": ${field("野外点", 1)}, "deleted": null, "fields": [{"id": "f1", "name": "点名", "type": "string"}]}"""
        val mine = """{"value": "D009", "by": "m2", "at": "2026-11-28T09:00:00Z", "seq": 7}"""
        server.pages[0] = """{"layers": [$layer], "rows": [{"layer": "L1", "id": "r1", "conflicted": true, "deleted": null,
            "fields": {"f1": ${field("D001", 2)}, "geom": ${point(114.3, 2)}}}],
            "conflicts": [{"id": "k1", "layer": "L1", "row": "r1", "seq": 7, "resolved": false, "kind": "value", "field": "f1",
              "kept": ${field("D001", 2)}, "lost": $mine}], "seq": 8, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        assertEquals(1, output(run(SyncActions.STATUS)).getValue("conflicts").jsonPrimitive.int)

        // Where it is and the two values, each with whose it is: the nicknames as the server lists them.
        val c = output(run(SyncActions.CONFLICTS)).getValue("conflicts").jsonArray.single().jsonObject
        assertEquals("k1", c.getValue("id").jsonPrimitive.content)
        assertEquals("value" to "点名", c.getValue("kind").jsonPrimitive.content to c.getValue("field").jsonPrimitive.content)
        assertEquals("野外点" to "D001", c.getValue("layer").jsonPrimitive.content to c.getValue("name").jsonPrimitive.content)
        val kept = c.getValue("kept").jsonObject
        val lost = c.getValue("lost").jsonObject
        assertEquals(Triple("D001", "张三", false), Triple(kept.getValue("value").jsonPrimitive.content, kept.getValue("by").jsonPrimitive.content, kept.getValue("mine").jsonPrimitive.content.toBoolean()))
        assertEquals(Triple("D009", "李四", true), Triple(lost.getValue("value").jsonPrimitive.content, lost.getValue("by").jsonPrimitive.content, lost.getValue("mine").jsonPrimitive.content.toBoolean()))
        // One side is this phone's, so it may settle it (protocol v1 8.3); a member on neither side, not the leader, may not.
        assertTrue(c.getValue("settles").jsonPrimitive.content.toBoolean())
        workspace.current!!.data { it.sql("UPDATE geocrew_conflicts SET lost = replace(lost, '\"m2\"', '\"m9\"') WHERE id = 'k1'") }
        val others = output(run(SyncActions.CONFLICTS)).getValue("conflicts").jsonArray.single().jsonObject
        assertFalse(others.getValue("settles").jsonPrimitive.content.toBoolean())
        // A deletion somebody's edit stopped: the one who edited is a side too (protocol v1 6.5).
        workspace.current!!.data { it.sql("UPDATE geocrew_conflicts SET kept = replace(kept, '\"m1\"', '\"m2\"') WHERE id = 'k1'") }
        val mineKept = output(run(SyncActions.CONFLICTS)).getValue("conflicts").jsonArray.single().jsonObject
        assertTrue(mineKept.getValue("settles").jsonPrimitive.content.toBoolean())
        workspace.current!!.data { it.sql("UPDATE geocrew_conflicts SET kept = replace(kept, '\"m2\"', '\"m1\"') WHERE id = 'k1'") }
        workspace.current!!.data { it.sql("UPDATE geocrew_conflicts SET lost = replace(lost, '\"m9\"', '\"m2\"') WHERE id = 'k1'") }

        // The lost value back: the server makes the change, and it comes in at once.
        server.pages[8] = """{"layers": [], "rows": [{"layer": "L1", "id": "r1", "conflicted": false, "deleted": null,
            "fields": {"f1": {"value": "D009", "by": "m2", "at": "2026-11-28T11:00:00Z", "seq": 9}}}], "conflicts": [], "seq": 9, "more": false}"""
        val settled = output(run(SyncActions.RESOLVE, """{"conflict": "k1", "choose": "lost"}"""))
        assertEquals(listOf("k1" to "lost"), server.resolved)
        assertEquals(0 to 1, settled.getValue("open_conflicts").jsonPrimitive.int to settled.getValue("pulled").jsonPrimitive.int)
        assertEquals("D009", feature("r1")!!.first)
        assertTrue(output(run(SyncActions.CONFLICTS)).getValue("conflicts").jsonArray.isEmpty())

        // Keeping a value changes nothing here: no pull, the record only settled.
        workspace.current!!.data { it.sql("UPDATE geocrew_conflicts SET resolved = 0 WHERE id = 'k1'") }
        val keeping = output(run(SyncActions.RESOLVE, """{"conflict": "k1", "choose": "kept"}"""))
        assertEquals("k1" to "kept", server.resolved.last())
        assertTrue(keeping["pulled"] is JsonNull, keeping.toString())
        assertEquals(0, keeping.getValue("open_conflicts").jsonPrimitive.int)
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test
    fun aTeammatesPhotoComesOnItsFeatureTheThumbnailAtOnceTheOriginalWhenOpened() {
        val original = "the original photo".toByteArray()
        val thumb = "its thumbnail".toByteArray()
        val late = "a photo whose feature comes later".toByteArray()
        server.files[sha(original)] = original
        server.files[sha(thumb)] = thumb
        val layer = """{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 1, "seq": 1,
            "name": ${field("野外点", 1)}, "deleted": null, "fields": [{"id": "f1", "name": "点名", "type": "string"}]}"""
        fun attachment(id: String, row: String, file: String, thumbOf: String?, seq: Long) = """{"layer": "attachments", "id": "$id", "conflicted": false, "deleted": null,
            "fields": {"target_layer": ${value("\"L1\"", seq)}, "target_row": ${value("\"$row\"", seq)}, "file": ${value("\"$file\"", seq)},
            "thumb": ${value(thumbOf?.let { "\"$it\"" } ?: "null", seq)}, "type": ${value("\"image/jpeg\"", seq)}, "size": ${value("18", seq)},
            "name": ${value("\"D001.jpg\"", seq)}, "meta": ${value("null", seq)}}}"""
        // The second photo's feature was changed after it: it comes in a later page.
        server.pages[0] = """{"layers": [$layer], "rows": [
            {"layer": "L1", "id": "r1", "conflicted": false, "deleted": null, "fields": {"f1": ${field("D001", 2)}, "geom": ${point(114.3, 2)}}},
            ${attachment("a1", "r1", sha(original), sha(thumb), 3)},
            ${attachment("a2", "r2", sha(late), null, 5)}], "conflicts": [], "seq": 5, "more": true}"""
        server.pages[5] = """{"layers": [], "rows": [
            {"layer": "L1", "id": "r2", "conflicted": false, "deleted": null, "fields": {"f1": ${field("D002", 6)}, "geom": ${point(114.4, 6)}}}],
            "conflicts": [], "seq": 6, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))

        val project = workspace.current!!
        val store = project.target("野外点").store
        fun on(row: String) = store.attachments(project.data { Outbox.fidOf(it, "L1", row) }!!)
        assertEquals(listOf("a1" to sha(original)), on("r1").map { it.id to it.file })
        assertEquals(listOf("a2"), on("r2").map { it.id }, "the photo waited for its feature")
        // The thumbnail came with the pull; the originals did not.
        assertTrue(File(project.attachments, sha(thumb) + ".jpg").readBytes().contentEquals(thumb))
        assertFalse(File(project.attachments, sha(original) + ".jpg").exists())
        assertEquals(listOf(sha(thumb)), server.fetched)

        // Opened: the original comes.
        val fetched = output(run(SyncActions.FILE, """{"file": "${sha(original)}", "type": "image/jpeg"}"""))
        assertTrue(File(fetched.getValue("path").jsonPrimitive.content).readBytes().contentEquals(original))
        // One not up yet says so.
        assertEquals(SyncActions.NOT_UPLOADED, (run(SyncActions.FILE, """{"file": "${sha(late)}", "type": "image/jpeg"}""") as Outcome.Failed).code)
        assertEquals(SyncActions.BAD_REQUEST, (run(SyncActions.FILE, """{"file": "../../x", "type": "image/jpeg"}""") as Outcome.Failed).code)

        // Taken off by the teammate: it goes here too. A deleted row keeps its fields (protocol v1 6.1).
        val gone = attachment("a1", "r1", sha(original), sha(thumb), 3)
            .replace(""""deleted": null""", """"deleted": {"value": true, "by": "m1", "at": "2026-11-28T10:00:00Z", "seq": 7}""")
        server.pages[6] = """{"layers": [], "rows": [$gone], "conflicts": [], "seq": 7, "more": false}"""
        output(run(SyncActions.NOW))
        assertTrue(on("r1").isEmpty())

        // A photo for a feature deleted here waits: it is not put on the fid, which a new feature may get.
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.DELETE, """{"layer": "野外点", "fid": ${project.data { Outbox.fidOf(it, "L1", "r2") }}}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        server.pages[7] = """{"layers": [], "rows": [${attachment("a3", "r2", sha(original), null, 8)}], "conflicts": [], "seq": 8, "more": false}"""
        output(run(SyncActions.NOW))
        assertTrue(project.data { rows(it, "SELECT uuid FROM geocrew_attachments WHERE uuid = 'a3'") }.isEmpty(), "not on the deleted feature")
        assertEquals(1, project.data { rows(it, "SELECT uuid FROM geocrew_pending_attachments WHERE uuid = 'a3'") }.size, "waiting for it")
    }

    @Test
    fun aPhotoWaitingForAFeatureDeletedOnTheServerWaitsForItToComeBack() {
        val layer = """{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 1, "seq": 1,
            "name": ${field("野外点", 1)}, "deleted": null, "fields": [{"id": "f1", "name": "点名", "type": "string"}]}"""
        fun attachment(id: String, row: String, seq: Long) = """{"layer": "attachments", "id": "$id", "conflicted": false, "deleted": null,
            "fields": {"target_layer": ${value("\"L1\"", seq)}, "target_row": ${value("\"$row\"", seq)}, "file": ${value("\"${"0".repeat(64)}\"", seq)},
            "thumb": ${value("null", seq)}, "type": ${value("\"image/jpeg\"", seq)}, "size": ${value("18", seq)},
            "name": ${value("\"D002.jpg\"", seq)}, "meta": ${value("null", seq)}}}"""
        // Photos come before their features: r2's and r3's.
        server.pages[0] = """{"layers": [$layer], "rows": [
            {"layer": "L1", "id": "r1", "conflicted": false, "deleted": null, "fields": {"f1": ${field("D001", 2)}, "geom": ${point(114.3, 2)}}},
            ${attachment("a2", "r2", 3)}, ${attachment("a3", "r3", 4)}], "conflicts": [], "seq": 5, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        val project = workspace.current!!
        fun pending() = project.data { rows(it, "SELECT uuid FROM geocrew_pending_attachments ORDER BY uuid") }.map { it["uuid"] }
        assertEquals(listOf("a2", "a3"), pending())

        // r2 comes deleted: its photo waits on, as r3's does.
        server.pages[5] = """{"layers": [], "rows": [
            {"layer": "L1", "id": "r2", "conflicted": false, "deleted": {"value": true, "by": "m1", "at": "2026-11-28T10:00:00Z", "seq": 6},
             "fields": {"f1": ${field("D002", 6)}, "geom": ${point(114.4, 6)}}}], "conflicts": [], "seq": 6, "more": false}"""
        output(run(SyncActions.NOW))
        assertEquals(listOf("a2", "a3"), pending())
        server.pages[6] = """{"layers": [], "rows": [
            {"layer": "L1", "id": "r2", "conflicted": false, "deleted": {"value": false, "by": "m1", "at": "2026-11-28T11:00:00Z", "seq": 7},
             "fields": {"f1": ${field("D002", 6)}, "geom": ${point(114.4, 6)}}}], "conflicts": [], "seq": 7, "more": false}"""
        output(run(SyncActions.NOW))
        assertEquals(listOf("a3"), pending())
        assertEquals(listOf<String?>("a2"), attachments())
    }

    // A feature deleted, by a teammate or here, that comes back: with its photos, though their rows did not change.
    @Test
    fun aFeatureThatComesBackHasItsPhotos() {
        fun row(id: String, seq: Long, deleted: Boolean? = null, name: String = id) = """{"layer": "L1", "id": "$id", "owner": "m1", "conflicted": false,
            "deleted": ${deleted?.let { """{"value": $it, "by": "m1", "at": "2026-11-28T10:00:00Z", "seq": $seq}""" }}, "fields": {"f1": ${field(name, seq)}, "geom": ${point(114.3, seq)}}}"""
        fun page(rows: String, seq: Long) = """{"layers": [], "rows": [$rows], "conflicts": [], "seq": $seq, "more": false}"""
        server.pages[0] = """{"layers": [${shared("L1", "野外点")}], "rows": [${row("r1", 2)}, ${row("r2", 3)},
            ${photo("a1", "L1", "r1", 4)}, ${photo("a2", "L1", "r2", 4)}, ${photo("a3", "L1", "r2", 4)}], "conflicts": [], "seq": 4, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        val project = workspace.current!!
        fun on(row: String) = project.target("野外点").store.attachments(project.data { Outbox.fidOf(it, "L1", row) }!!).map { it.id }.toSet()

        // By a teammate, and brought back by the leader; its photo taken off meanwhile stays off.
        server.pages[4] = page(row("r2", 5, deleted = true), 5)
        output(run(SyncActions.NOW))
        assertFalse(here("L1", "r2"))
        assertEquals(listOf<String?>("a1"), attachments())
        val off = photo("a3", "L1", "r2", 4).replace(""""deleted": null""", """"deleted": {"value": true, "by": "m1", "at": "2026-11-28T10:00:00Z", "seq": 6}""")
        server.pages[5] = page(off, 6)
        output(run(SyncActions.NOW))
        server.pages[6] = page(row("r2", 7, deleted = false), 7)
        output(run(SyncActions.NOW))
        assertEquals(setOf("a2"), on("r2"))

        // Here, while a teammate changed it: the server keeps the feature, and sends it as it is now.
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.DELETE, """{"layer": "野外点", "fid": ${project.data { Outbox.fidOf(it, "L1", "r1") }}}""")
        output(run(Editing.SAVE, """{"layer": "野外点"}"""))
        assertEquals(listOf<String?>("a2"), attachments())
        server.pages[7] = page(row("r1", 8, name = "队友改过"), 8)
        output(run(SyncActions.NOW))
        assertTrue(here("L1", "r1"))
        assertEquals(setOf("a1"), on("r1"))
        assertEquals(setOf("a2"), on("r2"))
    }

    @Test
    fun layersComeWithTheirStyleAndPlace() {
        fun layer(id: String, name: String, order: Int, color: String) = """{"id": "$id", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 1, "seq": 2,
            "name": ${field(name, 1)}, "deleted": null, "fields": [{"id": "f1", "name": "点名", "type": "string"}],
            "style": ${value("""{"color": "$color"}""", 2)}, "order": ${value("$order", 2)}}"""
        server.pages[0] = """{"layers": [${layer("L1", "野外点", 1, "#e53935")}, ${layer("L2", "泉点", 0, "#1e88e5")}],
            "rows": [], "conflicts": [], "seq": 2, "more": false}"""
        output(run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test", "language": "zh"}"""))
        val project = workspace.current!!
        assertEquals(listOf("L2", "L1"), project.layers.map { it.id }, "in the team's order")
        assertEquals("#e53935", project.styles.getValue("L1").getValue("color").jsonPrimitive.content)

        // A teammate's change comes in; one this phone has yet to send stands.
        run(Workspace.LAYER_STYLE, """{"layer": "泉点", "style": {"color": "#43a047"}}""")
        server.pages[2] = """{"layers": [${layer("L1", "野外点", 0, "#8e24aa")}, ${layer("L2", "泉点", 1, "#fdd835")}],
            "rows": [], "conflicts": [], "seq": 3, "more": false}"""
        project.data { it.sql("UPDATE geocrew_outbox SET row = row") } // nothing sent yet: the style waits in the outbox
        ProjectSync(project, SyncClient(server), SyncAccount("http://fake", "w2", "m2", "t2")).pull(100)
        assertEquals("#8e24aa", project.styles.getValue("L1").getValue("color").jsonPrimitive.content)
        assertEquals("#43a047", project.styles.getValue("L2").getValue("color").jsonPrimitive.content, "this phone's, not sent yet")
        assertEquals("L1", project.layers.first().id)
    }

    // The map reads again only the layers a sync wrote in; what it holds is then the same as reading them all.
    @Test
    fun aPullMovesTheRevisionOfTheLayersItWroteInOnly() {
        joined()
        output(run(Workspace.LAYER_CREATE, """{"name": "本机的", "language": "zh"}"""))
        fun read(layer: String, revision: String? = null) = output(
            run(Workspace.FEATURES, """{"layer": "$layer", "filtered": true${revision?.let { ", \"revision\": " + kotlinx.serialization.json.JsonPrimitive(it) }.orEmpty()}}"""),
        )
        var held = listOf("野外点", "本机的").associateWith { read(it) }
        // The layers read again, by what is held; and that against reading them all.
        fun again(): Set<String> {
            val given = held.mapValues { (name, had) -> read(name, had.getValue("revision").jsonPrimitive.content) }
            held = held.mapValues { (name, had) -> Workspace.current(had, given.getValue(name)) }
            for ((name, had) in held) assertEquals(read(name), had, name)
            return given.filterValues { it["unchanged"] == null }.keys
        }
        assertEquals(emptySet(), again())
        assertEquals(2, output(run(SyncActions.NOW)).getValue("pulled").jsonPrimitive.int)
        assertEquals(setOf("野外点"), again())
        assertEquals(listOf("D001-改", "D002"), held.getValue("野外点").getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content })
        // One that brings nothing, and one that sends an edit saved here.
        output(run(SyncActions.NOW))
        assertEquals(emptySet(), again())
        output(run(Editing.START, """{"layer": "野外点"}"""))
        output(run(Editing.VALUES, """{"layer": "野外点", "fid": 1, "values": {"描述": "花岗岩"}}"""))
        output(run(Editing.SAVE_ALL))
        assertEquals(setOf("野外点"), again())
        output(run(SyncActions.NOW))
        assertEquals(emptySet(), again())
        // A row a teammate deleted.
        server.pages[9] = """{"layers": [], "rows": [{"layer": "L1", "id": "r2", "conflicted": false, "deleted": {"value": true, "by": "m1", "at": "2026-11-28T10:00:00Z", "seq": 12},
            "fields": {"f1": ${field("D002", 9)}}}], "conflicts": [], "seq": 12, "more": false}"""
        output(run(SyncActions.NOW))
        assertEquals(setOf("野外点"), again())
        assertEquals(1, held.getValue("野外点").getValue("features").jsonArray.size)
    }

    @Test
    fun joiningWaitsForUnsavedEdits() {
        run(Workspace.CREATE, """{"name": "本地", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "properties": {"点名": "D001"}}""")
        val refused = run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "test"}""")
        assertEquals(SyncActions.UNSAVED, (refused as Outcome.Failed).code)
        assertEquals("本地", workspace.current!!.name, "the open project stays")
    }
}
