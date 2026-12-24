package org.geocrew.storage

import java.io.File
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.sync.Channel
import org.geocrew.core.sync.ChatClient
import org.geocrew.core.sync.HttpTransport
import org.geocrew.core.sync.KeyChanged
import org.geocrew.core.sync.Message
import org.geocrew.core.sync.MessageFile
import org.geocrew.core.sync.MessageRef
import org.geocrew.core.sync.OutgoingMessage
import org.geocrew.core.sync.Received
import org.geocrew.core.sync.Sent
import org.geocrew.core.sync.ServerError
import org.geocrew.core.sync.SyncClient
import org.geocrew.core.sync.Transport
import org.geocrew.core.sync.Untrusted
import org.geocrew.core.sync.receiveFile
import org.geocrew.core.sync.sendFile

/**
 * Chat of the open team project (protocol v1 section 11, ADR 0022): its
 * channels and direct messages, their messages, and sending. A message
 * written without signal waits on the phone, in order, and goes with
 * [FLUSH] (the app runs it when the realtime channel says hello); its id is
 * made here, so sending it twice is one message. Every message is kept on the
 * phone until the server has it, as other actions run while it is on its way
 * (ADR 0010): what waits is read again after each wait. Files of messages, voice
 * among them, are kept in [files], in a folder per project, by their hash:
 * a team's all go when the phone leaves it ([forget]), and an online
 * project's received ones when it is closed ([putAway], ADR 0022).
 */
