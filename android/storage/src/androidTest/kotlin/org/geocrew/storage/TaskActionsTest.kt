package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.sync.Reply
import org.geocrew.core.sync.Transport
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Tasks of a team project (protocol v1 14): what the phone keeps without signal, reports that wait, and what giving one sends.
@RunWith(AndroidJUnit4::class)
class TaskActionsTest {
    // A server that answers what the test says, and notes what it was asked.
    private class FakeServer : Transport {
        var offline = false
        var offlineForFiles = false
        var changes = """{"tasks": [], "gone": [], "seq": 0, "more": false}"""
        var refuse: Reply? = null
        var whileReport: (() -> Unit)? = null // done once, while the next report waits on this server
        val asked = mutableListOf<Pair<String, JsonObject?>>()
        val files = mutableSetOf<String>()
        private var upload = ""
        val state = mutableMapOf<String, JsonObject>() // the tasks by id, for answers

        val reports get() = asked.filter { it.first.endsWith("/report") }.map { it.second!! }

        override fun fetch(path: String, token: String?, from: Long, open: (whole: Boolean) -> OutputStream): Reply = Reply(404, "")

        override fun sendBytes(method: String, path: String, token: String?, body: ByteArray): Reply {
            if (offline || offlineForFiles) throw IOException("no signal")
            files += upload
            return Reply(201, """{"sha256": "$upload"}""")
        }

