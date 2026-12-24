package org.geocrew.storage

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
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
import org.geocrew.core.sync.KeyChanged
import org.geocrew.core.sync.Level
import org.geocrew.core.sync.MyAccess
import org.geocrew.core.sync.Reply
import org.geocrew.core.sync.ServerKey
import org.geocrew.core.sync.Transport
import org.geocrew.core.sync.Workspace as Rules
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// A project shared with a team's workspace, and its saved edits sent there, change by change (protocol v1 5.6, 8.1, 8.4).
@RunWith(AndroidJUnit4::class)
class SyncPushTest {
    // A server as far as sharing and pushing go: it keeps what it was sent, and can fail, or refuse a row.
    private class FakeServer : Transport {
        val layers = mutableListOf<JsonObject>()
        val pushes = mutableListOf<List<JsonObject>>()
        val applied = mutableSetOf<String>()
        val seqs = mutableMapOf<String, Long>() // the seq each applied change was given
        var seq = 0L
        var loseNextAnswer = false
        var refuse: String? = null

        // Files as protocol v1 9.2 has them; what happened, in order: a file stored by its hash, or "rows" for a push.
        val files = mutableMapOf<String, ByteArray>()
        private val uploads = mutableMapOf<String, Triple<String, Long, ByteArrayOutputStream>>()
        val events = mutableListOf<String>()
        var refuseUploads = false
        val tooLarge = mutableSetOf<String>() // files over max_file_size, by hash
        var maxFileSize = 1L
        val asked = mutableListOf<String>() // every upload started, by hash
        var leaderStays = false // the member leaving is the leader, who must hand over first
        val left = mutableListOf<String>()
        var whileRows: (() -> Unit)? = null // done once, while the next push waits on this server

        override fun sendBytes(method: String, path: String, token: String?, body: ByteArray): Reply {
            val id = path.substringAfter("/uploads/").substringBefore("?")
            val (sha, size, got) = uploads[id] ?: return Reply(404, """{"error": "not_found", "message": "no such upload"}""")
            if (path.substringAfter("offset=").toLong() != got.size().toLong()) return Reply(409, """{"error": "offset_mismatch", "message": "", "offset": ${got.size()}}""")
            got.write(body)
            if (got.size() < size) return Reply(200, """{"offset": ${got.size()}}""")
            uploads.remove(id)
            val hash = MessageDigest.getInstance("SHA-256").digest(got.toByteArray()).joinToString("") { "%02x".format(it) }
            if (hash != sha) return Reply(400, """{"error": "hash_mismatch", "message": ""}""")
            files[sha] = got.toByteArray()
            events += sha
            return Reply(201, """{"sha256": "$sha"}""")
        }

        override fun send(method: String, path: String, token: String?, body: String?): Reply {
            val o = body?.let { Json.parseToJsonElement(it).jsonObject }
            if (path.endsWith("/uploads")) asked += o!!.getValue("sha256").jsonPrimitive.content
            return when {
                path == "/api/v1/info" -> Reply(200, """{"protocol": 1, "capabilities": ["sync", "create"], "limits": {"max_push_batch": 2, "max_pull_batch": 1000, "max_file_size": $maxFileSize}}""")
                path == "/api/v1/workspaces" -> Reply(
                    201,
                    """{"workspace": {"id": "w1", "name": "${o!!.getValue("name").jsonPrimitive.content}", "leader": "m1", "invite_code": "K7QX2MPA"}, "member": {"id": "m1"}, "token": "t1"}""",
                )
                path.endsWith("/layers") -> {
                    assertEquals("t1", token)
                    layers += o!!
                    Reply(200, buildJsonObject { put("id", o.getValue("id")); put("geometry_type", o.getValue("geometry_type")); put("crs", o.getValue("crs")); put("fields", o.getValue("fields")); put("schema_version", 1); put("seq", ++seq) }.toString())
                }
                method == "DELETE" && path.contains("/members/") -> if (leaderStays) {
                    Reply(409, """{"error": "leader_must_transfer", "message": "the leader must hand over before leaving"}""")
                } else {
                    left += path.substringAfterLast("/")
                    Reply(204, "")
                }
                path.endsWith("/uploads") && refuseUploads -> Reply(403, """{"error": "forbidden", "message": "edit_rows is required"}""")
                path.endsWith("/uploads") && o!!.getValue("sha256").jsonPrimitive.content in tooLarge -> Reply(413, """{"error": "too_large", "message": "over max_file_size"}""")
                path.endsWith("/uploads") -> {
                    val sha = o!!.getValue("sha256").jsonPrimitive.content
                    if (sha in files) return Reply(200, """{"exists": true}""")
                    val id = "u_${uploads.size + files.size + 1}"
                    uploads[id] = Triple(sha, o.getValue("size").jsonPrimitive.long, ByteArrayOutputStream())
                    Reply(200, """{"upload": "$id", "offset": 0, "chunk_size": 4096}""")
                }
                path.endsWith("/rows") -> {
                    whileRows?.let { whileRows = null; it() }
                    val changes = o!!.getValue("changes").jsonArray.map { it.jsonObject }
                    pushes += changes
                    events += "rows"
                    val results = buildJsonArray {
                        for (c in changes) {
                            val id = c.getValue("id").jsonPrimitive.content
                            add(
                                buildJsonObject {
                                    put("id", id)
                                    when {
                                        c.getValue("row").jsonPrimitive.content == refuse -> {
                                            put("status", "rejected")
                                            put("error", "forbidden")
                                        }
                                        !applied.add(id) -> put("status", "duplicate")
                                        else -> {
                                            put("status", "applied")
                                            put("seq", ++seq)
                                            seqs[id] = seq
                                            put("conflicts", JsonArray(emptyList()))
                                        }
                                    }
                                },
                            )
                        }
                    }
                    if (loseNextAnswer) {
                        loseNextAnswer = false
                        throw IOException("the answer was lost") // applied, but the phone never heard
                    }
                    Reply(200, buildJsonObject { put("results", results); put("seq", seq) }.toString())
                }
                // Pulls bring nothing here: what this test sends is all there is.
                path.contains("/changes?") -> Reply(200, """{"layers": [], "rows": [], "conflicts": [], "seq": $seq, "more": false}""")
                else -> Reply(404, """{"error": "not_found", "message": "$path"}""")
            }
        }
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-sync")
    private val server = FakeServer()
    private lateinit var registry: ActionRegistry
    private lateinit var workspace: Workspace

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        workspace = Workspace(Projects(root, File(context.noBackupFilesDir, "journals-sync").apply { deleteRecursively() }))
        val accounts = File(context.noBackupFilesDir, "sync-test").apply { deleteRecursively() }
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            AttachmentActions(workspace, context.filesDir).actions.forEach(::register)
            SyncActions(workspace, accounts, lock = this) { _, _ -> server }.also {
                it.actions.forEach(::register)
                workspace.afterOpen = it::adopt
            }
        }
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    // Another action, run while sync.now waits on the server: it may not wait on sync.now, which waits on it.
    private fun meanwhile(action: String, params: String = "{}"): Outcome = runBlocking {
        withTimeout(10_000) { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }
    }