class ChatActions(
    private val workspace: Workspace,
    accountsDir: File,
    private val files: File,
    // The registry the actions run in: they wait on the server with its lock let go (ADR 0010).
    private val lock: Aside = Aside.DIRECT,
    private val transport: (server: String, pin: String?) -> Transport = { server, pin -> HttpTransport(server, pin) },
) {
    private val accounts = SyncAccounts(accountsDir)
    private val queues = accountsDir

    /** Files of the chat folder something else has still to send, by hash (the reports of tasks). */
    internal var alsoNeeded: (project: String) -> Set<String> = { emptySet() }

    // The projects whose waiting messages are being sent: one pass over them at a time.
    private val flushing = ConcurrentHashMap.newKeySet<String>()

    val actions: List<Action> = listOf(
        ChatAction(CHANNELS, "Chat channels", "The channels and direct messages of the open team project's chat, the lobby first, with how many are unread", Risk.VIEW, NONE) { _, c ->
            val names = accounts.nicknames(c.project)
            val channels = c.chat.channels(c.account.workspace, c.account.token)
            val queued = queue(c.project)
            ActionResult.Done(buildJsonArray {
                for (ch in channels) add(channelJson(ch, names, queued.count { it.text("channel") == ch.id }))
            })
        },
        ChatAction(MESSAGES, "Chat messages", "A page of messages of [channel], oldest first: the newest, or before seq [before], or after seq [after]; ones still waiting on this phone come last, as pending; without signal only those, and offline; with [waiting] only those, without asking the server", Risk.VIEW, PAGE) { p, c ->
            val channel = p.text("channel")!!
            val names = accounts.nicknames(c.project)
            // Those waiting on this phone, all there is to show without the server.
            fun waiting(offline: Boolean) = ActionResult.Done(buildJsonObject {
                putJsonArray("messages") { queue(c.project).filter { it.text("channel") == channel }.forEach { add(pendingJson(it, c.account.member, names)) } }
                put("more", false)
                put("me", c.account.member)
                if (offline) put("offline", true)
            })
            if ((p["waiting"] as? JsonPrimitive)?.booleanOrNull == true) return@ChatAction waiting(offline = false)
            val page = try {
                c.chat.messages(c.account.workspace, c.account.token, channel, p.long("before"), p.long("after"), (p.long("limit") ?: 50).toInt())
            } catch (e: IOException) {
                if (p.long("before") != null) throw e
                return@ChatAction waiting(offline = true)
            }
            ActionResult.Done(buildJsonObject {
                putJsonArray("messages") {
                    page.messages.forEach { add(messageJson(it, names, c.account.member, ::here)) }
                    // Waiting ones are the newest there are: only with the newest page. One the server has already, its
                    // answer still on the way, is in the page.
                    val there = page.messages.map { it.id }.toSet()
                    if (p.long("before") == null) queue(c.project).filter { it.text("channel") == channel && it.text("id") !in there }.forEach { add(pendingJson(it, c.account.member, names)) }
                }
                put("more", page.more)
                put("me", c.account.member)
            })
        },
        ChatAction(SEND, "Send message", "Sends a message to [channel]: [text], members @-mentioned in [mentions], [files] from this phone (a voice message is audio/mp4 with duration_ms; a photo or video may bring a JPEG thumb_path), " +
            "a [place] or a [feature] (its layer id and row id, or the open project's layer by name and the feature's fid), replying to [reply_to]. Without signal it waits on the phone and goes later (queued)", Risk.SEND, SEND_PARAMS) { p, c ->
            val channel = p.text("channel")!!
            // A feature of the open project by its layer's name and fid: the ids the team knows it by (protocol v1 11.3).
            val feature = p["feature"] as? JsonObject
            val ref = if (feature?.get("fid") != null) {
                featureRef(feature) ?: return@ChatAction ActionResult.Failed(NOT_FOUND, "the feature is not the team's yet: save it first")
            } else {
                refOf(p)
            }
            val kept = (p["files"] as? JsonArray).orEmpty().map { keep(c.project, it.jsonObject) }
            val out = OutgoingMessage(
                id = UUID.randomUUID().toString(),
                text = p.text("text").orEmpty().trim(),
                mentions = (p["mentions"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                files = kept,
                ref = ref,
                replyTo = p.text("reply_to"),
            )
            if (out.text.isEmpty() && out.files.isEmpty() && out.ref == null) return@ChatAction ActionResult.Failed(EMPTY, "a message says something")
            // Kept on the phone first, behind others still waiting: in order, or the conversation reads wrong.
            val before = queue(c.project)
            putQueue(c.project, before + outgoingJson(channel, out))
            val f = flush(c)
            f.sent[out.id]?.let { m -> return@ChatAction ActionResult.Done(buildJsonObject { put("id", m.id); put("queued", false); put("seq", m.seq) }) }
            // Refused, with none before it: said at once, so the words go back into the box, and not kept.
            f.refused[out.id]?.takeIf { before.isEmpty() }?.let { e ->
                putQueue(c.project, queue(c.project).filter { it.text("id") != out.id })
                throw e
            }
            ActionResult.Done(buildJsonObject { put("id", out.id); put("queued", queue(c.project).any { it.text("id") == out.id }) })
        },
        ChatAction(FLUSH, "Send waiting messages", "Sends the messages that waited on this phone for signal, in order; one the team refuses stays, marked failed, until discarded", Risk.SEND, NONE) { _, c ->
            val f = flush(c)
            ActionResult.Done(buildJsonObject { put("sent", f.sent.size); put("left", f.left) })
        },
        ChatAction(DISCARD, "Discard waiting message", "Drops message [id] that waits on this phone, unsent", Risk.DELETE, ID_PARAMS) { p, c ->
            putQueue(c.project, queue(c.project).filter { it.text("id") != p.text("id") })
            ActionResult.Done()
        },
        ChatAction(EDIT, "Edit message", "Changes the text of the user's own [message] in [channel] to [text], within five minutes of sending it", Risk.EDIT, EDIT_PARAMS) { p, c ->
            val m = c.chat.edit(c.account.workspace, c.account.token, p.text("channel")!!, p.text("message")!!, p.text("text")!!.trim())
            ActionResult.Done(messageJson(m, accounts.nicknames(c.project), c.account.member, ::here))
        },
        ChatAction(DELETE, "Delete message", "Deletes [message] in [channel]: the user's own, or in a channel anyone's for those allowed", Risk.DELETE, MESSAGE_PARAMS) { p, c ->
            c.chat.delete(c.account.workspace, c.account.token, p.text("channel")!!, p.text("message")!!)
            ActionResult.Done()
        },
        ChatAction(REACT, "React to message", "Adds ([on] true) or takes back the user's [emoji] (👍 ✅ ❓ ❤️) on [message] in [channel]", Risk.EDIT, REACT_PARAMS) { p, c ->
            val m = c.chat.react(c.account.workspace, c.account.token, p.text("channel")!!, p.text("message")!!, p.text("emoji")!!, (p["on"] as? JsonPrimitive)?.booleanOrNull != false)
            ActionResult.Done(messageJson(m, accounts.nicknames(c.project), c.account.member, ::here))
        },
        ChatAction(READ, "Mark read", "The user has read [channel] up to message [seq]", Risk.VIEW, READ_PARAMS) { p, c ->
            c.chat.markRead(c.account.workspace, c.account.token, p.text("channel")!!, p.long("seq")!!)
            ActionResult.Done()
        },
        ChatAction(DIRECT, "Direct messages", "The user's direct messages with team [member], made the first time", Risk.SEND, MEMBER_PARAMS) { p, c ->
            ActionResult.Done(channelJson(c.chat.directMessages(c.account.workspace, c.account.token, p.text("member")!!), accounts.nicknames(c.project), 0))
        },
        ChatAction(FILE, "Message file", "The file [sha256] of a message, fetched once and kept on the phone: its path", Risk.VIEW, FILE_PARAMS) { p, c ->
            val sha = p.text("sha256")!!
            if (!HASH.matches(sha)) return@ChatAction ActionResult.Failed(INVALID, "not a file's hash")
            val target = fileOf(c.project, sha)
            if (!target.exists()) {
                target.parentFile?.mkdirs()
                val name = workspace.current?.name
                val online = name != null && workspace.isOnline(name)
                val got = try {
                    SyncClient(reach(c.account)).receiveFile(c.account.workspace, c.account.token, sha, target)
                } finally {
                    // Closed, or the team left, while the file came: what came since goes as the rest did (ADR 0022).
                    if (accounts.of(c.project)?.token != c.account.token) {
                        folderOf(c.project).deleteRecursively()
                    } else if (online && workspace.current?.id != c.project) {
                        putAway(c.project)
                    }
                }
                if (got == Received.DONE && !target.exists()) return@ChatAction ActionResult.Failed(SyncActions.CLOSED, "the project was closed, or left its team, meanwhile")
                when (got) {
                    Received.DONE -> Unit
                    Received.NOT_UPLOADED -> return@ChatAction ActionResult.Failed(NOT_UPLOADED_YET, "the sender's phone has not sent the file yet")
                    Received.BROKEN -> return@ChatAction ActionResult.Failed(BROKEN, "the file did not come whole; try again")
                    Received.LATER -> return@ChatAction ActionResult.Failed(BROKEN, "the file did not come whole; try again")
                }
            }
            ActionResult.Done(buildJsonObject { put("path", target.path) })
        },
        ChatAction(CHANNEL_CREATE, "Make channel", "Makes a channel named [name] in the team chat; [announce] lets only the leader speak in it", Risk.SETTINGS, CREATE_PARAMS) { p, c ->
            val announce = (p["announce"] as? JsonPrimitive)?.booleanOrNull == true
            val ch = c.chat.createChannel(c.account.workspace, c.account.token, UUID.randomUUID().toString(), p.text("name")!!.trim(), sendRoles = if (announce) emptyList() else null)
            ActionResult.Done(channelJson(ch, accounts.nicknames(c.project), 0))
        },
        ChatAction(CHANNEL_RENAME, "Rename channel", "Renames [channel] to [name]", Risk.SETTINGS, RENAME_PARAMS) { p, c ->
            val now = c.chat.channels(c.account.workspace, c.account.token).firstOrNull { it.id == p.text("channel") }
                ?: return@ChatAction ActionResult.Failed(NOT_FOUND, "no such channel")
            ActionResult.Done(channelJson(c.chat.renameChannel(c.account.workspace, c.account.token, now.id, p.text("name")!!.trim(), now.version), accounts.nicknames(c.project), 0))
        },
        ChatAction(CHANNEL_DELETE, "Delete channel", "Deletes [channel] with all its messages; not the lobby", Risk.DELETE, CHANNEL_PARAMS) { p, c ->
            c.chat.deleteChannel(c.account.workspace, c.account.token, p.text("channel")!!)
            ActionResult.Done()
        },
    )

    // The team's ids of feature [o] ({layer: a layer's name, fid}) of the open project: null when it has no row id yet.
    private fun featureRef(o: JsonObject): MessageRef? {
        val project = workspace.current ?: return null
        val fid = o.long("fid") ?: return null
        val layer = project.layers.firstOrNull { it.name == o.text("layer") } ?: return null
        val row = project.rowId(layer.id, fid) ?: return null
        return MessageRef.feature(layer.id, row)
    }

    // Where feature [r] of a message is in the open project: its layer's name and its fid, when it has been here.
    private fun here(r: MessageRef): Pair<String, Long>? {
        if (r.kind != "feature" || r.hidden) return null
        val project = workspace.current ?: return null
        val layer = project.layers.firstOrNull { it.id == r.layer } ?: return null
        return project.fidOf(layer.id, r.row ?: return null)?.let { layer.name to it }
    }

    // What every chat action needs: the open team project and its sign-in.
    private class Context(val project: String, val account: SyncAccount, val chat: ChatClient)

    private fun deliver(c: Context, channel: String, m: OutgoingMessage): Message {
        upload(c.project, c.account, m.files)
        return try {
            c.chat.send(c.account.workspace, c.account.token, channel, m)
        } catch (e: ServerError) {
            // A file the server lost track of goes up again, once.
            if (e.code != NOT_UPLOADED_YET) throw e
            upload(c.project, c.account, m.files)
            c.chat.send(c.account.workspace, c.account.token, channel, m)
        }
    }

    /** Files [fs] of [project]'s chat folder sent to the team's server, their thumbnails first; an [IOException] when one is still on its way. */
    internal fun upload(project: String, account: SyncAccount, fs: List<MessageFile>) {
        val sync = SyncClient(reach(account))
        for (f in fs) {
            for ((sha, type) in listOfNotNull(f.thumb?.let { it to "image/jpeg" }, f.sha256 to f.type)) {
                val file = fileOf(project, sha)
                if (!file.exists()) continue
                // A minute per file, then again the next time.
                when (sync.sendFile(account.workspace, account.token, file, sha, type, until = System.currentTimeMillis() + 60_000)) {
                    Sent.DONE -> Unit
                    Sent.LATER -> throw IOException("the file is still on its way")
                    Sent.BROKEN -> throw ServerError(400, BROKEN, "the file changed on the phone", buildJsonObject { put("error", BROKEN) })
                }
            }
        }
    }

    // What one pass did: the messages that went, as the server has them, and the refusals, by message id; and how many still wait.
    private class Flushed(val sent: Map<String, Message>, val refused: Map<String, ServerError>, val left: Int)

    // Sends what waits, oldest first, stopping where signal fails; a refusal stays, marked, and the rest go on. While it
    // waits on the server the user may write another message, discard one or leave the team: so what waits is read again
    // for each message, and only the one that went is taken out. One pass at a time, which sends what is written
    // meanwhile too: a second would send the same messages again.
    private fun flush(c: Context): Flushed {
        val sent = LinkedHashMap<String, Message>()
        val refused = LinkedHashMap<String, ServerError>()
        if (flushing.add(c.project)) {
            try {
                while (accounts.of(c.project)?.token == c.account.token) {
                    val q = queue(c.project).firstOrNull { it.text("failed") == null } ?: break
                    val id = q.text("id")!!
                    try {
                        sent[id] = deliver(c, q.text("channel")!!, outgoingOf(q))
                        putQueue(c.project, queue(c.project).filter { it.text("id") != id })
                    } catch (e: IOException) {
                        break
                    } catch (e: ServerError) {
                        // Not the server's own word (a Wi-Fi's sign-in page): the message goes another time.
                        if (!e.own) break
                        refused[id] = e
                        putQueue(c.project, queue(c.project).map { if (it.text("id") == id) JsonObject(it + ("failed" to JsonPrimitive(e.code))) else it })
                    }
                }
            } finally {
                flushing.remove(c.project)
            }
        }
        return Flushed(sent, refused, queue(c.project).size)
    }

    private fun queueFile(project: String) = File(queues, safe(project) + ".chat.json")

    // A project's chat files, apart from other projects', so that each team's can go with it.
    private fun folderOf(project: String) = File(files, safe(project))

    // File [sha] of [project]'s chat.
    private fun fileOf(project: String, sha: String) = File(folderOf(project), sha)

    /**
     * Everything of [project]'s chat on this phone deleted: its files and the
     * messages still waiting to go. For a team the phone is no longer in.
     */
    fun forget(project: String) {
        folderOf(project).deleteRecursively()
        queueFile(project).delete()
        File(queueFile(project).path + ".part").delete()
        // Kept loose by builds from before folders, whose team no one can tell: they go too, fetched again when needed.
        files.listFiles().orEmpty().filter { it.isFile }.forEach { it.delete() }
    }

    /**
     * [project]'s received chat files deleted, the ones its waiting messages
     * still need kept: an online project keeps nothing of the chat once
     * closed (ADR 0022), but what the member wrote still goes.
     */
    fun putAway(project: String) {
        val needed = queue(project).flatMap { q ->
            (q["files"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.flatMap { listOfNotNull(it.text("sha256"), it.text("thumb")) }
        }.toSet() + alsoNeeded(project)
        folderOf(project).listFiles().orEmpty().filter { it.name !in needed }.forEach { it.deleteRecursively() }
    }

    private fun queue(project: String): List<JsonObject> =
        queueFile(project).takeIf { it.exists() }?.let { f -> runCatching { Json.parseToJsonElement(f.readText()) as JsonArray }.getOrNull() }
            .orEmpty().mapNotNull { it as? JsonObject }

    private fun putQueue(project: String, q: List<JsonObject>) {
        val f = queueFile(project)
        if (q.isEmpty()) {
            f.delete()
            return
        }
        val part = File(f.path + ".part")
        part.writeText(JsonArray(q).toString())
        check(part.renameTo(f) || (f.delete() && part.renameTo(f))) { "cannot keep the waiting messages" }
    }

    // A file to send, and its thumbnail when it has one (a JPEG, protocol v1 11.3), copied into the project's chat files
    // under their hashes: they stay while the message waits.
    internal fun keep(project: String, o: JsonObject): MessageFile {
        val source = File(o.text("path") ?: throw IllegalArgumentException("a file has a path"))
        val sha = store(project, source)
        val thumb = o.text("thumb_path")?.let { store(project, File(it)) }
        return MessageFile(sha, o.text("type") ?: "application/octet-stream", fileOf(project, sha).length(), (o.text("name") ?: source.name).take(255),
            thumb = thumb, durationMs = (o["duration_ms"] as? JsonPrimitive)?.longOrNull)
    }

    // [source] copied into [project]'s chat files under its hash, which it gives.
    private fun store(project: String, source: File): String {
        val folder = folderOf(project).apply { mkdirs() }
        val part = File(folder, ".part-" + UUID.randomUUID())
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            DigestInputStream(source.inputStream(), digest).use { input -> part.outputStream().use { input.copyTo(it) } }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            val target = fileOf(project, sha)
            if (!target.exists()) check(part.renameTo(target)) { "cannot keep the file" }
            return sha
        } finally {
            part.delete()
        }
    }

    // The server of [account], each request sent with the registry's lock let go. The chat keeps nothing in the project's
    // file, only in its own files by the project's id: a project closed meanwhile is no matter.
    private fun reach(account: SyncAccount): Transport = AsideTransport(transport(account.server, account.pin), lock)

    private fun safe(project: String) = project.replace(Regex("[^A-Za-z0-9_-]"), "_")

    private inner class ChatAction(
        id: String,
        name: String,
        description: String,
        risk: Risk,
        params: JsonObject,
        private val body: suspend (JsonObject, Context) -> ActionResult,
    ) : Action {
        override val spec = ActionSpec(id, name, description, params, risk, Stability.PREVIEW)

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            // A path on the phone could name any file the app can read, its sign-ins among them: only the user, on screen, attaches.
            if (caller != Caller.USER && params["files"] != null) return ActionResult.Failed(USER_ONLY, "only the user attaches files, on screen")
            val project = workspace.current ?: return ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return ActionResult.Failed(NOT_LINKED, "the project is no team's")
            val c = Context(project.id, account, ChatClient(reach(account)))
            return try {
                body(params, c)
            } catch (e: ServerError) {
                ActionResult.Failed(e.code, e.message ?: "the server refused")
            } catch (e: Untrusted) {
                ActionResult.Failed(UNTRUSTED, "the server's certificate is not vouched for")
            } catch (e: KeyChanged) {
                ActionResult.Failed(KEY_CHANGED, "the server's key changed")
            } catch (e: IOException) {
                ActionResult.Failed(OFFLINE, e.message ?: "the server cannot be reached")
            } catch (e: IllegalArgumentException) {
                ActionResult.Failed(INVALID, e.message ?: "invalid")
            }
        }
    }

    companion object {
        const val CHANNELS = "chat.channels"
        const val MESSAGES = "chat.messages"
        const val SEND = "chat.send"
        const val FLUSH = "chat.flush"
        const val DISCARD = "chat.discard"
        const val EDIT = "chat.edit"
        const val DELETE = "chat.delete"
        const val REACT = "chat.react"
        const val READ = "chat.read"
        const val DIRECT = "chat.direct"
        const val FILE = "chat.file"
        const val CHANNEL_CREATE = "chat.channel.create"
        const val CHANNEL_RENAME = "chat.channel.rename"
        const val CHANNEL_DELETE = "chat.channel.delete"

        /** Failure codes besides the server's own. */
        const val NO_PROJECT = "no_project"
        const val NOT_LINKED = "not_linked"
        const val OFFLINE = "offline"
        const val EMPTY = "empty"
        const val USER_ONLY = "user_only"
        const val INVALID = "invalid"
        const val NOT_FOUND = "not_found"
        const val NOT_UPLOADED_YET = "not_uploaded"
        const val BROKEN = "broken"
        const val UNTRUSTED = "untrusted"
        const val KEY_CHANGED = "key_changed"

        private val HASH = Regex("[0-9a-f]{64}")

        private fun schema(s: String) = Json.parseToJsonElement(s).jsonObject
        private fun obj(required: String, props: String) =
            schema("""{"type": "object", "additionalProperties": false, "required": [$required], "properties": {$props}}""")

        private val NONE = obj("", "")
        private const val CH = """"channel": {"type": "string"}"""
        private const val MSG = """"message": {"type": "string"}"""
        private val CHANNEL_PARAMS = obj("\"channel\"", CH)
        private val PAGE = obj("\"channel\"", """$CH, "before": {"type": "integer"}, "after": {"type": "integer"}, "limit": {"type": "integer", "minimum": 1, "maximum": 200}, "waiting": {"type": "boolean"}""")
        private val SEND_PARAMS = obj(
            "\"channel\"",
            """$CH, "text": {"type": "string", "maxLength": 2000}, "mentions": {"type": "array", "items": {"type": "string"}},
                "files": {"type": "array", "maxItems": 9, "items": {"type": "object", "required": ["path", "type"], "properties": {"path": {"type": "string"},
                "type": {"type": "string"}, "name": {"type": "string"}, "thumb_path": {"type": "string"}, "duration_ms": {"type": "integer", "minimum": 0, "maximum": 120000}}}},
                "place": {"type": "object", "required": ["lon", "lat"], "properties": {"lon": {"type": "number"}, "lat": {"type": "number"}}},
                "feature": {"type": "object", "required": ["layer"], "properties": {"layer": {"type": "string"}, "row": {"type": "string"}, "fid": {"type": "integer"}}},
                "reply_to": {"type": "string"}""",
        )
        private val ID_PARAMS = obj("\"id\"", """"id": {"type": "string"}""")
        private val MESSAGE_PARAMS = obj("\"channel\", \"message\"", "$CH, $MSG")
        private val EDIT_PARAMS = obj("\"channel\", \"message\", \"text\"", """$CH, $MSG, "text": {"type": "string", "maxLength": 2000}""")
        private val REACT_PARAMS = obj("\"channel\", \"message\", \"emoji\"", """$CH, $MSG, "emoji": {"enum": ["👍", "✅", "❓", "❤️"]}, "on": {"type": "boolean"}""")
        private val READ_PARAMS = obj("\"channel\", \"seq\"", """$CH, "seq": {"type": "integer", "minimum": 0}""")
        private val MEMBER_PARAMS = obj("\"member\"", """"member": {"type": "string"}""")
        private val FILE_PARAMS = obj("\"sha256\"", """"sha256": {"type": "string"}""")
        private val CREATE_PARAMS = obj("\"name\"", """"name": {"type": "string", "minLength": 1, "maxLength": 32}, "announce": {"type": "boolean"}""")
        private val RENAME_PARAMS = obj("\"channel\", \"name\"", """$CH, "name": {"type": "string", "minLength": 1, "maxLength": 32}""")
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

private fun refOf(p: JsonObject): MessageRef? {
    (p["place"] as? JsonObject)?.let { o ->
        val lon = (o["lon"] as? JsonPrimitive)?.doubleOrNull ?: return null
        val lat = (o["lat"] as? JsonPrimitive)?.doubleOrNull ?: return null
        return MessageRef.place(lon, lat)
    }
    (p["feature"] as? JsonObject)?.let { o -> return MessageRef.feature(o.text("layer") ?: return null, o.text("row") ?: return null) }
    return null
}

internal fun channelJson(c: Channel, names: Map<String, String>, waiting: Int) = buildJsonObject {
    put("id", c.id)
    put("kind", c.kind)
    put("name", if (c.isDirect) names[c.member] ?: c.member else c.name)
    if (c.isDirect) put("member", c.member)
    put("can_send", c.canSend)
    put("unread", c.unread)
    put("last_seq", c.lastSeq)
    put("read_seq", c.readSeq)
    put("announce", c.sendRoles?.isEmpty() == true)
    if (waiting > 0) put("waiting", waiting)
}

private fun fileJson(f: MessageFile) = buildJsonObject {
    put("sha256", f.sha256)
    put("type", f.type)
    put("size", f.size)
    put("name", f.name)
    f.thumb?.let { put("thumb", it) }
    f.durationMs?.let { put("duration_ms", it) }
}

// A message's [r]; with where its feature is on this phone ([here]: its layer's name and fid), when it is.
private fun refJson(r: MessageRef, here: (MessageRef) -> Pair<String, Long>? = { null }): JsonElement = buildJsonObject {
    put("kind", r.kind)
    r.lon?.let { put("lon", it) }
    r.lat?.let { put("lat", it) }
    r.layer?.let { put("layer", it) }
    r.row?.let { put("row", it) }
    if (r.hidden) put("hidden", true)
    here(r)?.let { (layer, fid) ->
        put("layer_name", layer)
        put("fid", fid)
    }
}

internal fun messageJson(m: Message, names: Map<String, String>, me: String, here: (MessageRef) -> Pair<String, Long>? = { null }) = buildJsonObject {
    put("id", m.id)
    put("seq", m.seq)
    put("author", m.author)
    put("author_name", names[m.author] ?: m.author)
    put("mine", m.author == me)
    put("at", m.at.toString())
    if (m.deleted) {
        put("deleted", true)
        return@buildJsonObject
    }
    put("text", m.text)
    if (m.mentions.isNotEmpty()) putJsonArray("mentions") { m.mentions.forEach { add(JsonPrimitive(it)) } }
    if (m.files.isNotEmpty()) putJsonArray("files") { m.files.forEach { add(fileJson(it)) } }
    m.ref?.let { put("ref", refJson(it, here)) }
    m.replyTo?.let { put("reply_to", it) }
    if (m.editedAt != null) put("edited", true)
    // A call for help, a roll call or an outing (11.6), with what is known of it on its own page (call.list).
    m.call?.let { c -> putJsonObject("call") { put("kind", c.kind.wire); put("open", c.open) } }
    putJsonObject("reactions") {
        for ((e, who) in m.reactions) put(e, buildJsonArray { who.forEach { add(JsonPrimitive(it)) } })
    }
}

private fun outgoingJson(channel: String, m: OutgoingMessage) = buildJsonObject {
    put("id", m.id)
    put("channel", channel)
    put("at", Instant.now().toString())
    put("text", m.text)
    putJsonArray("mentions") { m.mentions.forEach { add(JsonPrimitive(it)) } }
    putJsonArray("files") { m.files.forEach { add(fileJson(it)) } }
    m.ref?.let { put("ref", refJson(it)) }
    m.replyTo?.let { put("reply_to", it) }
}

private fun outgoingOf(o: JsonObject) = OutgoingMessage(
    id = o.text("id")!!,
    text = o.text("text").orEmpty(),
    mentions = (o["mentions"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
    files = (o["files"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { f ->
        MessageFile(f.text("sha256")!!, f.text("type")!!, f.long("size") ?: 0, f.text("name").orEmpty(), f.text("thumb"), f.long("duration_ms"))
    },
    ref = (o["ref"] as? JsonObject)?.let { r ->
        MessageRef(r.text("kind").orEmpty(), (r["lon"] as? JsonPrimitive)?.doubleOrNull, (r["lat"] as? JsonPrimitive)?.doubleOrNull, r.text("layer"), r.text("row"))
    },
    replyTo = o.text("reply_to"),
)

private fun pendingJson(o: JsonObject, me: String, names: Map<String, String>) = buildJsonObject {
    for ((k, v) in o) if (k != "channel") put(k, v)
    put("author", me)
    put("author_name", names[me] ?: me)
    put("mine", true)
    put("pending", true)
    putJsonObject("reactions") {}
}
