package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.sync.Reply
import org.geocrew.core.sync.Transport
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Chat of a team project (protocol v1 11): messages written without signal wait in order, files go up before their message.
@RunWith(AndroidJUnit4::class)
class ChatActionsTest {
    // A chat server: the lobby, the messages sent, files by hash; it can be out of reach, or refuse a message.
    private class FakeServer : Transport {
        var offline = false
        var refuse: String? = null // text of a message to refuse
        var whileMessage: (() -> Unit)? = null // done once, while the next message waits on this server
        val messages = mutableListOf<JsonObject>()
        val files = mutableMapOf<String, ByteArray>()
        val events = mutableListOf<String>()
        private var upload: Pair<String, Long>? = null
        var whileFile: (() -> Unit)? = null // done once, while the next file waits on this server

        override fun fetch(path: String, token: String?, from: Long, open: (whole: Boolean) -> OutputStream): Reply {
            whileFile?.let { whileFile = null; it() }
            open(true).use { it.write(files.getValue(path.substringAfterLast("/"))) }
            return Reply(200, "")
        }

        override fun sendBytes(method: String, path: String, token: String?, body: ByteArray): Reply {
            if (offline) throw IOException("no signal")
            val (sha, _) = upload!!
            files[sha] = body
            events += "file"
            return Reply(201, """{"sha256": "$sha"}""")
        }

        override fun send(method: String, path: String, token: String?, body: String?): Reply {
            if (offline) throw IOException("no signal")
            val o = body?.let { Json.parseToJsonElement(it).jsonObject }
            return when {
                path.endsWith("/channels") -> Reply(200, """[{"id": "lobby", "kind": "channel", "name": "大厅", "can_send": true, "last_seq": ${messages.size}, "read_seq": 0, "unread": 0, "version": 1}]""")
                path.endsWith("/uploads") -> {
                    val sha = o!!.getValue("sha256").jsonPrimitive.content
                    if (sha in files) return Reply(200, """{"exists": true}""")
                    upload = sha to o.getValue("size").jsonPrimitive.content.toLong()
                    Reply(200, """{"upload": "u1", "offset": 0, "chunk_size": 1048576}""")
                }
                method == "POST" && path.endsWith("/messages") -> {
                    whileMessage?.let { whileMessage = null; it() }
                    if (refuse != null && o!!["text"]?.jsonPrimitive?.content == refuse) return Reply(403, """{"error": "forbidden", "message": "send_messages is required"}""")
                    val sha = o!!["files"]?.jsonArray?.firstOrNull()?.jsonObject?.getValue("sha256")?.jsonPrimitive?.content
                    if (sha != null && sha !in files) return Reply(409, """{"error": "not_uploaded", "message": "", "sha256": "$sha"}""")
                    val id = o.getValue("id").jsonPrimitive.content
                    messages.firstOrNull { it.getValue("id").jsonPrimitive.content == id }?.let { return Reply(200, it.toString()) }
                    val m = JsonObject(o + mapOf("seq" to JsonPrimitive(messages.size + 1), "channel" to JsonPrimitive("lobby"), "author" to JsonPrimitive("m1"), "at" to JsonPrimitive("2026-11-29T08:00:00Z")))
                    messages += m
                    events += "message"
                    Reply(201, m.toString())
                }
                method == "GET" && path.contains("/messages?") -> Reply(200, """{"messages": [${messages.joinToString()}], "more": false}""")
                else -> Reply(404, """{"error": "not_found", "message": "$path"}""")
            }
        }
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-chat")
    private val accountsDir = File(context.noBackupFilesDir, "chat-test")
    private val server = FakeServer()
    private lateinit var registry: ActionRegistry
    private lateinit var workspace: Workspace
    private lateinit var chat: ChatActions
    private lateinit var projects: Projects
    private val chatFiles = File(context.cacheDir, "chat-files")

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        accountsDir.deleteRecursively()
        val online = File(context.noBackupFilesDir, "online-chat-test").apply { deleteRecursively() }
        projects = Projects(root, File(context.noBackupFilesDir, "journals-chat").apply { deleteRecursively() }, online)
        workspace = Workspace(projects)
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            chat = ChatActions(workspace, accountsDir, chatFiles.apply { deleteRecursively() }, lock = this) { _, _ -> server }
            chat.actions.forEach(::register)
            projects.onPutAway = chat::putAway
            SyncActions(workspace, accountsDir, transport = { _, _ -> server }, forgetTeam = chat::forget).actions.forEach(::register)
        }
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    // Another action, run while a message waits on the server: it may not wait on the message, which waits on it.
    private fun meanwhile(action: String, params: String = "{}"): Outcome = runBlocking {
        withTimeout(10_000) { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }
    }

