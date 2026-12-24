package org.geocrew.storage

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.sync.HttpTransport
import org.geocrew.core.sync.SyncClient
import org.junit.Test
import org.junit.runner.RunWith

// Sync with a real GeoCrew server (photos there and back, fields added offline), given by the instrumentation argument geocrewServer
// (for example http://10.0.2.2:8080, the computer running the emulator, with `go run ./cmd/geocrew-server -tls=off`); skipped without it.
@RunWith(AndroidJUnit4::class)
class LiveSyncTest {
    private val server: String? = InstrumentationRegistry.getArguments().getString("geocrewServer")?.takeIf { it.isNotBlank() }
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    // A phone of its own: its projects, its accounts, its actions.
    private class Phone(context: android.content.Context, name: String) {
        val accounts = File(context.noBackupFilesDir, "sync-$name").apply { deleteRecursively() }
        val workspace = Workspace(
            Projects(
                File(context.filesDir, "GeoCrew-$name").apply { deleteRecursively() },
                File(context.noBackupFilesDir, "journals-$name").apply { deleteRecursively() },
                File(context.noBackupFilesDir, "online-$name").apply { deleteRecursively() },
            ),
        )
        val sync = SyncActions(workspace, accounts)
        private val registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            AttachmentActions(workspace, context.filesDir).actions.forEach(::register)
            sync.actions.forEach(::register)
        }