    private fun output(outcome: Outcome): JsonObject {
        assertTrue(outcome is Outcome.Done, outcome.toString())
        return outcome.output.jsonObject
    }

    private fun add(name: String, x: Double) {
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [$x, 30.6]}, "properties": {"点名": "$name"}}""")
    }

    @Test
    fun theServerKeyCheckedIsPinnedAndAChangedKeyRefused() {
        val pins = mutableListOf<String?>()
        var changed = false
        // The key the server shows: after the change, "another-key".
        val shown = { if (changed) "another-key" else "the-key" }
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            SyncActions(workspace, File(context.noBackupFilesDir, "sync-test-pin").apply { deleteRecursively() }, { ServerKey(shown(), trusted = false) }) { _, pin ->
                pins += pin
                if (pin != shown()) Transport { _, _, _, _ -> throw KeyChanged(shown()) } else server
            }.actions.forEach(::register)
        }
        assertEquals("the-key", output(run(SyncActions.KEY, """{"server": "https://fake"}""")).getValue("fingerprint").jsonPrimitive.content)
        run(Workspace.CREATE, """{"name": "固定", "language": "zh"}""")
        output(run(SyncActions.SHARE, """{"server": "https://fake", "pin": "the-key", "nickname": "组长", "device": "test"}"""))
        assertEquals("the-key", output(run(SyncActions.STATUS)).getValue("fingerprint").jsonPrimitive.content)
        output(run(SyncActions.NOW))
        assertEquals(listOf<String?>("the-key"), pins.distinct(), "every call takes only the pinned key")
        changed = true
        assertEquals(SyncActions.KEY_CHANGED, (run(SyncActions.NOW) as Outcome.Failed).code)

        // The new key is taken only as the one the user checked, and only if the server shows it (ADR 0014).
        assertEquals(SyncActions.KEY_CHANGED, (run(SyncActions.REPIN, """{"fingerprint": "a-key-nobody-shows"}""") as Outcome.Failed).code)
        assertEquals("the-key", output(run(SyncActions.STATUS)).getValue("fingerprint").jsonPrimitive.content)
        assertEquals(1, output(run(SyncActions.REPIN, """{"fingerprint": "another-key"}""")).getValue("projects").jsonPrimitive.content.toInt())
        assertEquals("another-key", output(run(SyncActions.STATUS)).getValue("fingerprint").jsonPrimitive.content)
        output(run(SyncActions.NOW))
        // Not the AI's to do: it would change whom the phone trusts.
        val ai = runBlocking { registry.invoke(Caller.AI, SyncActions.REPIN, Json.parseToJsonElement("""{"fingerprint": "another-key"}""").jsonObject) }
        assertTrue(ai !is Outcome.Done, ai.toString())
    }

    @Test
    fun aPhotoGoesWithItsFeatureItsThumbnailBeforeAndTheOriginalAfter() {
        run(Workspace.CREATE, """{"name": "照片", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        val jpeg = File(context.cacheDir, "露头.jpg")
        jpeg.outputStream().use { out ->
            Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(160, 120, 80)) }.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        val photo = output(run(AttachmentActions.IMPORT, """{"path": "${jpeg.path}"}"""))
        val file = photo.getValue("file").jsonPrimitive.content
        val thumb = photo.getValue("thumb").jsonPrimitive.content
        val attachment = buildJsonObject { for (k in listOf("file", "thumb", "type", "size", "name")) put(k, photo.getValue(k)) }
        run(Editing.ADD, buildJsonObject {
            put("layer", "野外点")
            put("geometry", Json.parseToJsonElement("""{"type": "Point", "coordinates": [114.3, 30.6]}"""))
            put("properties", buildJsonObject { put("点名", "D001") })
            put("attachments", buildJsonArray { add(attachment) })
        }.toString())
        run(Editing.SAVE, """{"layer": "野外点"}""")

        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))
        // The thumbnail before the rows, the original after them (protocol v1 9.3); each as it is.
        assertEquals(listOf(thumb, "rows", file), server.events)
        assertTrue(server.files.getValue(file).contentEquals(jpeg.readBytes()), "the original, whole")
        // The attachment row after the feature row it hangs on, with what the protocol has for it.
        val changes = server.pushes.flatten()
        val row = changes.indexOfFirst { it.getValue("layer").jsonPrimitive.content != "attachments" }
        val att = changes.indexOfFirst { it.getValue("layer").jsonPrimitive.content == "attachments" }
        assertTrue(row in 0 until att, changes.toString())
        val set = changes[att].getValue("set").jsonObject
        assertEquals(changes[row].getValue("row").jsonPrimitive.content, set.getValue("target_row").jsonObject.getValue("value").jsonPrimitive.content)
        assertEquals(workspace.current!!.layers.single().id, set.getValue("target_layer").jsonObject.getValue("value").jsonPrimitive.content)
        assertEquals(file to thumb, set.getValue("file").jsonObject.getValue("value").jsonPrimitive.content to set.getValue("thumb").jsonObject.getValue("value").jsonPrimitive.content)
        assertEquals("image/jpeg", set.getValue("type").jsonObject.getValue("value").jsonPrimitive.content)
        assertEquals(0, output(run(SyncActions.STATUS)).getValue("files").jsonPrimitive.int, "every file is up")

        // The photo taken off: its row goes deleted; nothing is uploaded again.
        val fid = workspace.current!!.target("野外点").store.features().single().fid
        run(Editing.ATTACHMENTS, """{"layer": "野外点", "fid": $fid, "attachments": []}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        output(run(SyncActions.NOW))
        val deleted = server.pushes.last().single()
        assertEquals("attachments" to changes[att].getValue("row").jsonPrimitive.content, deleted.getValue("layer").jsonPrimitive.content to deleted.getValue("row").jsonPrimitive.content)
        assertEquals("true", deleted.getValue("delete").jsonObject.getValue("value").toString())
        assertTrue(deleted.getValue("base_seq").jsonPrimitive.long > 0, "from the seq its creation was taken at, so the server takes the deletion")
        assertEquals(listOf(thumb, "rows", file, "rows"), server.events)
    }

    // A photo as attachment.import gives it, for feature.add.
    private fun photo(name: String, color: Int): JsonObject {
        val jpeg = File(context.cacheDir, name)
        jpeg.outputStream().use { Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        val imported = output(run(AttachmentActions.IMPORT, """{"path": "${jpeg.path}"}"""))
        return buildJsonObject { for (k in listOf("file", "thumb", "type", "size", "name")) put(k, imported.getValue(k)) }
    }

    private fun addWith(name: String, attachment: JsonObject) = run(
        Editing.ADD,
        buildJsonObject {
            put("layer", "野外点")
            put("geometry", Json.parseToJsonElement("""{"type": "Point", "coordinates": [114.3, 30.6]}"""))
            put("properties", buildJsonObject { put("点名", name) })
            put("attachments", buildJsonArray { add(attachment) })
        }.toString(),
    )

    // Kept for Wi-Fi (protocol v1 9.3): the thumbnail and the point go, the photo itself once the phone is on it.
    @Test
    fun originalsKeptForWifiWaitWhileTheRestGoes() {
        var wifi = false
        val asked = mutableListOf<String>()
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            AttachmentActions(workspace, context.filesDir).actions.forEach(::register)
            SyncActions(workspace, File(context.noBackupFilesDir, "sync-test-wifi").apply { deleteRecursively() }, lock = this, originals = { asked += it; wifi }) { _, _ -> server }
                .actions.forEach(::register)
        }
        run(Workspace.CREATE, """{"name": "流量", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        val first = photo("wifi-a.jpg", Color.RED)
        addWith("D001", first)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        fun JsonObject.hash(key: String) = getValue(key).jsonPrimitive.content
        fun waits() = output(run(SyncActions.STATUS)).let { it.getValue("files").jsonPrimitive.int to it["for_wifi"]?.jsonPrimitive?.content }

        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))
        assertEquals(listOf(first.hash("thumb"), "rows"), server.events)
        assertEquals(1 to "true", waits(), "it waits, and why is said")
        // Another photo: again all but the originals.
        run(Editing.START, """{"layer": "野外点"}""")
        val second = photo("wifi-b.jpg", Color.BLUE)
        addWith("D002", second)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        output(run(SyncActions.NOW))
        assertEquals(listOf(first.hash("thumb"), "rows", second.hash("thumb"), "rows"), server.events)
        assertEquals(2 to "true", waits())
        wifi = true
        output(run(SyncActions.NOW))
        assertEquals(setOf(first.hash("file"), second.hash("file")), server.events.drop(4).toSet())
        assertEquals(0 to null, waits())
        assertEquals(setOf("http://fake"), asked.toSet(), "asked of the project's own server")
    }

    @Test
    fun refusedUploadsLeaveTheRestOfTheSyncAlone() {
        run(Workspace.CREATE, """{"name": "只读", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        addWith("D001", photo("a.jpg", Color.RED))
        run(Editing.SAVE, """{"layer": "野外点"}""")
        server.refuseUploads = true
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组员", "device": "test"}"""))
        assertTrue(server.pushes.flatten().isNotEmpty(), "the changes went")
        assertEquals(2, output(run(SyncActions.STATUS)).getValue("files").jsonPrimitive.int, "the photo and its thumbnail wait")

        // A photo taken off before its row ever went: its files wait no more; the one still on a feature does.
        val other = photo("b.jpg", Color.BLUE)
        addWith("D002", other)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        assertEquals(4, output(run(SyncActions.STATUS)).getValue("files").jsonPrimitive.int)
        val fid = workspace.current!!.target("野外点").store.features().first { it.properties["点名"]?.jsonPrimitive?.content == "D002" }.fid
        run(Editing.ATTACHMENTS, """{"layer": "野外点", "fid": $fid, "attachments": []}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        assertEquals(2, output(run(SyncActions.STATUS)).getValue("files").jsonPrimitive.int)

        // A point made and deleted before it ever went: nor do its photo's files (review finding 6).
        addWith("D003", photo("c.jpg", Color.GREEN))
        run(Editing.SAVE, """{"layer": "野外点"}""")
        assertEquals(4, output(run(SyncActions.STATUS)).getValue("files").jsonPrimitive.int)
        val third = workspace.current!!.target("野外点").store.features().first { it.properties["点名"]?.jsonPrimitive?.content == "D003" }.fid
        run(Editing.DELETE, """{"layer": "野外点", "fid": $third}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        assertEquals(2, output(run(SyncActions.STATUS)).getValue("files").jsonPrimitive.int)
    }

    @Test
    fun aFileOverTheServersLimitHoldsUpNoOther() {
        run(Workspace.CREATE, """{"name": "太大", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        val big = photo("big.jpg", Color.RED)
        val small = photo("small.jpg", Color.BLUE)
        addWith("D001", big)
        addWith("D002", small)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        val bigFile = big.getValue("file").jsonPrimitive.content
        server.tooLarge += bigFile
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))
        // The original queued first is refused as too large; the one after it still goes, and both thumbnails.
        assertTrue(small.getValue("file").jsonPrimitive.content in server.files, server.events.toString())
        assertTrue(big.getValue("thumb").jsonPrimitive.content in server.files)
        assertTrue(bigFile !in server.files)
        // Said apart, with the server's limit, and not counted among the files to upload.
        val status = output(run(SyncActions.STATUS))
        assertEquals(0, status.getValue("files").jsonPrimitive.int, "the one too large is not counted as waiting")
        assertEquals(1, status.getValue("too_large").jsonPrimitive.int)
        assertEquals(1L, status.getValue("max_file_size").jsonPrimitive.long)

        // The limit as it was: it is not sent again.
        assertEquals(1, server.asked.count { it == bigFile })
        output(run(SyncActions.NOW))
        assertEquals(1, server.asked.count { it == bigFile }, "not tried again while the limit stays")
        assertEquals(1, output(run(SyncActions.STATUS)).getValue("too_large").jsonPrimitive.int)

        // The limit raised: it is tried again, and goes.
        server.maxFileSize = 1L shl 30
        server.tooLarge -= bigFile
        output(run(SyncActions.NOW))
        assertTrue(bigFile in server.files, "sent once the limit changed")
        val after = output(run(SyncActions.STATUS))
        assertEquals(0, after.getValue("too_large").jsonPrimitive.int)
        assertEquals(0, after.getValue("files").jsonPrimitive.int)
    }

    @Test
    fun editsACrashLeftInAJournalHoldUpAPullUntilTheyAreSavedOrDropped() {
        run(Workspace.CREATE, """{"name": "崩溃后", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        add("D001", 114.3)
        // As a crash leaves it: the edit in the journal on disk, the layer not being edited.
        val project = workspace.current!!
        val journal = File(project.journals, "${project.layers.single().id}.jsonl")
        val left = journal.readText()
        run(Editing.DISCARD, """{"layer": "野外点"}""")
        val stopped = run(Editing.STOP, """{"layer": "野外点"}""")
        assertTrue(stopped is Outcome.Done, stopped.toString())
        journal.writeText(left)
        val refused = run(SyncActions.JOIN, """{"server": "http://fake", "invite_code": "K7QX2MPA", "nickname": "组员", "device": "test"}""")
        assertEquals(SyncActions.UNSAVED, (refused as? Outcome.Failed)?.code, refused.toString())

        // One that cannot be read is moved aside, kept for a person to look at: it holds nothing up for good.
        journal.writeText("not a journal\n")
        assertFalse(project.journaled(project.layers.single().id))
        assertFalse(journal.exists())
        assertTrue(project.journals.listFiles().orEmpty().any { it.name.startsWith(journal.name + ".unreadable-") })
        output(run(Editing.START, """{"layer": "野外点"}"""))
    }

    @Test
    fun aSharedLayerThisMemberMayNotEditIsReadOnlyHere() {
        run(Workspace.CREATE, """{"name": "只能看", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        add("D001", 114.3)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组员", "device": "test"}"""))
        run(Editing.STOP, """{"layer": "野外点"}""")
        // The team, as a sync found it: rows to view, none to edit on this layer.
        val project = workspace.current!!
        val layer = project.layers.single().id
        val all = mapOf(Rules.VIEW_ROWS to Level.ALL, Rules.KEEP_ROWS to Level.ALL, Rules.EDIT_ROWS to Level.ALL, Rules.DELETE_ROWS to Level.ALL)
        val accounts = SyncAccounts(File(context.noBackupFilesDir, "sync-test"))
        accounts.putTeam(
            project.id,
            Team("m9", archived = false, access = MyAccess(1, false, all, mapOf(layer to mapOf(Rules.EDIT_ROWS to Level.NONE, Rules.DELETE_ROWS to Level.NONE)))),
        )
        output(run(Editing.START, """{"layer": "野外点"}"""))
        val fid = project.target("野外点").store.features().single().fid
        for (refused in listOf(
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.4, 30.6]}, "properties": {"点名": "D002"}}"""),
            run(Editing.VALUES, """{"layer": "野外点", "fid": $fid, "values": {"点名": "D009"}}"""),
            run(Editing.DELETE, """{"layer": "野外点", "fid": $fid}"""),
        )) {
            assertEquals("read-only", (refused as? Outcome.Failed)?.code, refused.toString())
        }

        // Asked at each edit: once a sync finds editing allowed again, the layer takes edits as it is, not only when
        // edited anew; deleting goes by delete_rows, still none.
        accounts.putTeam(
            project.id,
            Team("m9", archived = false, access = MyAccess(2, false, all, mapOf(layer to mapOf(Rules.DELETE_ROWS to Level.NONE)))),
        )
        output(run(Editing.VALUES, """{"layer": "野外点", "fid": $fid, "values": {"点名": "D009"}}"""))
        val deleting = run(Editing.DELETE, """{"layer": "野外点", "fid": $fid}""")
        assertEquals("read-only", (deleting as? Outcome.Failed)?.code, deleting.toString())
    }

    /** The team lets this member edit their own rows only: a calculation leaves teammates' as they are and says how many; with none to edit, it does not run. */
    @Test
    fun aCalculationChangesOnlyWhatThisMemberMayEdit() {
        run(Workspace.CREATE, """{"name": "只能改自己的", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        for (i in 1..4) add("D00$i", 114.3)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组员", "device": "test"}"""))
        output(run(SyncActions.NOW))
        val project = workspace.current!!
        val layer = project.layers.single().id
        // The first two are a teammate's; a fifth was made here and never sent.
        project.data { it.sql("UPDATE ${ProjectFormat.ROWS_TABLE} SET owner = 'other', seq = 9 WHERE fid <= 2") }
        add("D005", 114.3)
        val all = mapOf(Rules.VIEW_ROWS to Level.ALL, Rules.KEEP_ROWS to Level.ALL, Rules.EDIT_ROWS to Level.OWN)
        val accounts = SyncAccounts(File(context.noBackupFilesDir, "sync-test"))
        fun allow(edit: Level) = accounts.putTeam(project.id, Team("m9", archived = false, access = MyAccess(1, false, all, mapOf(layer to mapOf(Rules.EDIT_ROWS to edit)))))
        allow(Level.OWN)
        CalculateActions(workspace).actions.forEach(registry::register)
        val asked = """{"layer": "野外点", "field": "点名", "expression": "'新' || 点名"}"""
        val look = output(run(CalculateActions.PREVIEW, asked))
        assertEquals(listOf("5", "3", """{"not_yours":2}"""), listOf("asked", "set", "left").map { look.getValue(it).toString() })
        assertEquals("not_yours", look.getValue("first").jsonArray[0].jsonObject.getValue("why").jsonPrimitive.content)
        fun names() = output(run(Workspace.FEATURES, """{"layer": "野外点"}""")).getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }
        output(run(CalculateActions.CALCULATE, asked))
        assertEquals(listOf("D001", "D002", "新D003", "新D004", "新D005"), names().sortedBy { it.takeLast(1) })
        // Emptying what cannot be worked out empties none of a teammate's either.
        output(run(CalculateActions.CALCULATE, """{"layer": "野外点", "field": "点名", "expression": "NULL", "clear": true}"""))
        assertEquals(listOf("D001", "D002", "null", "null", "null"), names().sorted())
        allow(Level.NONE)
        for (action in listOf(CalculateActions.PREVIEW, CalculateActions.CALCULATE)) assertEquals("read-only", (run(action, asked) as? Outcome.Failed)?.code)
    }

    @Test
    fun layersGoWithTheirStyleAndPlaceAndChangesOfThemAfter() {
        run(Workspace.CREATE, """{"name": "样式", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "泉点", "language": "zh"}""")
        run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#1e88e5", "size": 8}}""")
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))
        val project = workspace.current!!
        val point = project.layers.single { it.name == "野外点" }
        val made = server.layers.associateBy { it.getValue("id").jsonPrimitive.content }
        assertEquals("#1e88e5", made.getValue(point.id).getValue("style").jsonObject.getValue("color").jsonPrimitive.content)
        assertEquals(project.layers.map { it.id }, project.layers.sortedBy { made.getValue(it.id).getValue("order").jsonPrimitive.double }.map { it.id }, "each with its place")

        // Changed here after: the style goes as the layer's row, from the seq its creation was given.
        run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#e53935"}}""")
        output(run(SyncActions.NOW))
        val style = server.pushes.last().single()
        assertEquals("layers" to point.id, style.getValue("layer").jsonPrimitive.content to style.getValue("row").jsonPrimitive.content)
        assertEquals("#e53935", style.getValue("set").jsonObject.getValue("style").jsonObject.getValue("value").jsonObject.getValue("color").jsonPrimitive.content)
        assertTrue(style.getValue("base_seq").jsonPrimitive.long > 0)

        // Moved: the layers whose place changed go with their new one.
        val before = project.layers.map { it.name }
        run(Workspace.LAYER_ORDER, buildJsonObject { put("layers", buildJsonArray { before.reversed().forEach { add(JsonPrimitive(it)) } }) }.toString())
        output(run(SyncActions.NOW))
        val moved = server.pushes.last().associate { it.getValue("row").jsonPrimitive.content to it.getValue("set").jsonObject.getValue("order").jsonObject.getValue("value").jsonPrimitive.int }
        assertEquals(project.layers.withIndex().associate { (i, l) -> l.id to i }, moved)

        // A layer made after sharing is the team's from the next sync (protocol v1 7.1), made there with its place; until
        // then, dragged to the top, it moves no shared one.
        run(Workspace.LAYER_CREATE, """{"name": "钻孔", "language": "zh"}""")
        val pushes = server.pushes.size
        run(Workspace.LAYER_MOVE, """{"layer": "钻孔", "index": 0}""")
        output(run(SyncActions.NOW))
        assertEquals(pushes, server.pushes.size, "no place to send")
        val drill = project.layers.single { it.name == "钻孔" }
        assertEquals(0.0, server.layers.single { it.getValue("id").jsonPrimitive.content == drill.id }.getValue("order").jsonPrimitive.double)
        // Moving one with layer.move sends the places among the shared that changed.
        val last = project.layers.last()
        run(Workspace.LAYER_MOVE, """{"layer": "${last.name}", "index": 0}""")
        output(run(SyncActions.NOW))
        val again = server.pushes.drop(pushes).flatten()
            .associate { it.getValue("row").jsonPrimitive.content to it.getValue("set").jsonObject.getValue("order").jsonObject.getValue("value").jsonPrimitive.int }
        assertEquals(project.layers.withIndex().associate { (i, l) -> l.id to i }, again)
    }

    @Test
    fun aProjectIsSharedAndItsEditsSent() {
        run(Workspace.CREATE, """{"name": "协同", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        add("D001", 114.3)
        add("D002", 114.4)
        add("D003", 114.5)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        assertEquals(false, output(run(SyncActions.STATUS)).getValue("linked").jsonPrimitive.content.toBoolean())

        val shared = output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))
        assertEquals("K7QX2MPA", shared.getValue("invite_code").jsonPrimitive.content)
        assertEquals(3, shared.getValue("sent").jsonPrimitive.int)
        // The layer goes with its own id, its kind and fields by the ids the project keeps.
        val project = workspace.current!!
        val layer = server.layers.single()
        assertEquals(project.layers.single().id, layer.getValue("id").jsonPrimitive.content)
        assertEquals("Point", layer.getValue("geometry_type").jsonPrimitive.content)
        val ids = project.fieldIds("野外点")
        assertEquals(ids.values.toSet(), layer.getValue("fields").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }.toSet())
        // Every feature as a new row, two a request as the server allows.
        assertEquals(listOf(2, 1), server.pushes.map { it.size })
        val first = server.pushes.first().first()
        assertEquals(0L, first.getValue("base_seq").jsonPrimitive.long)
        val set = first.getValue("set").jsonObject
        assertTrue("geom" in set && ids.getValue("点名") in set, set.toString())
        assertEquals(0, output(run(SyncActions.STATUS)).getValue("waiting").jsonPrimitive.int)

        // A saved change goes as only what changed.
        run(Editing.VALUES, """{"layer": "野外点", "fid": 1, "values": {"描述": "花岗岩"}}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        assertEquals(1, output(run(SyncActions.NOW)).getValue("sent").jsonPrimitive.int)
        val change = server.pushes.last().single().getValue("set").jsonObject
        assertEquals(setOf(ids.getValue("描述")), change.keys)
        // A row this phone made: its creation's seq is its base, before any pull has seen it (protocol v1 8.2).
        val last = server.pushes.last().single()
        val creation = server.pushes.flatten().first { it.getValue("row") == last.getValue("row") }
        assertEquals(server.seqs.getValue(creation.getValue("id").jsonPrimitive.content), last.getValue("base_seq").jsonPrimitive.long)

        // An answer lost on the way: the same change goes again, and the server knows it.
        run(Editing.VALUES, """{"layer": "野外点", "fid": 2, "values": {"描述": "片麻岩"}}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        server.loseNextAnswer = true
        assertEquals(SyncActions.OFFLINE, (run(SyncActions.NOW) as Outcome.Failed).code)
        assertEquals(1, output(run(SyncActions.STATUS)).getValue("waiting").jsonPrimitive.int)
        val lost = server.pushes.last().single().getValue("id").jsonPrimitive.content
        run(SyncActions.NOW)
        assertEquals(lost, server.pushes.last().single().getValue("id").jsonPrimitive.content, "the same change id")
        assertEquals(0, output(run(SyncActions.STATUS)).getValue("waiting").jsonPrimitive.int)

        // A refused change stays on the phone and is not sent again.
        server.refuse = project.rowId(project.layers.single().id, 3)
        run(Editing.DELETE, """{"layer": "野外点", "fid": 3}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        assertEquals(1, output(run(SyncActions.NOW)).getValue("rejected").jsonPrimitive.int)
        val pushesSoFar = server.pushes.size
        run(SyncActions.NOW)
        assertEquals(pushesSoFar, server.pushes.size, "nothing more to send")
        assertEquals(1, output(run(SyncActions.STATUS)).getValue("rejected").jsonPrimitive.int)
        assertEquals(SyncActions.LINKED, (run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}""") as Outcome.Failed).code)
    }

    @Test
    fun aPointAddedWhileAPushWaitsIsKeptAndSentOnceNextTime() {
        run(Workspace.CREATE, """{"name": "等待", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        add("D001", 114.3)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))
        add("D002", 114.4)
        run(Editing.SAVE, """{"layer": "野外点"}""")

        // While D002 goes, the geologist adds D003 and saves it: neither waits for the other.
        val meantime = ArrayList<Outcome>()
        server.whileRows = {
            meantime += meanwhile(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.5, 30.6]}, "properties": {"点名": "D003"}}""")
            meantime += meanwhile(Editing.SAVE, """{"layer": "野外点"}""")
        }
        assertEquals(1, output(run(SyncActions.NOW)).getValue("sent").jsonPrimitive.int)
        assertEquals(2, meantime.size)
        meantime.forEach { assertTrue(it is Outcome.Done, it.toString()) }
        assertEquals(1, output(run(SyncActions.STATUS)).getValue("waiting").jsonPrimitive.int, "D003 waits for the next sync")
        assertEquals(3, workspace.current!!.target("野外点").store.features().size)

        assertEquals(1, output(run(SyncActions.NOW)).getValue("sent").jsonPrimitive.int)
        assertEquals(0, output(run(SyncActions.STATUS)).getValue("waiting").jsonPrimitive.int)
        // Every change went once: three rows made, none sent twice.
        val sent = server.pushes.flatten().map { it.getValue("id").jsonPrimitive.content }
        assertEquals(sent.distinct(), sent)
        assertEquals(3, server.pushes.flatten().map { it.getValue("row").jsonPrimitive.content }.distinct().size)
        assertEquals(0, output(run(SyncActions.NOW)).getValue("sent").jsonPrimitive.int)
    }

    @Test
    fun aProjectClosedWhileAPushWaitsIsLeftAloneAndItsChangeSentOnce() {
        run(Workspace.CREATE, """{"name": "关闭", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        add("D001", 114.3)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))
        add("D002", 114.4)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        val closed = workspace.current!!

        var close: Outcome? = null
        server.whileRows = { close = meanwhile(Workspace.CLOSE) }
        // The server took D002, but the project was closed before the phone heard: nothing more of it is touched.
        assertEquals(SyncActions.CLOSED, (run(SyncActions.NOW) as Outcome.Failed).code)
        assertTrue(close is Outcome.Done, close.toString())
        assertEquals(null, workspace.current)
        val first = server.pushes.last().single().getValue("id").jsonPrimitive.content

        run(Workspace.OPEN, """{"name": "关闭"}""")
        assertTrue(workspace.current !== closed)
        assertEquals(1, output(run(SyncActions.STATUS)).getValue("waiting").jsonPrimitive.int, "D002 is still to go")
        output(run(SyncActions.NOW))
        assertEquals(first, server.pushes.last().single().getValue("id").jsonPrimitive.content, "the same change, which the server knows")
        assertEquals(0, output(run(SyncActions.STATUS)).getValue("waiting").jsonPrimitive.int)
        // On the server, D002 is one row, applied once.
        assertEquals(2, server.applied.size)
        assertEquals(2, workspace.current!!.target("野外点").store.features().size)
    }

    @Test
    fun aProjectThatLeavesItsTeamWhileAPushWaitsKeepsNothingOfTheTeam() {
        run(Workspace.CREATE, """{"name": "边发边退", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        add("D001", 114.3)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))
        add("D002", 114.4)
        run(Editing.SAVE, """{"layer": "野外点"}""")

        var left: Outcome? = null
        server.whileRows = { left = meanwhile(SyncActions.LEAVE, """{"here_only": true}""") }
        assertEquals(SyncActions.CLOSED, (run(SyncActions.NOW) as Outcome.Failed).code)
        assertTrue(left is Outcome.Done, left.toString())
        assertEquals(false, output(run(SyncActions.STATUS)).getValue("linked").jsonPrimitive.content.toBoolean())

        // Shared again, with a new team: every point goes there, as if there had been no other.
        server.pushes.clear()
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))
        assertEquals(2, server.pushes.flatten().map { it.getValue("row").jsonPrimitive.content }.distinct().size)
        assertEquals(0, output(run(SyncActions.STATUS)).getValue("waiting").jsonPrimitive.int)
    }

    @Test
    fun aServerGoneIsLetGoOfOnThisPhoneOnly() {
        var down = false
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            SyncActions(workspace, File(context.noBackupFilesDir, "sync-test-gone").apply { deleteRecursively() }) { _, _ ->
                if (down) Transport { _, _, _, _ -> throw IOException("connection refused") } else server
            }.actions.forEach(::register)
        }
        run(Workspace.CREATE, """{"name": "停机", "language": "zh"}""")
        output(run(SyncActions.SHARE, """{"server": "https://fake", "nickname": "组长", "device": "test"}"""))
        down = true
        assertEquals(SyncActions.OFFLINE, (run(SyncActions.LEAVE) as Outcome.Failed).code)
        assertTrue(output(run(SyncActions.STATUS)).getValue("linked").jsonPrimitive.content.toBoolean())

        assertEquals("true", output(run(SyncActions.LEAVE, """{"here_only": true}""")).getValue("here_only").jsonPrimitive.content)
        assertEquals(false, output(run(SyncActions.STATUS)).getValue("linked").jsonPrimitive.content.toBoolean())
        assertTrue(server.left.isEmpty(), "the server is not asked")
    }

    @Test
    fun aMemberLeavesAndTheProjectStaysAsItsOwn() {
        run(Workspace.CREATE, """{"name": "离开", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        add("D001", 114.3)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))

        // The leader hands over first: nothing changes here.
        server.leaderStays = true
        assertEquals(SyncActions.LEADER_MUST_TRANSFER, (run(SyncActions.LEAVE) as Outcome.Failed).code)
        assertTrue(output(run(SyncActions.STATUS)).getValue("linked").jsonPrimitive.content.toBoolean())

        // A member leaves: the server takes it out; here the project is this phone's own, its edits not recorded.
        server.leaderStays = false
        run(Editing.START, """{"layer": "野外点"}""")
        add("D002", 114.4)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        output(run(SyncActions.LEAVE))
        assertEquals(listOf("m1"), server.left)
        assertEquals(false, output(run(SyncActions.STATUS)).getValue("linked").jsonPrimitive.content.toBoolean())
        assertEquals(SyncActions.NOT_LINKED, (run(SyncActions.NOW) as Outcome.Failed).code)
        assertEquals(2, workspace.current!!.target("野外点").store.features().size, "the features stay")
        assertTrue(workspace.current!!.outbox.isEmpty())

        // Shared with a team again, it goes whole: both points, the one never sent too.
        val pushes = server.pushes.size
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))
        assertEquals(2, server.pushes.drop(pushes).flatten().count { it.getValue("layer").jsonPrimitive.content != "layers" })
    }

    @Test
    fun aRefusedChangeIsListedThenSentAgainOrGivenUp() {
        run(Workspace.CREATE, """{"name": "被拒", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        add("D001", 114.3)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组员", "device": "test"}"""))
        val project = workspace.current!!
        val fid = project.target("野外点").store.features().single().fid
        val row = project.rowId(project.layers.single().id, fid)
        fun rename(to: String) {
            run(Editing.START, """{"layer": "野外点"}""")
            output(run(Editing.VALUES, """{"layer": "野外点", "fid": $fid, "values": {"点名": "$to"}}"""))
            output(run(Editing.SAVE, """{"layer": "野外点"}"""))
        }
        fun refused() = output(run(SyncActions.REJECTED)).getValue("rejected").jsonArray.map { it.jsonObject }

        // Refused: listed with why, what and where.
        server.refuse = row
        rename("D001-改")
        output(run(SyncActions.NOW))
        val listed = refused().single()
        assertEquals(listOf("forbidden", "feature", "野外点", "D001-改"), listOf("reason", "kind", "layer", "name").map { listed.getValue(it).jsonPrimitive.content })
        assertEquals(fid, listed.getValue("fid").jsonPrimitive.long)
        assertEquals(listOf("点名"), listed.getValue("fields").jsonArray.map { it.jsonPrimitive.content })

        // Allowed again, sent again: it goes, as it was.
        server.refuse = null
        assertEquals(1, output(run(SyncActions.RETRY, buildJsonObject { put("change", listed.getValue("id")) }.toString())).getValue("retried").jsonPrimitive.int)
        output(run(SyncActions.NOW))
        val sent = server.pushes.last().single()
        assertEquals(row, sent.getValue("row").jsonPrimitive.content)
        assertEquals(listed.getValue("id"), sent.getValue("id"), "the same change, so the server sees a retry of it")
        assertTrue(refused().isEmpty())

        // Refused again and given up: it is not sent, and the name here stays.
        server.refuse = row
        rename("D001-再改")
        output(run(SyncActions.NOW))
        output(run(SyncActions.DISCARD, buildJsonObject { put("change", refused().single().getValue("id")) }.toString()))
        assertTrue(refused().isEmpty())
        assertEquals(0, output(run(SyncActions.STATUS)).getValue("rejected").jsonPrimitive.int)
        val pushes = server.pushes.size
        server.refuse = null
        output(run(SyncActions.NOW))
        assertEquals(pushes, server.pushes.size, "nothing to send")
        assertEquals("D001-再改", project.target("野外点").store.feature(fid)!!.properties["点名"]?.jsonPrimitive?.content)
    }

    // A team's snapshot copied as a new project takes along the attachment files its rows name: the snapshot itself holds none.
    @Test
    fun aSnapshotCopiedAsANewProjectKeepsItsPhotos() {
        run(Workspace.CREATE, """{"name": "照片", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        val jpeg = File(context.cacheDir, "露头.jpg")
        jpeg.outputStream().use { out ->
            Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(160, 120, 80)) }.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        val photo = output(run(AttachmentActions.IMPORT, """{"path": "${jpeg.path}"}"""))
        val file = photo.getValue("file").jsonPrimitive.content
        val thumb = photo.getValue("thumb").jsonPrimitive.content
        run(Editing.ADD, buildJsonObject {
            put("layer", "野外点")
            put("geometry", Json.parseToJsonElement("""{"type": "Point", "coordinates": [114.3, 30.6]}"""))
            put("properties", buildJsonObject { put("点名", "D001") })
            put("attachments", buildJsonArray { add(buildJsonObject { for (k in listOf("file", "thumb", "type", "size", "name")) put(k, photo.getValue(k)) }) })
        }.toString())
        run(Editing.SAVE, """{"layer": "野外点"}""")
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))
        // Today's snapshot taken again, now with the photo's row.
        run(Workspace.CLOSE)
        val projects = File(root, ProjectFormat.PROJECTS)
        File(projects, "照片/${ProjectFormat.SNAPSHOTS}").deleteRecursively()
        output(run(Workspace.OPEN, """{"name": "照片"}"""))

        val day = output(run(Workspace.SNAPSHOTS)).getValue("days").jsonArray.first().jsonPrimitive.content
        val copied = output(run(Workspace.SNAPSHOT_COPY, """{"day": "$day"}""")).getValue("name").jsonPrimitive.content
        val attachments = File(projects, "$copied/${ProjectFormat.ATTACHMENTS}")
        assertTrue(File(attachments, "$file.jpg").readBytes().contentEquals(jpeg.readBytes()), "the original")
        assertTrue(File(attachments, "$thumb.jpg").isFile, "the thumbnail")
    }

    // A copy of a team's project syncs as nobody (ADR 0008, 19th supplement): the one signed in keeps the team; a project
    // that moved takes its sign-in along; a team's snapshot becomes a project of its own instead of being put back.
    @Test
    fun aCopyOfATeamsProjectIsItsOwnAndASnapshotIsCopiedNotRestored() {
        run(Workspace.CREATE, """{"name": "原件", "language": "zh"}""")
        output(run(SyncActions.SHARE, """{"server": "http://fake", "nickname": "组长", "device": "test"}"""))
        val id = workspace.current!!.id
        run(Workspace.CLOSE)

        // A copied folder: opened, it is a project of its own, the original keeps the team.
        val projects = File(root, ProjectFormat.PROJECTS)
        File(projects, "原件").copyRecursively(File(projects, "副本").apply { mkdirs() })
        File(projects, "副本/原件.gpkg").renameTo(File(projects, "副本/副本.gpkg"))
        output(run(Workspace.OPEN, """{"name": "副本"}"""))
        assertTrue(workspace.current!!.id != id, "a new id")
        assertEquals(false, output(run(SyncActions.STATUS)).getValue("linked").jsonPrimitive.content.toBoolean())
        output(run(Workspace.OPEN, """{"name": "原件"}"""))
        assertEquals(id, workspace.current!!.id)
        assertEquals(true, output(run(SyncActions.STATUS)).getValue("linked").jsonPrimitive.content.toBoolean())

        // A team's project is not put back in place; its snapshot opens as a new project, not linked.
        val day = output(run(Workspace.SNAPSHOTS)).getValue("days").jsonArray.first().jsonPrimitive.content
        assertEquals(Workspace.TEAM_PROJECT, (run(Workspace.RESTORE, """{"day": "$day"}""") as Outcome.Failed).code)
        val copied = output(run(Workspace.SNAPSHOT_COPY, """{"day": "$day"}"""))
        assertEquals("原件 $day", copied.getValue("name").jsonPrimitive.content)
        assertEquals(false, output(run(SyncActions.STATUS)).getValue("linked").jsonPrimitive.content.toBoolean())
        assertTrue(workspace.current!!.id != id)

        // Moved: the sign-in goes with it.
        run(Workspace.CLOSE)
        assertTrue(File(projects, "原件").renameTo(File(projects, "搬过")))
        File(projects, "搬过/原件.gpkg").renameTo(File(projects, "搬过/搬过.gpkg"))
        output(run(Workspace.OPEN, """{"name": "搬过"}"""))
        assertEquals(id, workspace.current!!.id)
        assertEquals(true, output(run(SyncActions.STATUS)).getValue("linked").jsonPrimitive.content.toBoolean())
    }
}