    private fun output(outcome: Outcome): JsonObject {
        assertTrue(outcome is Outcome.Done, outcome.toString())
        return outcome.output.jsonObject
    }

    private fun texts() = output(run(ChatActions.MESSAGES, """{"channel": "lobby"}""")).getValue("messages").jsonArray.map {
        it.jsonObject.getValue("text").jsonPrimitive.content to (it.jsonObject["pending"] != null)
    }

    @Test
    fun withoutSignalMessagesWaitInOrderAndGoLater() {
        assertEquals(ChatActions.NO_PROJECT, (run(ChatActions.CHANNELS) as Outcome.Failed).code)
        run(Workspace.CREATE, """{"name": "聊天", "language": "zh"}""")
        assertEquals(ChatActions.NOT_LINKED, (run(ChatActions.CHANNELS) as Outcome.Failed).code)
        SyncAccounts(accountsDir).put(workspace.current!!.id, SyncAccount("https://fake", "w1", "m1", "t1"))
        assertEquals("大厅", run(ChatActions.CHANNELS).let { (it as Outcome.Done).output.jsonArray.single().jsonObject.getValue("name").jsonPrimitive.content })

        assertEquals(false, output(run(ChatActions.SEND, """{"channel": "lobby", "text": "到了"}""")).getValue("queued").jsonPrimitive.content.toBoolean())
        assertEquals(ChatActions.EMPTY, (run(ChatActions.SEND, """{"channel": "lobby", "text": "  "}""") as Outcome.Failed).code)

        // No signal: the voice message and the next one wait, in order, and show as pending.
        val voice = File(context.cacheDir, "语音.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        server.offline = true
        assertTrue(output(run(ChatActions.SEND, """{"channel": "lobby", "files": [{"path": "${voice.path}", "type": "audio/mp4", "duration_ms": 3000}]}""")).getValue("queued").jsonPrimitive.content.toBoolean())
        assertTrue(output(run(ChatActions.SEND, """{"channel": "lobby", "text": "收到吗"}""")).getValue("queued").jsonPrimitive.content.toBoolean())
        voice.delete() // the phone kept its own copy
        val offline = output(run(ChatActions.MESSAGES, """{"channel": "lobby"}"""))
        assertEquals(true to 2, offline.getValue("offline").jsonPrimitive.content.toBoolean() to offline.getValue("messages").jsonArray.size)
        server.offline = false
        assertEquals(listOf("到了" to false, "" to true, "收到吗" to true), texts())
        assertEquals(2, run(ChatActions.CHANNELS).let { (it as Outcome.Done).output.jsonArray.single().jsonObject.getValue("waiting").jsonPrimitive.content.toInt() })

        // Signal again: the file goes before its message, then the messages, in order.
        server.refuse = "收到吗"
        val flushed = output(run(ChatActions.FLUSH))
        assertEquals(1 to 1, flushed.getValue("sent").jsonPrimitive.content.toInt() to flushed.getValue("left").jsonPrimitive.content.toInt())
        assertEquals(listOf("message", "file", "message"), server.events)
        val sha = MessageDigest.getInstance("SHA-256").digest(byteArrayOf(1, 2, 3)).joinToString("") { "%02x".format(it) }
        assertEquals(setOf(sha), server.files.keys)
        assertEquals(3000, server.messages[1].getValue("files").jsonArray.single().jsonObject.getValue("duration_ms").jsonPrimitive.content.toInt())

        // The refused one stays, marked, until discarded; a flush does not send it again.
        val waiting = output(run(ChatActions.MESSAGES, """{"channel": "lobby"}""")).getValue("messages").jsonArray.last().jsonObject
        assertEquals("forbidden", waiting.getValue("failed").jsonPrimitive.content)
        assertTrue(waiting.getValue("at").jsonPrimitive.content.isNotEmpty())
        server.refuse = null
        output(run(ChatActions.FLUSH))
        assertEquals(2, server.messages.size)
        // A new one goes at once, the refused one still waiting before it.
        assertEquals(false, output(run(ChatActions.SEND, """{"channel": "lobby", "text": "好"}""")).getValue("queued").jsonPrimitive.content.toBoolean())
        assertEquals(3, server.messages.size)
        // Only the user attaches files from the phone.
        val ai = runBlocking { registry.invoke(Caller.AI, ChatActions.SEND, Json.parseToJsonElement("""{"channel": "lobby", "files": [{"path": "/etc/hosts", "type": "text/plain"}]}""").jsonObject) }
        assertTrue(ai !is Outcome.Done, ai.toString())
        assertTrue(run(ChatActions.DISCARD, """{"id": "${waiting.getValue("id").jsonPrimitive.content}"}""") is Outcome.Done)
        assertEquals(listOf("到了" to false, "" to false, "好" to false), texts())
    }

    private fun queued(outcome: Outcome) = output(outcome).getValue("queued").jsonPrimitive.content.toBoolean()

    private fun sentTexts() = server.messages.map { it.getValue("text").jsonPrimitive.content }

    // A weak signal: a message is on its way for half a minute, and the next is written before the phone gives up on it.
    @Test
    fun messagesWrittenWhileOneIsOnItsWayAreAllKeptAndGoInOrder() {
        run(Workspace.CREATE, """{"name": "弱信号", "language": "zh"}""")
        SyncAccounts(accountsDir).put(workspace.current!!.id, SyncAccount("https://fake", "w1", "m1", "t1"))
        var second: Outcome? = null
        var shown: Outcome? = null
        server.whileMessage = {
            shown = meanwhile(ChatActions.MESSAGES, """{"channel": "lobby", "waiting": true}""")
            second = meanwhile(ChatActions.SEND, """{"channel": "lobby", "text": "二"}""")
            throw IOException("timed out")
        }
        assertTrue(queued(run(ChatActions.SEND, """{"channel": "lobby", "text": "一"}""")))
        assertTrue(queued(second!!))
        assertEquals(listOf("一"), output(shown!!).getValue("messages").jsonArray.map { it.jsonObject.getValue("text").jsonPrimitive.content }, "shown while it is on its way")
        assertEquals(listOf("一" to true, "二" to true), texts(), "neither is lost, and they stay in order")

        // The signal is back: while the first goes a third is written, which the same pass sends.
        var third: Outcome? = null
        server.whileMessage = { third = meanwhile(ChatActions.SEND, """{"channel": "lobby", "text": "三"}""") }
        val flushed = output(run(ChatActions.FLUSH))
        assertTrue(queued(third!!), "behind the others")
        assertEquals(3 to 0, flushed.getValue("sent").jsonPrimitive.content.toInt() to flushed.getValue("left").jsonPrimitive.content.toInt())
        assertEquals(listOf("一", "二", "三"), sentTexts())
        assertEquals(listOf("一" to false, "二" to false, "三" to false), texts())
    }

    @Test
    fun whatIsDiscardedWhileTheRestGoStaysDiscarded() {
        run(Workspace.CREATE, """{"name": "丢弃", "language": "zh"}""")
        SyncAccounts(accountsDir).put(workspace.current!!.id, SyncAccount("https://fake", "w1", "m1", "t1"))
        server.offline = true
        run(ChatActions.SEND, """{"channel": "lobby", "text": "一"}""")
        val two = output(run(ChatActions.SEND, """{"channel": "lobby", "text": "二"}""")).getValue("id").jsonPrimitive.content
        run(ChatActions.SEND, """{"channel": "lobby", "text": "三"}""")
        server.offline = false
        server.whileMessage = { assertTrue(meanwhile(ChatActions.DISCARD, """{"id": "$two"}""") is Outcome.Done) }
        output(run(ChatActions.FLUSH))
        assertEquals(listOf("一", "三"), sentTexts())
        assertEquals(listOf("一" to false, "三" to false), texts())
    }

    @Test
    fun aTeamLeftWhileAMessageWaitsGetsNoMoreOfThem() {
        run(Workspace.CREATE, """{"name": "走了", "language": "zh"}""")
        SyncAccounts(accountsDir).put(workspace.current!!.id, SyncAccount("https://fake", "w1", "m1", "t1"))
        server.offline = true
        run(ChatActions.SEND, """{"channel": "lobby", "text": "一"}""")
        run(ChatActions.SEND, """{"channel": "lobby", "text": "二"}""")
        server.offline = false
        server.whileMessage = { assertTrue(meanwhile(SyncActions.LEAVE, """{"here_only": true}""") is Outcome.Done) }
        run(ChatActions.FLUSH)
        assertEquals(listOf("一"), sentTexts(), "the first was on its way already; the second does not go")
        assertTrue(accountsDir.listFiles().orEmpty().none { it.name.endsWith(".chat.json") }, "the waiting messages are gone")
    }

    // An online project keeps none of the chat once closed (ADR 0022), a photo still on its way then neither.
    @Test
    fun aFileThatComesAfterItsOnlineProjectClosedIsNotKept() {
        assertTrue(workspace.createAndOpen("在线", "zh", online = true) is ActionResult.Done)
        SyncAccounts(accountsDir).put(workspace.current!!.id, SyncAccount("https://fake", "w1", "m1", "t1"))
        val sha = MessageDigest.getInstance("SHA-256").digest(byteArrayOf(4, 5)).joinToString("") { "%02x".format(it) }
        server.files[sha] = byteArrayOf(4, 5)
        server.whileFile = { assertTrue(meanwhile(Workspace.CLOSE) is Outcome.Done) }
        assertEquals(SyncActions.CLOSED, (run(ChatActions.FILE, """{"sha256": "$sha"}""") as Outcome.Failed).code)
        assertTrue(chatFiles.walkTopDown().none { it.isFile }, chatFiles.walkTopDown().toList().toString())
    }

    @Test
    fun aMessageRefusedAtOnceIsSaidSoAndNotKept() {
        run(Workspace.CREATE, """{"name": "拒收", "language": "zh"}""")
        SyncAccounts(accountsDir).put(workspace.current!!.id, SyncAccount("https://fake", "w1", "m1", "t1"))
        server.refuse = "不许说"
        assertEquals("forbidden", (run(ChatActions.SEND, """{"channel": "lobby", "text": "不许说"}""") as Outcome.Failed).code)
        assertEquals(emptyList(), texts(), "the words go back into the box, so none waits here")
    }

    // A team's chat goes from the phone with the team (ADR 0022); an online project's received files go when it is put away.
    @Test
    fun aTeamsChatGoesWithIt() {
        run(Workspace.CREATE, """{"name": "离队", "language": "zh"}""")
        val id = workspace.current!!.id
        SyncAccounts(accountsDir).put(id, SyncAccount("https://fake", "w1", "m1", "t1"))
        // One waiting with its file, one received.
        val photo = File(context.cacheDir, "照片.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        server.offline = true
        assertTrue(output(run(ChatActions.SEND, """{"channel": "lobby", "files": [{"path": "${photo.path}", "type": "image/jpeg"}]}""")).getValue("queued").jsonPrimitive.content.toBoolean())
        photo.delete()
        val folder = chatFiles.listFiles().orEmpty().single { it.isDirectory }
        val waiting = folder.listFiles().orEmpty().single()
        val received = File(folder, "ab".repeat(32)).apply { writeBytes(byteArrayOf(7)) }

        // Put away: what was received goes, what still has to go stays.
        chat.putAway(id)
        assertTrue(waiting.isFile && !received.exists())

        // Left: the files and the waiting message go too, and ones kept loose by an older build.
        val loose = File(chatFiles, "cd".repeat(32)).apply { writeBytes(byteArrayOf(8)) }
        assertTrue(run(SyncActions.LEAVE, """{"here_only": true}""") is Outcome.Done)
        assertTrue(!folder.exists(), "the team's chat files are gone")
        assertTrue(!loose.exists(), "loose ones are gone")
        assertTrue(accountsDir.listFiles().orEmpty().none { it.name.endsWith(".chat.json") }, "the waiting messages are gone")

        // An online project put away as it closes: the received files of its chat go with it.
        assertTrue(workspace.createAndOpen("在线", "zh", online = true) is ActionResult.Done)
        val onlineId = workspace.current!!.id
        val inFolder = File(File(chatFiles, onlineId.replace(Regex("[^A-Za-z0-9_-]"), "_")).apply { mkdirs() }, "ef".repeat(32)).apply { writeBytes(byteArrayOf(9)) }
        assertTrue(run(Workspace.CLOSE) is Outcome.Done)
        assertTrue(!inFolder.exists(), "closing the online project put its chat away")
    }

    // A photo goes with its small picture (protocol v1 11.3): the picture up first, then the photo, then the message naming both.
    @Test
    fun aPhotoGoesWithItsThumbnail() {
        run(Workspace.CREATE, """{"name": "照片", "language": "zh"}""")
        SyncAccounts(accountsDir).put(workspace.current!!.id, SyncAccount("https://fake", "w1", "m1", "t1"))
        val photo = File(context.cacheDir, "露头.jpg").apply { writeBytes(byteArrayOf(1, 1, 2, 3)) }
        val thumb = File(context.cacheDir, ".thumb-1.jpg").apply { writeBytes(byteArrayOf(9, 9)) }
        assertEquals(false, output(run(ChatActions.SEND, """{"channel": "lobby", "files": [{"path": "${photo.path}", "type": "image/jpeg", "thumb_path": "${thumb.path}"}]}""")).getValue("queued").jsonPrimitive.content.toBoolean())
        fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
        val sent = server.messages.single().getValue("files").jsonArray.single().jsonObject
        assertEquals(sha(byteArrayOf(1, 1, 2, 3)) to sha(byteArrayOf(9, 9)), sent.getValue("sha256").jsonPrimitive.content to sent.getValue("thumb").jsonPrimitive.content)
        assertEquals(setOf(sha(byteArrayOf(1, 1, 2, 3)), sha(byteArrayOf(9, 9))), server.files.keys)
        assertEquals(listOf("file", "file", "message"), server.events)
    }
    // A feature goes into the chat by the ids the team knows it by, with the teammates @-mentioned (protocol v1 11.3).
    @Test
    fun aFeatureGoesWithTheTeamsIdsAndTheMentions() {
        run(Workspace.CREATE, """{"name": "要素", "language": "zh"}""")
        val project = workspace.current!!
        SyncAccounts(accountsDir).put(project.id, SyncAccount("https://fake", "w1", "m1", "t1"))
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        fun add(name: String): Long {
            val added = output(run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "$name"}}"""))
            val saved = output(run(Editing.SAVE, """{"layer": "野外点"}"""))
            return saved.getValue("fids").jsonObject.getValue(added.getValue("fid").jsonPrimitive.content).jsonPrimitive.long
        }
        // Saved before the project was linked: no row id yet, so it does not go, and nothing reaches the team.
        val early = add("D001")
        val refused = run(ChatActions.SEND, """{"channel": "lobby", "text": "D001", "feature": {"layer": "野外点", "fid": $early}}""")
        assertEquals(ChatActions.NOT_FOUND, (refused as Outcome.Failed).code)
        assertTrue(server.messages.isEmpty())

        project.link("w1")
        val fid = add("D002")
        val layerId = project.layers.single().id
        val row = project.rowId(layerId, fid)!!
        output(run(ChatActions.SEND, """{"channel": "lobby", "text": "@老王 来看 D002", "mentions": ["m3"], "feature": {"layer": "野外点", "fid": $fid}}"""))
        val sent = server.messages.single()
        assertEquals(listOf("m3"), sent.getValue("mentions").jsonArray.map { it.jsonPrimitive.content })
        val ref = sent.getValue("ref").jsonObject
        assertEquals(listOf("feature", layerId, row), listOf("kind", "layer", "row").map { ref.getValue(it).jsonPrimitive.content })
        assertEquals("@老王 来看 D002", sent.getValue("text").jsonPrimitive.content)
        // By the team's own ids, as a message from the team names it, it goes as it is.
        output(run(ChatActions.SEND, """{"channel": "lobby", "feature": {"layer": "$layerId", "row": "$row"}}"""))
        assertEquals(row, server.messages.last().getValue("ref").jsonObject.getValue("row").jsonPrimitive.content)
    }

    @Test
    fun aFeatureInAMessageSaysWhereItIsOnThisPhone() {
        run(Workspace.CREATE, """{"name": "要素在哪", "language": "zh"}""")
        val project = workspace.current!!
        SyncAccounts(accountsDir).put(project.id, SyncAccount("https://fake", "w1", "m1", "t1"))
        project.link("w1")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        val added = output(run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D003"}}"""))
        val saved = output(run(Editing.SAVE, """{"layer": "野外点"}"""))
        val fid = saved.getValue("fids").jsonObject.getValue(added.getValue("fid").jsonPrimitive.content).jsonPrimitive.long
        val layerId = project.layers.single().id
        val row = project.rowId(layerId, fid)!!

        output(run(ChatActions.SEND, """{"channel": "lobby", "text": "D003", "feature": {"layer": "野外点", "fid": $fid}}"""))
        // Sending answers with the message's id; the listing says where its feature is.
        val sent = output(run(ChatActions.MESSAGES, """{"channel": "lobby"}""")).getValue("messages").jsonArray.single().jsonObject.getValue("ref").jsonObject
        assertEquals("野外点", sent.getValue("layer_name").jsonPrimitive.content)
        assertEquals(fid, sent.getValue("fid").jsonPrimitive.long)
        // A row this phone has not had yet: the team's ids alone, nothing to open.
        output(run(ChatActions.SEND, """{"channel": "lobby", "feature": {"layer": "$layerId", "row": "not-here-yet"}}"""))
        val listed = output(run(ChatActions.MESSAGES, """{"channel": "lobby"}""")).getValue("messages").jsonArray.map { it.jsonObject.getValue("ref").jsonObject }
        assertEquals(listOf(fid, null), listed.map { it["fid"]?.jsonPrimitive?.long })
        assertEquals(listOf(row, "not-here-yet"), listed.map { it.getValue("row").jsonPrimitive.content })
    }
}