        fun run(action: String, params: String = "{}"): JsonObject {
            val done = runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }
            assertTrue(done is Outcome.Done, "$action: $done")
            // Some actions answer with nothing, as closing a project does.
            return done.output as? JsonObject ?: JsonObject(emptyMap())
        }

        // The code [action] fails with.
        fun failure(action: String, params: String = "{}", caller: Caller = Caller.USER): String {
            val done = runBlocking { registry.invoke(caller, action, Json.parseToJsonElement(params).jsonObject) }
            assertTrue(done is Outcome.Failed, "$action: $done")
            return done.code
        }
    }

    @Test
    fun aPhotoGoesToTheServerToATeammateAndIsTakenOffAgain() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-leader")
        val workspace = leader.workspace
        val accounts = leader.accounts
        fun run(action: String, params: String = "{}") = leader.run(action, params)

        run(Workspace.CREATE, """{"name": "联调照片", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "泉点", "language": "zh"}""")
        run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#e53935", "size": 9}}""")
        run(Editing.START, """{"layer": "野外点"}""")
        val jpeg = File(context.cacheDir, "live.jpg")
        // Noise: a photo of a few MB, several chunks.
        val (w, h) = 2000 to 1500
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(IntArray(w * h) { Random.nextInt() or Color.BLACK }, 0, w, 0, 0, w, h) }
        jpeg.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        assertTrue(jpeg.length() > 2 * 1024 * 1024, "${jpeg.length()} bytes")
        val photo = run(AttachmentActions.IMPORT, """{"path": "${jpeg.path}"}""")
        val file = photo.getValue("file").jsonPrimitive.content
        val attachment = buildJsonObject { for (k in listOf("file", "thumb", "type", "size", "name")) put(k, photo.getValue(k)) }
        run(
            Editing.ADD,
            buildJsonObject {
                put("layer", "野外点")
                put("geometry", Json.parseToJsonElement("""{"type": "Point", "coordinates": [114.3, 30.6]}"""))
                put("properties", buildJsonObject { put("点名", "D001") })
                put("attachments", buildJsonArray { add(attachment) })
            }.toString(),
        )
        run(Editing.SAVE, """{"layer": "野外点"}""")

        val invite = run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""").getValue("invite_code").jsonPrimitive.content
        val status = run(SyncActions.STATUS)
        assertEquals(0 to 0, status.getValue("files").jsonPrimitive.int to status.getValue("rejected").jsonPrimitive.int, status.toString())

        // The server has the photo whole, and the row that names it.
        val account = checkNotNull(SyncAccounts(accounts).of(workspace.current!!.id))
        val c = URI("$base/api/v1/workspaces/${account.workspace}/files/$file").toURL().openConnection() as HttpURLConnection
        c.setRequestProperty("Authorization", "Bearer ${account.token}")
        assertEquals(200, c.responseCode)
        assertContentEquals(jpeg.readBytes(), c.inputStream.use { it.readBytes() })
        val client = SyncClient(HttpTransport(base))
        val row = client.pull(account.workspace, account.token, 0).rows.single { it.layer == "attachments" }
        assertEquals(JsonPrimitive(file), row.fields.getValue("file").value)

        // A teammate joins: the photo is on the feature, its thumbnail here, its original when it is opened.
        val member = Phone(context, "live-member")
        member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "emulator 2", "language": "zh"}""")
        val theirs = member.workspace.current!!
        // The layers as the leader has them: in the same order, drawn the same way.
        assertEquals(workspace.current!!.layers.map { it.id }, theirs.layers.map { it.id })
        val pointId = theirs.layers.single { it.name == "野外点" }.id
        assertEquals(workspace.current!!.styles.getValue(pointId), theirs.styles.getValue(pointId))
        val theirStore = theirs.target("野外点").store
        val theirFid = theirStore.features().single().fid
        assertEquals(listOf(file), theirStore.attachments(theirFid).map { it.file })
        val thumb = photo.getValue("thumb").jsonPrimitive.content
        assertTrue(File(theirs.attachments, "$thumb.jpg").isFile, "the thumbnail came with the pull")
        assertTrue(!File(theirs.attachments, "$file.jpg").exists(), "the original waits to be opened")
        val opened = member.run(SyncActions.FILE, """{"file": "$file", "type": "image/jpeg"}""")
        assertContentEquals(jpeg.readBytes(), File(opened.getValue("path").jsonPrimitive.content).readBytes())

        // Taken off: the deletion goes from the seq the pull saw, so the server takes it, with no conflict.
        val fid = workspace.current!!.target("野外点").store.features().single().fid
        run(Editing.ATTACHMENTS, """{"layer": "野外点", "fid": $fid, "attachments": []}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        val synced = run(SyncActions.NOW)
        assertEquals(0 to 0, synced.getValue("rejected").jsonPrimitive.int to synced.getValue("open_conflicts").jsonPrimitive.int, synced.toString())
        val after = client.pull(account.workspace, account.token, 0)
        assertTrue(after.rows.single { it.layer == "attachments" }.deleted, "deleted on the server")
        assertTrue(after.conflicts.isEmpty(), after.conflicts.toString())
        // And off the teammate's feature at their next sync; a new look the leader gave the layer comes with it.
        run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#1e88e5"}}""")
        run(SyncActions.NOW)
        member.run(SyncActions.NOW)
        assertTrue(theirStore.attachments(theirFid).isEmpty())
        assertEquals("#1e88e5", theirs.styles.getValue(pointId).getValue("color").jsonPrimitive.content)
    }

    @Test
    fun fieldsAddedOfflineReachTheTeamAndTwoOfOneNameBecomeOne() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-fields-leader")
        leader.run(Workspace.CREATE, """{"name": "联调字段", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""").getValue("invite_code").jsonPrimitive.content
        val member = Phone(context, "live-fields-member")
        member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "emulator 2", "language": "zh"}""")

        // Both add 样品编号 offline, of one type, and the member 岩性 too, with a point that has values in them.
        for (phone in listOf(leader, member)) phone.run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "样品编号", "type": "string"}""")
        member.run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "岩性", "type": "string"}""")
        member.run(Editing.START, """{"layer": "野外点"}""")
        member.run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001", "样品编号": "S-1", "岩性": "花岗岩"}}""")
        member.run(Editing.SAVE, """{"layer": "野外点"}""")
        assertEquals(0, leader.run(SyncActions.NOW).getValue("structure").jsonPrimitive.int)

        // A member may not change the structure (protocol v1 4.1): 岩性 waits here, and 样品编号 becomes the leader's.
        var synced = member.run(SyncActions.NOW)
        assertEquals(1 to 0, synced.getValue("structure").jsonPrimitive.int to synced.getValue("renamed").jsonArray.size, synced.toString())
        val leaderIds = leader.workspace.current!!.fieldIds("野外点")
        assertEquals(leaderIds["样品编号"], member.workspace.current!!.fieldIds("野外点")["样品编号"], "one field")

        // Allowed to, the member sends 岩性, and what waited goes with it.
        grant(base, checkNotNull(SyncAccounts(leader.accounts).of(leader.workspace.current!!.id)), "edit_schema")
        synced = member.run(SyncActions.NOW)
        assertEquals(0 to 0, synced.getValue("structure").jsonPrimitive.int to synced.getValue("rejected").jsonPrimitive.int, synced.toString())
        val rock = member.workspace.current!!.fieldIds("野外点").getValue("岩性")

        // The leader gets 岩性, and the point with its values in both.
        leader.run(SyncActions.NOW)
        val project = leader.workspace.current!!
        assertEquals(rock, project.fieldIds("野外点")["岩性"])
        val point = project.target("野外点").store.features().single().properties
        assertEquals("S-1" to "花岗岩", point["样品编号"]?.jsonPrimitive?.content to point["岩性"]?.jsonPrimitive?.content)
    }

    @Test
    fun theLeaderRenamesAndDeletesSharedFieldsOnlineAndTheTeamFollows() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-online-leader")
        leader.run(Workspace.CREATE, """{"name": "联调在线", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "泉点", "language": "zh"}""")
        leader.run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "产状", "type": "string"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""").getValue("invite_code").jsonPrimitive.content
        val member = Phone(context, "live-online-member")
        member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "emulator 2", "language": "zh"}""")

        val describe = leader.workspace.current!!.fieldIds("野外点").getValue("描述")
        leader.run(SyncActions.FIELD_RENAME, """{"layer": "野外点", "field": "描述", "to": "备注"}""")
        leader.run(SyncActions.FIELD_DELETE, """{"layer": "野外点", "field": "产状"}""")
        leader.run(SyncActions.LAYER_DELETE, """{"layer": "泉点"}""")
        assertTrue(leader.workspace.current!!.layers.none { it.name == "泉点" })

        // The member's next sync brings the fields in as the team has them, and hides the layer the team deleted.
        member.run(SyncActions.NOW)
        val theirs = member.workspace.current!!.fieldIds("野外点")
        assertEquals(describe, theirs["备注"])
        assertTrue("描述" !in theirs && "产状" !in theirs, theirs.toString())
        val spring = member.workspace.current!!.hiddenLayers().single()
        assertTrue(member.workspace.current!!.layers.none { it.name == "泉点" })

        // Restored on the server, it is back at the member's next sync.
        call(base, checkNotNull(SyncAccounts(leader.accounts).of(leader.workspace.current!!.id)), "POST", "/layers/$spring/restore", null)
        member.run(SyncActions.NOW)
        assertTrue(member.workspace.current!!.layers.any { it.name == "泉点" })
    }

    @Test
    fun aMemberMovesToAnotherPhoneWithATransferCode() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-move-leader")
        leader.run(Workspace.CREATE, """{"name": "联调换手机", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        leader.run(Editing.START, """{"layer": "野外点"}""")
        leader.run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001"}}""")
        leader.run(Editing.SAVE, """{"layer": "野外点"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""").getValue("invite_code").jsonPrimitive.content
        val old = Phone(context, "live-move-old")
        old.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "old phone", "language": "zh"}""")

        // The code signs in as the member: not for the AI.
        assertEquals(SyncActions.USER_ONLY, old.failure(SyncActions.TRANSFER, caller = Caller.AI))
        val issued = old.run(SyncActions.TRANSFER)
        val code = issued.getValue("code").jsonPrimitive.content
        assertEquals(12, code.length)
        assertEquals(base, issued.getValue("server").jsonPrimitive.content)
        assertTrue("expires_at" in issued)

        // The new phone signs in as the same member, and the team's point comes with it.
        val moved = Phone(context, "live-move-new")
        moved.run(SyncActions.JOIN, """{"server": "$base", "transfer_code": "$code", "device": "new phone", "language": "zh"}""")
        fun member(phone: Phone) = checkNotNull(SyncAccounts(phone.accounts).of(phone.workspace.current!!.id)).member
        assertEquals(member(old), member(moved))
        assertEquals(1, moved.workspace.current!!.target("野外点").store.features().size)

        // Used once only.
        Phone(context, "live-move-third").failure(SyncActions.JOIN, """{"server": "$base", "transfer_code": "$code", "device": "third phone", "language": "zh"}""")
    }

    @Test
    fun aMemberLeavesAndTheLeaderHandsOverFirst() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-leave-leader")
        leader.run(Workspace.CREATE, """{"name": "联调离开", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""").getValue("invite_code").jsonPrimitive.content
        val member = Phone(context, "live-leave-member")
        member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "emulator 2", "language": "zh"}""")
        val account = checkNotNull(SyncAccounts(leader.accounts).of(leader.workspace.current!!.id))
        fun members() = SyncClient(HttpTransport(base)).members(account.workspace, account.token).map { it.nickname }.toSet()
        assertEquals(setOf("组长", "组员"), members())

        member.run(SyncActions.LEAVE)
        assertEquals(setOf("组长"), members())
        assertEquals("false", member.run(SyncActions.STATUS).getValue("linked").jsonPrimitive.content)
        assertEquals(SyncActions.LEADER_MUST_TRANSFER, leader.failure(SyncActions.LEAVE))
    }

    @Test
    fun layerNamesGoWithTheTeam() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-names-leader")
        leader.run(Workspace.CREATE, """{"name": "联调图层名", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "甲", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "乙", "language": "zh"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""").getValue("invite_code").jsonPrimitive.content
        val member = Phone(context, "live-names-member")
        member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "emulator 2", "language": "zh"}""")
        fun layers(phone: Phone) = phone.workspace.current!!.layers.associate { it.name to it.id }
        assertEquals(layers(leader), layers(member))

        // Two names swapped, by way of a third.
        leader.run(Workspace.LAYER_RENAME, """{"layer": "甲", "to": "临时"}""")
        leader.run(Workspace.LAYER_RENAME, """{"layer": "乙", "to": "甲"}""")
        leader.run(Workspace.LAYER_RENAME, """{"layer": "临时", "to": "乙"}""")
        leader.run(SyncActions.NOW)
        member.run(SyncActions.NOW)
        assertEquals(layers(leader), layers(member))

        // A name a layer of the member's own has: made one the phone can have, and it stays so.
        member.run(Workspace.LAYER_CREATE, """{"name": "丙", "language": "zh"}""")
        leader.run(Workspace.LAYER_RENAME, """{"layer": "甲", "to": "丙"}""")
        leader.run(SyncActions.NOW)
        member.run(SyncActions.NOW)
        val renamed = layers(leader).getValue("丙")
        assertEquals(renamed, layers(member)["丙 2"])
        member.run(SyncActions.NOW)
        assertEquals(renamed, layers(member)["丙 2"])

        // A layer made after sharing and styled before it went is made there all the same.
        leader.run(Workspace.LAYER_CREATE, """{"name": "丁", "language": "zh"}""")
        leader.run(Workspace.LAYER_STYLE, """{"layer": "丁", "style": {"color": "#e53935"}}""")
        leader.run(SyncActions.NOW)
        member.run(SyncActions.NOW)
        assertEquals(layers(leader)["丁"], layers(member)["丁"])

        // A name a layer the team deleted has: hidden here, its table is still in the file.
        leader.run(SyncActions.LAYER_DELETE, """{"layer": "乙"}""")
        member.run(SyncActions.NOW)
        leader.run(Workspace.LAYER_RENAME, """{"layer": "丁", "to": "乙"}""")
        leader.run(SyncActions.NOW)
        member.run(SyncActions.NOW)
        assertEquals(layers(leader)["乙"], layers(member)["乙 2"])
    }

    @Test
    fun theLeaderHelpsAMemberWhoLostTheirPhoneAndRemovesAnother() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-members-leader")
        leader.run(Workspace.CREATE, """{"name": "联调成员", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""").getValue("invite_code").jsonPrimitive.content
        val lost = Phone(context, "live-members-lost")
        lost.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "丢手机的", "device": "lost phone", "language": "zh"}""")
        val other = Phone(context, "live-members-other")
        other.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "要移出的", "device": "other phone", "language": "zh"}""")
        fun ids(phone: Phone) = phone.run(SyncActions.MEMBERS).getValue("members").jsonArray.map { it.jsonObject }
            .associate { it.getValue("nickname").jsonPrimitive.content to it.getValue("id").jsonPrimitive.content }
        val members = ids(leader)

        // The leader issues the code for the member whose phone is gone; the new phone is that member.
        val code = leader.run(SyncActions.TRANSFER, """{"member": "${members.getValue("丢手机的")}"}""").getValue("code").jsonPrimitive.content
        val found = Phone(context, "live-members-new")
        found.run(SyncActions.JOIN, """{"server": "$base", "transfer_code": "$code", "device": "new phone", "language": "zh"}""")
        assertEquals(members.getValue("丢手机的"), checkNotNull(SyncAccounts(found.accounts).of(found.workspace.current!!.id)).member)
        // Not for the AI, and none but the member and the leader may (protocol v1 5.3).
        assertEquals(SyncActions.USER_ONLY, leader.failure(SyncActions.TRANSFER, """{"member": "${members.getValue("丢手机的")}"}""", Caller.AI))
        assertEquals("forbidden", other.failure(SyncActions.TRANSFER, """{"member": "${members.getValue("丢手机的")}"}"""))

        // Only one who manages members takes one out, and one's own member leaves instead.
        assertEquals("forbidden", other.failure(SyncActions.REMOVE_MEMBER, """{"member": "${members.getValue("丢手机的")}"}"""))
        assertEquals(SyncActions.BAD_REQUEST, leader.failure(SyncActions.REMOVE_MEMBER, """{"member": "${members.getValue("组长")}"}"""))
        leader.run(SyncActions.REMOVE_MEMBER, """{"member": "${members.getValue("要移出的")}"}""")
        assertEquals(setOf("组长", "丢手机的"), ids(leader).keys)
        assertTrue(other.failure(SyncActions.NOW) in setOf("unauthorized", "not_found"))
    }

    @Test
    fun theLeaderSetsTheWorkspaceTypeAndMembersFollow() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-storage-leader")
        leader.run(Workspace.CREATE, """{"name": "联调在线", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator", "type": "secret"}""")
            .getValue("invite_code").jsonPrimitive.content
        fun type(phone: Phone) = phone.run(SyncActions.STATUS).getValue("type").jsonPrimitive.content
        assertEquals("secret", type(leader))

        // Looked at before joining: the name, and that members keep nothing and export nothing.
        val member = Phone(context, "live-storage-member")
        val seen = member.run(SyncActions.INVITE_PREVIEW, """{"server": "$base", "invite_code": "$invite"}""")
        assertEquals("联调在线", seen.getValue("name").jsonPrimitive.content)
        assertEquals("none", seen.getValue("keep_rows").jsonPrimitive.content)
        assertEquals("false", seen.getValue("export_data").jsonPrimitive.content)
        assertEquals("bad_invite", member.failure(SyncActions.INVITE_PREVIEW, """{"server": "$base", "invite_code": "NOPE2345"}"""))
        member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "emulator 2", "language": "zh"}""")
        assertEquals("secret", type(member))
        assertTrue(member.workspace.isOnline(checkNotNull(member.workspace.current).name))

        // Only the leader changes it; members see the change at their next sync.
        assertEquals("forbidden", member.failure(SyncActions.WORKSPACE_TYPE, """{"type": "shared"}"""))
        assertEquals("collab", leader.run(SyncActions.WORKSPACE_TYPE, """{"type": "collab"}""").getValue("type").jsonPrimitive.content)
        assertEquals("collab", type(leader))
        // Collaborative still keeps the project in the app's files (team-kept rows); shared takes it out.
        assertFalse("moved" in member.run(SyncActions.NOW))
        assertEquals("collab", type(member))
        leader.run(SyncActions.WORKSPACE_TYPE, """{"type": "shared"}""")
        assertEquals("local", member.run(SyncActions.NOW).getValue("moved").jsonPrimitive.content)
        assertEquals("shared", type(member))

        // The keep lease is the leader's to set.
        assertEquals("forbidden", member.failure(SyncActions.KEEP_LEASE, """{"days": 7}"""))
        assertEquals(14, leader.run(SyncActions.KEEP_LEASE, """{"days": 14}""").getValue("keep_lease_days").jsonPrimitive.content.toInt())
        member.run(SyncActions.NOW)
        assertEquals(14, member.run(SyncActions.STATUS).getValue("keep_lease_days").jsonPrimitive.content.toInt())
    }

    @Test
    fun aMemberHearsOfTheTeamsChangesOverTheRealtimeChannel() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-realtime-leader")
        leader.run(Workspace.CREATE, """{"name": "联调实时", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""").getValue("invite_code").jsonPrimitive.content
        val member = Phone(context, "live-realtime-member")
        member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "emulator 2", "language": "zh"}""")
        val heard = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        runBlocking {
            val following = launch(kotlinx.coroutines.Dispatchers.IO) {
                member.sync.follow(checkNotNull(member.workspace.current).id) { heard.send(it.getValue("type").jsonPrimitive.content) }
            }
            kotlinx.coroutines.withTimeout(20_000) {
                while (heard.receive() != "hello") {}
                leader.run(Editing.START, """{"layer": "野外点"}""")
                leader.run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001"}}""")
                leader.run(Editing.SAVE, """{"layer": "野外点"}""")
                leader.run(SyncActions.NOW)
                while (heard.receive() != "changes") {}
            }
            following.cancel()
            following.join()
        }
        assertEquals(1, member.run(SyncActions.NOW).getValue("pulled").jsonPrimitive.content.toInt())
    }

    @Test
    fun aSharedPositionReachesTheLeaderWithTheMembersName() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-position-leader")
        leader.run(Workspace.CREATE, """{"name": "联调位置", "language": "zh"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""").getValue("invite_code").jsonPrimitive.content
        val member = Phone(context, "live-position-member")
        member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "王五", "device": "emulator 2", "language": "zh"}""")
        leader.run(SyncActions.NOW) // the leader's phone learns the member's nickname
        val heard = kotlinx.coroutines.channels.Channel<JsonObject>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val outgoing = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val memberHeard = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        runBlocking {
            val listening = launch(kotlinx.coroutines.Dispatchers.IO) {
                leader.sync.follow(checkNotNull(leader.workspace.current).id) { heard.send(it) }
            }
            val sharing = launch(kotlinx.coroutines.Dispatchers.IO) {
                member.sync.follow(checkNotNull(member.workspace.current).id, outgoing) { memberHeard.send(it.getValue("type").jsonPrimitive.content) }
            }
            kotlinx.coroutines.withTimeout(20_000) {
                while (heard.receive().getValue("type").jsonPrimitive.content != "hello") {}
                while (memberHeard.receive() != "hello") {}
                outgoing.send("""{"type": "position", "lon": 114.31, "lat": 30.52, "accuracy": 5, "at": "${java.time.Instant.now()}", "client_now": "${java.time.Instant.now()}"}""")
                var position: JsonObject
                do position = heard.receive() while (position.getValue("type").jsonPrimitive.content != "position")
                assertEquals("王五", position.getValue("nickname").jsonPrimitive.content)
                assertEquals(114.31, position.getValue("lon").jsonPrimitive.content.toDouble())
                outgoing.send("""{"type": "position_stop"}""")
                do position = heard.receive() while (position.getValue("type").jsonPrimitive.content != "position_stop")
            }
            listening.cancel()
            sharing.cancel()
        }
    }

    @Test
    fun aMemberOfACollaborativeTeamKeepsOnlyTheirOwnRowsAfterLeaving() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-collab-leader")
        leader.run(Workspace.CREATE, """{"name": "联调协作", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        leader.run(Editing.START, """{"layer": "野外点"}""")
        leader.run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001"}}""")
        leader.run(Editing.SAVE, """{"layer": "野外点"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator", "type": "collab"}""")
            .getValue("invite_code").jsonPrimitive.content
        val member = Phone(context, "live-collab-member")
        val seen = member.run(SyncActions.INVITE_PREVIEW, """{"server": "$base", "invite_code": "$invite"}""")
        assertEquals("team", seen.getValue("keep_rows").jsonPrimitive.content)
        val name = member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "emulator 2", "language": "zh"}""")
            .getValue("project").jsonPrimitive.content
        assertTrue(member.workspace.isOnline(name), "kept in the app's files while in the team")
        member.run(Editing.START, """{"layer": "野外点"}""")
        member.run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.4, 30.6]}, "properties": {"点名": "M001"}}""")
        member.run(Editing.SAVE, """{"layer": "野外点"}""")
        member.run(SyncActions.NOW)
        fun names() = checkNotNull(member.workspace.current).target("野外点").store.features().map { it.properties.getValue("点名").jsonPrimitive.content }.toSet()
        assertEquals(setOf("D001", "M001"), names())

        // Closed and opened while in the team: the team's rows stay, offline too.
        member.run(Workspace.CLOSE)
        member.run(Workspace.OPEN, """{"name": "$name"}""")
        assertEquals(setOf("D001", "M001"), names())

        // Left: what this member made stays, as the phone's own project.
        member.run(SyncActions.LEAVE)
        assertFalse(member.workspace.isOnline(name))
        assertEquals(setOf("M001"), names())
        assertEquals(false, member.run(SyncActions.STATUS).getValue("linked").jsonPrimitive.content.toBoolean())
    }

    @Test
    fun aMemberOfAnOnlineTeamKeepsTheTeamsRowsOnlyWhileTheProjectIsOpen() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-online-leader")
        leader.run(Workspace.CREATE, """{"name": "联调在线工程", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        leader.run(Editing.START, """{"layer": "野外点"}""")
        leader.run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001"}}""")
        leader.run(Editing.SAVE, """{"layer": "野外点"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator", "type": "secret"}""")
            .getValue("invite_code").jsonPrimitive.content
        val member = Phone(context, "live-online-member")
        val name = member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "emulator 2", "language": "zh"}""")
            .getValue("project").jsonPrimitive.content
        val project = checkNotNull(member.workspace.current)
        assertTrue(project.folder.path.contains("online-live-online-member"), "an online project, in the app's own files")
        assertEquals(1, project.target("野外点").store.features().size)

        // The member adds a point offline-like, and closes before sending it.
        member.run(Editing.START, """{"layer": "野外点"}""")
        member.run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.4, 30.6]}, "properties": {"点名": "M001"}}""")
        member.run(Editing.SAVE, """{"layer": "野外点"}""")
        member.run(Workspace.CLOSE)
        assertTrue(project.folder.walkTopDown().filter { it.isFile }.all { Sealing.sealed(it) })

        // Opened again: only its own point, until a sync sends it and brings the team's in.
        member.run(Workspace.OPEN, """{"name": "$name"}""")
        fun names() = checkNotNull(member.workspace.current).target("野外点").store.features().map { it.properties.getValue("点名").jsonPrimitive.content }.toSet()
        assertEquals(setOf("M001"), names())
        member.run(SyncActions.NOW)
        assertEquals(setOf("D001", "M001"), names())
        leader.run(SyncActions.NOW)
        assertEquals(2, checkNotNull(leader.workspace.current).target("野外点").store.features().size)
        // The leader keeps the team's project on the phone.
        assertFalse(checkNotNull(leader.workspace.current).folder.path.startsWith(context.noBackupFilesDir.path))
    }

    @Test
    fun membersProjectsMoveWhereTheTeamSaysAndTheLeaderKeepsTheTeams() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-move2-leader")
        leader.run(Workspace.CREATE, """{"name": "联调切换", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""").getValue("invite_code").jsonPrimitive.content
        val member = Phone(context, "live-move2-member")
        member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "emulator 2", "language": "zh"}""")
        // A day's snapshot, as the first opening of a day makes.
        checkNotNull(member.workspace.current).snapshot()
        fun online(phone: Phone) = phone.workspace.isOnline(checkNotNull(phone.workspace.current).name)
        assertFalse(online(member))

        // Online now: the member's project moves into the app's own files at its next sync, the leader's stays.
        leader.run(SyncActions.WORKSPACE_TYPE, """{"type": "secret"}""")
        assertEquals("online", member.run(SyncActions.NOW).getValue("moved").jsonPrimitive.content)
        assertTrue(online(member))
        // A snapshot made while it was kept on the phone did not come along: it is a whole copy of the team's rows.
        assertFalse(File(checkNotNull(member.workspace.current).folder, "快照").exists())
        assertFalse("moved" in leader.run(SyncActions.NOW))
        assertFalse(online(leader))

        // The lead handed over: the new leader keeps the team's project, the old one works online.
        val members = leader.run(SyncActions.MEMBERS).getValue("members").jsonArray.map { it.jsonObject }
        val next = members.single { it["me"] == null }.getValue("id").jsonPrimitive.content
        leader.run(SyncActions.HAND_OVER, """{"member": "$next"}""")
        assertEquals("local", member.run(SyncActions.NOW).getValue("moved").jsonPrimitive.content)
        assertFalse(online(member))
        assertEquals("online", leader.run(SyncActions.NOW).getValue("moved").jsonPrimitive.content)
        assertTrue(online(leader))

        // Back to keeping it: the old leader's comes out again.
        member.run(SyncActions.WORKSPACE_TYPE, """{"type": "shared"}""")
        assertEquals("local", leader.run(SyncActions.NOW).getValue("moved").jsonPrimitive.content)
        assertFalse(online(leader))
    }

    @Test
    fun anOnlineProjectGoesWhenTheTeamLetsThePhoneGo() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-gone-leader")
        leader.run(Workspace.CREATE, """{"name": "联调删除", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator", "type": "secret"}""")
            .getValue("invite_code").jsonPrimitive.content
        fun join(name: String): Phone = Phone(context, "live-gone-$name").also {
            it.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "$name", "device": "$name", "language": "zh"}""")
        }
        val leaving = join("走的")
        val removed = join("移出的")
        val staying = join("留下的")
        fun gone(phone: Phone, folder: File) {
            assertEquals(null, phone.workspace.current)
            assertFalse(folder.exists(), "nothing of the team's stays on the phone")
            assertEquals("false", phone.run(Workspace.LIST).getValue("projects").jsonArray.isNotEmpty().toString())
        }

        // Leaving: the online project goes with it.
        val left = checkNotNull(leaving.workspace.current).folder
        leaving.run(SyncActions.LEAVE)
        gone(leaving, left)

        // Taken out: the next sync says so, and the project goes.
        val members = leader.run(SyncActions.MEMBERS).getValue("members").jsonArray.map { it.jsonObject }
        leader.run(SyncActions.REMOVE_MEMBER, """{"member": "${members.single { it.getValue("nickname").jsonPrimitive.content == "移出的" }.getValue("id").jsonPrimitive.content}"}""")
        val out = checkNotNull(removed.workspace.current).folder
        assertEquals(SyncActions.REMOVED, removed.failure(SyncActions.NOW))
        gone(removed, out)

        // The team dissolved: the same.
        val ended = checkNotNull(staying.workspace.current).folder
        leader.run(SyncActions.DISSOLVE)
        assertEquals(SyncActions.DISSOLVED, staying.failure(SyncActions.NOW))
        gone(staying, ended)
    }

    @Test
    fun theLeaderHandsOverAndThenLeaves() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-lead-leader")
        leader.run(Workspace.CREATE, """{"name": "联调转让", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""").getValue("invite_code").jsonPrimitive.content
        val member = Phone(context, "live-lead-member")
        member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "emulator 2", "language": "zh"}""")
        fun status(phone: Phone, key: String) = phone.run(SyncActions.STATUS).getValue(key).jsonPrimitive.content

        val listed = leader.run(SyncActions.MEMBERS).getValue("members").jsonArray.map { it.jsonObject }
        fun flag(o: JsonObject, key: String) = o[key]?.jsonPrimitive?.content == "true"
        assertEquals(setOf("组长", "组员"), listed.map { it.getValue("nickname").jsonPrimitive.content }.toSet())
        val me = listed.single { flag(it, "me") }
        assertTrue(flag(me, "leader"))
        val next = listed.single { !flag(it, "me") }.getValue("id").jsonPrimitive.content

        // Only to another member, and only by the leader.
        assertEquals(SyncActions.BAD_REQUEST, leader.failure(SyncActions.HAND_OVER, """{"member": "${me.getValue("id").jsonPrimitive.content}"}"""))
        assertEquals("forbidden", member.failure(SyncActions.HAND_OVER, """{"member": "${me.getValue("id").jsonPrimitive.content}"}"""))

        assertEquals(next, leader.run(SyncActions.HAND_OVER, """{"member": "$next"}""").getValue("leader").jsonPrimitive.content)
        assertEquals("false", status(leader, "leader"))
        member.run(SyncActions.NOW)
        assertEquals("true", status(member, "leader"))

        // The old leader leaves now; the new one hands over first.
        leader.run(SyncActions.LEAVE)
        assertEquals(SyncActions.LEADER_MUST_TRANSFER, member.failure(SyncActions.LEAVE))
    }

    @Test
    fun aLeaderNotKnownHereYetIsToldToHandOver() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-known-leader")
        leader.run(Workspace.CREATE, """{"name": "联调组长", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""")
        // As a phone shared before it kept who leads.
        val project = leader.workspace.current!!.id
        val accounts = SyncAccounts(leader.accounts)
        accounts.putTeam(project, Team("someone else", archived = false))
        assertEquals("false", leader.run(SyncActions.STATUS).getValue("leader").jsonPrimitive.content)

        assertEquals(SyncActions.LEADER_MUST_TRANSFER, leader.failure(SyncActions.LEAVE))
        assertEquals("true", leader.run(SyncActions.STATUS).getValue("leader").jsonPrimitive.content)
    }

    @Test
    fun theLeaderDissolvesTheTeamAndMembersKeepTheirProjects() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-end-leader")
        leader.run(Workspace.CREATE, """{"name": "联调解散", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""").getValue("invite_code").jsonPrimitive.content
        val member = Phone(context, "live-end-member")
        member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "emulator 2", "language": "zh"}""")
        fun status(phone: Phone, key: String) = phone.run(SyncActions.STATUS).getValue(key).jsonPrimitive.content
        assertEquals("true", status(leader, "leader"))
        assertEquals("false", status(member, "leader"))
        val account = checkNotNull(SyncAccounts(member.accounts).of(member.workspace.current!!.id))

        leader.run(SyncActions.DISSOLVE)
        assertEquals("false", status(leader, "linked"))
        assertTrue(SyncClient(HttpTransport(base)).workspace(account.workspace, account.token).archived)

        // The member's edit stays on the phone, not sent to be refused.
        member.run(Editing.START, """{"layer": "野外点"}""")
        member.run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {}}""")
        member.run(Editing.SAVE, """{"layer": "野外点"}""")
        val synced = member.run(SyncActions.NOW)
        assertEquals("true", synced.getValue("archived").jsonPrimitive.content)
        assertEquals("0", synced.getValue("rejected").jsonPrimitive.content)
        assertEquals("true", status(member, "archived"))
        assertEquals("0", status(member, "rejected"))
        assertEquals(1, member.workspace.current!!.target("野外点").store.features().size)

        // Members still leave.
        member.run(SyncActions.LEAVE)
        assertEquals("false", status(member, "linked"))
    }

    @Test
    fun aDissolvedTeamIsOpenedAgainAndAPhoneComesBack() {
        val base = server ?: return
        NativeData.setup(context)
        val leader = Phone(context, "live-back-leader")
        leader.run(Workspace.CREATE, """{"name": "联调重开", "language": "zh"}""")
        leader.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val invite = leader.run(SyncActions.SHARE, """{"server": "$base", "nickname": "组长", "device": "emulator"}""").getValue("invite_code").jsonPrimitive.content
        val member = Phone(context, "live-back-member")
        member.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "组员", "device": "emulator 2", "language": "zh"}""")
        fun status(phone: Phone, key: String) = phone.run(SyncActions.STATUS).getValue(key).jsonPrimitive.content
        val account = checkNotNull(SyncAccounts(member.accounts).of(member.workspace.current!!.id))
        leader.run(SyncActions.DISSOLVE)
        member.run(Editing.START, """{"layer": "野外点"}""")
        member.run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {}}""")
        member.run(Editing.SAVE, """{"layer": "野外点"}""")
        assertEquals("true", member.run(SyncActions.NOW).getValue("archived").jsonPrimitive.content)

        // The leader goes on with the project, which is on the phone alone, and then opens the team again: what either
        // did meanwhile reaches the other, and nothing goes twice.
        assertEquals("dissolved", status(leader, "left"))
        leader.run(Editing.START, """{"layer": "野外点"}""")
        leader.run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.4, 30.6]}, "properties": {"点名": "解散后"}}""")
        leader.run(Editing.SAVE, """{"layer": "野外点"}""")
        assertEquals(Workspace.LEFT_TEAM, leader.failure(Workspace.FIELD_DELETE, """{"layer": "野外点", "field": "点名"}"""))
        val points = checkNotNull(leader.workspace.current).target("野外点").store.features().size
        assertEquals("true", leader.run(SyncActions.BACK).getValue("reopened").jsonPrimitive.content)
        assertEquals("true", status(leader, "linked"))
        assertEquals("1", leader.run(SyncActions.NOW).getValue("sent").jsonPrimitive.content)
        member.run(SyncActions.NOW)
        leader.run(SyncActions.NOW)
        for (phone in listOf(leader, member)) assertEquals(points + 1, checkNotNull(phone.workspace.current).target("野外点").store.features().size)

        // Only this phone let go: back as it was, until the leader takes this member out meanwhile.
        member.run(SyncActions.LEAVE, """{"here_only": true}""")
        assertEquals("here", status(member, "left"))
        assertEquals("false", member.run(SyncActions.BACK).getValue("reopened").jsonPrimitive.content)
        assertEquals("true", status(member, "linked"))
        member.run(SyncActions.LEAVE, """{"here_only": true}""")
        leader.run(SyncActions.REMOVE_MEMBER, """{"member": "${account.member}"}""")
        assertEquals("unauthorized", member.failure(SyncActions.BACK))
        // Given up, it is the phone's own again, its fields free.
        member.run(SyncActions.FORGET)
        assertFalse("left" in member.run(SyncActions.STATUS))
        member.run(Workspace.FIELD_DELETE, """{"layer": "野外点", "field": "点名"}""")
    }

    // The leader of [account]'s workspace lets every member [permission] (protocol v1 4.1, 5.x: PATCH /roles/member).
    private fun grant(base: String, account: SyncAccount, permission: String) {
        val role = Json.parseToJsonElement(call(base, account, "GET", "/roles", null)).jsonArray.map { it.jsonObject }
            .single { it.getValue("id").jsonPrimitive.content == "member" }
        val permissions = buildJsonObject {
            role.getValue("permissions").jsonObject.forEach { (k, v) -> put(k, v) }
            put(permission, true)
        }
        call(base, account, "PATCH", "/roles/member", buildJsonObject { put("permissions", permissions); put("base_version", role.getValue("version")) }.toString())
    }

    // A call to [account]'s workspace as its member, which must answer 200; what it answered.
    private fun call(base: String, account: SyncAccount, method: String, path: String, body: String?): String {
        val c = URI("$base/api/v1/workspaces/${account.workspace}$path").toURL().openConnection() as HttpURLConnection
        c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer ${account.token}")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        assertEquals(200, c.responseCode, "$method $path")
        return c.inputStream.use { it.readBytes().decodeToString() }
    }
}