        override fun send(method: String, path: String, token: String?, body: String?): Reply {
            if (offline) throw IOException("no signal")
            val o = body?.let { Json.parseToJsonElement(it).jsonObject }
            asked += "$method $path" to o
            return when {
                path.endsWith("/uploads") -> {
                    if (offlineForFiles) throw IOException("no signal")
                    upload = o!!.getValue("sha256").jsonPrimitive.content
                    Reply(200, if (upload in files) """{"exists": true}""" else """{"upload": "u1", "offset": 0, "chunk_size": 1048576}""")
                }
                "/tasks?" in path -> Reply(200, changes)
                path.endsWith("/report") -> {
                    whileReport?.let { whileReport = null; it() }
                    refuse ?: Reply(200, state.getValue(path.substringBeforeLast("/").substringAfterLast("/")).toString())
                }
                else -> refuse ?: Reply(if (method == "POST") 201 else 200, state.getValue("t1").toString())
            }
        }
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-tasks")
    private val accountsDir = File(context.noBackupFilesDir, "tasks-test")
    private val server = FakeServer()
    private lateinit var registry: ActionRegistry
    private lateinit var workspace: Workspace
    private lateinit var chat: ChatActions
    private lateinit var tasks: TaskActions
    private val chatFiles = File(context.cacheDir, "task-files")

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        accountsDir.deleteRecursively()
        chatFiles.deleteRecursively()
        workspace = Workspace(Projects(root, File(context.noBackupFilesDir, "journals-tasks").apply { deleteRecursively() }))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            chat = ChatActions(workspace, accountsDir, chatFiles, lock = this) { _, _ -> server }
            chat.actions.forEach(::register)
            tasks = TaskActions(workspace, accountsDir, chat, lock = this) { _, _ -> server }
            tasks.actions.forEach(::register)
        }
    }

    private fun run(action: String, params: String = "{}", caller: Caller = Caller.USER): Outcome =
        runBlocking { registry.invoke(caller, action, Json.parseToJsonElement(params).jsonObject) }

    private fun output(outcome: Outcome): JsonObject {
        assertTrue(outcome is Outcome.Done, outcome.toString())
        return outcome.output.jsonObject
    }

    private fun code(outcome: Outcome): String = (outcome as Outcome.Failed).code

    // Joined as member m1 of workspace w1, with a teammate's name known.
    private fun join() {
        run(Workspace.CREATE, """{"name": "任务", "language": "zh"}""")
        val id = workspace.current!!.id
        SyncAccounts(accountsDir).put(id, SyncAccount("https://fake", "w1", "m1", "t1"))
        SyncAccounts(accountsDir).putNicknames(id, mapOf("m1" to "甲", "m2" to "乙", "lead" to "老王"))
    }

    private fun task(id: String, seq: Int, version: Int = 1, step: String = "sent", note: String = "") = Json.parseToJsonElement(
        """{"id": "$id", "seq": $seq, "version": $version, "by": "lead", "at": "2026-12-24T01:00:00Z", "edited_at": null, "text": "去 $id", "due": null,
            "geometry": {"type": "Point", "coordinates": [116.391, 39.907]}, "ref": null, "cancelled_at": null, "can_edit": false,
            "assignees": [{"member": "m1", "state": "$step", "at": null${if (note.isEmpty()) "" else """, "note": "$note""""}}, {"member": "m2", "state": "sent", "at": null}]}""",
    ).jsonObject

    private fun serve(seq: Int, vararg tasks: JsonObject, gone: String = "") {
        tasks.forEach { server.state[it.getValue("id").jsonPrimitive.content] = it }
        server.changes = """{"tasks": [${tasks.joinToString()}], "gone": [$gone], "seq": $seq, "more": false}"""
    }

    private fun list(params: String = "{}") = output(run(TaskActions.LIST, params))

    private fun JsonObject.tasks() = getValue("tasks").jsonArray.map { it.jsonObject }

    private fun JsonObject.str(key: String) = this[key]?.jsonPrimitive?.contentOrNull

    // This member on task [id] as the list shows it.
    private fun mine(id: String, of: JsonObject = list("""{"cached": true}""")) =
        of.tasks().first { it.str("id") == id }.getValue("assignees").jsonArray.map { it.jsonObject }.first { it.str("me") == "true" }

    @Test
    fun theyAreReadWithoutSignalAndNewOnesToldOnce() {
        assertEquals(ChatActions.NO_PROJECT, code(run(TaskActions.LIST)))
        run(Workspace.CREATE, """{"name": "单机", "language": "zh"}""")
        assertEquals(ChatActions.NOT_LINKED, code(run(TaskActions.LIST)))
        join()
        serve(4, task("t1", 3), task("t2", 4, step = "done"))
        val first = list()
        assertEquals(listOf("t1", "t2"), first.tasks().map { it.str("id") })
        assertEquals(listOf("t1"), first.getValue("news").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("老王", first.tasks()[0].str("by_name"))
        run(TaskActions.TOLD)

        server.offline = true
        val offline = list()
        assertEquals("true", offline.str("offline"))
        assertEquals(2, offline.tasks().size, "kept on the phone")
        assertEquals(0, offline.getValue("news").jsonArray.size, "told once")

        // Only what changed since is asked for; a change is news again, one taken from me goes.
        server.offline = false
        serve(6, task("t1", 5, version = 2), gone = "\"t2\"")
        val then = list()
        assertTrue(server.asked.last().first.endsWith("/tasks?after=4"), server.asked.last().first)
        assertEquals(listOf("t1") to 1, then.tasks().map { it.str("id") } to then.getValue("news").jsonArray.size)
        // Read anew once the access changed: what is not there goes.
        serve(9)
        assertEquals(0, list("""{"again": true}""").tasks().size)
        assertTrue(server.asked.last().first.endsWith("/tasks?after=0"))

        // A server from before tasks says so, not that there is no signal.
        server.changes = ""
        server.refuse = null
        run(Workspace.CLOSE)
    }

    @Test
    fun doneWithoutSignalWaitsWithItsTimeAndPhotoAndGoesWordsFirst() {
        join()
        serve(1, task("t1", 1))
        list()
        val photo = File(context.cacheDir, "露头.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        server.offline = true
        val before = Instant.now()
        val queued = output(run(TaskActions.REPORT, """{"task": "t1", "step": "done", "note": " 追到桥边 ", "files": [{"path": "${photo.path}", "type": "image/jpeg", "thumb_path": "${photo.path}"}]}"""))
        assertEquals("true", queued.str("queued"))
        photo.delete() // the phone kept its own copy
        mine("t1").let {
            assertEquals(listOf("done", "追到桥边", "true"), listOf(it.str("step"), it.str("note"), it.str("waiting")))
            assertEquals(1, it.getValue("files").jsonArray.size)
        }
        // Looking at it again does not take the report's place.
        run(TaskActions.REPORT, """{"task": "t1", "step": "seen"}""")
        assertEquals("done", mine("t1").str("step"))
        // An online project's chat files put away leave the photo still to send.
        chat.putAway(workspace.current!!.id)
        assertEquals(1, chatFiles.walkTopDown().count { it.isFile })

        // A little signal: the words get through, the photo not yet; they are not sent again with each try.
        Thread.sleep(20)
        server.offline = false
        server.offlineForFiles = true
        server.state["t1"] = task("t1", 2, step = "done", note = "追到桥边")
        assertEquals("1", output(run(TaskActions.FLUSH)).str("waiting"))
        run(TaskActions.FLUSH)
        assertEquals(1, server.reports.size)
        assertNull(server.reports.single()["files"])
        assertEquals("true", mine("t1").str("waiting"), "still on its way, the photo")

        server.offlineForFiles = false
        assertEquals("0", output(run(TaskActions.FLUSH)).str("waiting"))
        val (words, whole) = server.reports.let { it[0] to it[1] }
        assertEquals(1, whole.getValue("files").jsonArray.size)
        assertEquals(words.str("at"), whole.str("at"), "the same moment")
        val at = Instant.parse(whole.str("at")!!)
        assertTrue(!at.isBefore(before.minusMillis(1)) && at.isBefore(Instant.parse(whole.str("client_now")!!)), "when it was tapped, not when it went: $at")
        assertNull(mine("t1").str("waiting"))
    }

    @Test
    fun aRefusedReportStaysToReadAndTheTaskWithIt() {
        join()
        serve(1, task("t1", 1), task("t2", 1))
        list()
        server.offline = true
        run(TaskActions.REPORT, """{"task": "t1", "step": "done", "note": "做完了"}""")
        run(TaskActions.REPORT, """{"task": "t2", "step": "done"}""")
        server.offline = false
        // Meanwhile t1 went to someone else.
        server.refuse = Reply(503, "busy")
        assertEquals("2", output(run(TaskActions.FLUSH)).str("waiting"))
        assertNull(mine("t1").str("failed"), "the server's own trouble is no refusal")
        // A Wi-Fi's sign-in page is no refusal: the report, and its photos, go another time.
        server.refuse = Reply(403, "<html>login</html>")
        assertEquals("2", output(run(TaskActions.FLUSH)).str("waiting"))
        assertNull(mine("t1").str("failed"))
        server.refuse = Reply(404, """{"error": "not_found", "message": ""}""")
        run(TaskActions.FLUSH)
        assertEquals(4, server.reports.size, "the first refusal does not hold up the next")
        server.refuse = null
        serve(3, gone = "\"t1\"")
        val shown = list()
        assertEquals("not_found" to "做完了", mine("t1", shown).let { it.str("failed") to it.str("note") })
        assertEquals("true", shown.tasks().first { it.str("id") == "t1" }.str("gone"))
        // Not sent again by itself; put away once read.
        run(TaskActions.FLUSH)
        assertEquals(4, server.reports.size)
        // Sent again by hand, and refused again.
        server.refuse = Reply(404, """{"error": "not_found", "message": ""}""")
        assertEquals("false" to "not_found", output(run(TaskActions.RETRY, """{"task": "t1"}""")).let { it.str("queued") to it.str("failed") })
        server.refuse = null
        run(TaskActions.DISCARD, """{"task": "t1"}""")
        assertEquals(listOf("t2"), list("""{"cached": true}""").tasks().map { it.str("id") })
        // Kept across a restart of the app: the files say it all.
        assertEquals(listOf("t2"), Json.parseToJsonElement(accountsDir.listFiles()!!.first { it.name.endsWith(".tasks.json") }.readText()).jsonObject.tasks().map { it.str("id") })
    }

    @Test
    fun aReportGoesWithItsProjectClosedAndAnotherOpen() {
        join()
        serve(1, task("t1", 1))
        list()
        chatFiles.mkdirs()
        val photo = File(chatFiles, "p.jpg").apply { writeText("photo") }
        server.offline = true
        run(TaskActions.REPORT, """{"task": "t1", "step": "done", "note": "做完了", "files": [{"path": "${photo.path}", "type": "image/jpeg"}]}""")
        run(Workspace.CLOSE)
        assertEquals("1", output(run(TaskActions.FLUSH)).str("waiting"))
        run(Workspace.CREATE, """{"name": "别的", "language": "zh"}""")
        server.offline = false
        server.state["t1"] = task("t1", 2, step = "done", note = "做完了")
        assertEquals("1" to "0", output(run(TaskActions.FLUSH)).let { it.str("sent") to it.str("waiting") })
        assertEquals(1, server.reports.last().getValue("files").jsonArray.size, "the photo too")
        // Back in the project: nothing waits, and nothing of its tasks got into the other one.
        assertEquals(1, accountsDir.listFiles()!!.count { it.name.endsWith(".tasks.json") })
        output(run(Workspace.OPEN, """{"name": "任务"}"""))
        assertNull(mine("t1").str("waiting"))
        // Out of the team, a report that waits goes with it.
        server.offline = true
        run(TaskActions.REPORT, """{"task": "t1", "step": "doing"}""")
        val id = workspace.current!!.id
        SyncAccounts(accountsDir).remove(id)
        tasks.forget(id)
        assertEquals("0", output(run(TaskActions.FLUSH)).str("waiting"))
    }

    @Test
    fun aRefusedReportIsSentAgainWithAllThatWasInIt() {
        join()
        serve(1, task("t1", 1))
        list()
        server.refuse = Reply(409, """{"error": "archived", "message": ""}""")
        assertEquals("archived", output(run(TaskActions.REPORT, """{"task": "t1", "step": "done", "note": "追到桥边"}""")).str("failed"))
        val at = server.reports.last().str("at")
        // The leader opened the team again.
        server.refuse = null
        server.state["t1"] = task("t1", 2, step = "done", note = "追到桥边")
        assertEquals("false", output(run(TaskActions.RETRY, """{"task": "t1"}""")).str("queued"))
        assertEquals("追到桥边" to at, server.reports.last().let { it.str("note") to it.str("at") })
        assertNull(mine("t1").str("failed"))
        assertEquals(TaskActions.NOT_FOUND, code(run(TaskActions.RETRY, """{"task": "t1"}""")))
    }

    @Test
    fun aReportChangedWhileOneIsOnItsWayGoesNext() {
        join()
        serve(1, task("t1", 1))
        list()
        // Done, tapped by mistake; taken back while that is still on its way.
        server.whileReport = { runBlocking { withTimeout(10_000) { registry.invoke(Caller.USER, TaskActions.REPORT, Json.parseToJsonElement("""{"task": "t1", "step": "doing"}""").jsonObject) } } }
        run(TaskActions.REPORT, """{"task": "t1", "step": "done"}""")
        assertEquals(listOf("done", "doing"), server.reports.map { it.str("state") })
        // The team left while the server answers: nothing of it is written any more.
        server.whileReport = { SyncAccounts(accountsDir).remove(workspace.current!!.id); tasks.forget(workspace.current!!.id) }
        assertEquals(SyncActions.CLOSED, code(run(TaskActions.REPORT, """{"task": "t1", "step": "done"}""")))
        assertFalse(accountsDir.listFiles().orEmpty().any { it.name.endsWith(".tasks.json") || it.name.endsWith(".reports.json") }, "${accountsDir.listFiles()?.toList()}")
    }

    @Test
    fun givingOneForAFeatureSaysWhereItIsInDegrees() {
        join()
        serve(1, task("t1", 1))
        workspace.current!!.link("w1")
        // A point layer in a projected CRS: CGCS2000 3-degree zone 117E, (448000, 4419000), which pyproj 3.8.0 (PROJ) puts at
        // 116.391913 E, 39.903578 N.
        output(run(Workspace.LAYER_CREATE, """{"name": "地质点", "srs": "EPSG:4548"}"""))
        output(run(Editing.START, """{"layer": "地质点"}"""))
        val added = output(run(Editing.ADD, """{"layer": "地质点", "geometry": {"type": "Point", "coordinates": [448000, 4419000]}, "properties": {}}"""))
        val fid = added.getValue("fid").jsonPrimitive.content
        val give = """{"text": "补一块标本", "assignees": ["m2"], "due": "2026-12-24T17:00:00+08:00", "feature": {"layer": "地质点", "fid": $fid}}"""
        assertEquals(TaskActions.UNSAVED, code(run(TaskActions.CREATE, give)), "the team knows nothing of a feature not saved")
        run(Editing.SAVE_ALL)
        val project = workspace.current!!
        val saved = project.target("地质点").store.features().single().fid
        val layer = project.layers.first { it.name == "地质点" }
        assertEquals("去 t1", output(run(TaskActions.CREATE, give.replace("\"fid\": $fid", "\"fid\": $saved"))).str("text"))
        val sent = server.asked.last { it.first.startsWith("POST") }.second!!
        val (lon, lat) = sent.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.content.toDouble() }
        assertEquals(116.39191338, lon, 1e-7)
        assertEquals(39.90357838, lat, 1e-7)
        assertEquals(project.rowId(layer.id, saved) to layer.id, sent.getValue("ref").jsonObject.let { it.str("row") to it.str("layer") })
        assertEquals("2026-12-24T09:00:00Z", sent.str("due"))

        // Who cannot see it is said by name.
        server.refuse = Reply(409, """{"error": "cannot_see", "message": "", "members": ["m2"]}""")
        val refused = run(TaskActions.CREATE, """{"text": "x", "assignees": ["m2"], "geometry": {"type": "Point", "coordinates": [1, 2]}}""") as Outcome.Failed
        assertEquals("cannot_see" to "乙", refused.code to refused.message)
        // Changed by someone else meanwhile: what it is now comes in with the refusal.
        list()
        server.refuse = Reply(409, """{"error": "stale", "message": "", "task": ${task("t1", 9, version = 5)}}""")
        assertEquals("stale", code(run(TaskActions.CANCEL, """{"task": "t1"}""")))
        assertEquals("5", list("""{"cached": true}""").tasks().single().str("version"))
        server.refuse = Reply(404, "404 page not found")
        assertEquals(TaskActions.OLD_SERVER, code(run(TaskActions.CANCEL, """{"task": "t1"}""")))
        // The assistant reports without files of the phone's.
        assertEquals(ChatActions.USER_ONLY, code(run(TaskActions.REPORT, """{"task": "t1", "step": "done", "files": [{"path": "/etc/hosts", "type": "text/plain"}]}""", Caller.AI)))
    }
}
