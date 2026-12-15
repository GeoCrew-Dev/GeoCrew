package org.geocrew.core.sync

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// The protocol v1 calls a phone makes (protocol-v1.md 3.3, 3.4, 5.6, 8.1-8.3): what is sent, and what the answers become.
class ClientTest {
    private class Fake(private val replies: List<Reply>) : Transport {
        val sent = mutableListOf<Triple<String, String, String?>>()
        val tokens = mutableListOf<String?>()

        override fun send(method: String, path: String, token: String?, body: String?): Reply {
            sent += Triple(method, path, body)
            tokens += token
            return replies[sent.size - 1]
        }
    }

    @Test
    fun infoAndJoining() {
        val fake = Fake(
            listOf(
                Reply(200, """{"protocol": 1, "server": "geocrew-server", "version": "0.3.0", "capabilities": ["sync", "create"], "limits": {"max_push_batch": 500, "max_pull_batch": 1000, "max_file_size": 1073741824}}"""),
                Reply(200, """{"workspace": {"id": "w1", "name": "秋季填图", "leader": "m1", "created_at": "2026-11-28T00:00:00Z", "access_version": 1}, "member": {"id": "m2", "nickname": "李四", "roles": [], "joined_at": "2026-11-28T00:00:00Z"}, "token": "t2"}"""),
                Reply(404, """{"error": "bad_invite", "message": "invalid invite code"}"""),
            ),
        )
        val client = SyncClient(fake)
        val info = client.info()
        assertEquals(1, info.protocol)
        assertEquals(setOf("sync", "create"), info.capabilities)
        assertEquals(500, info.maxPushBatch)

        val joined = client.join("k7qx2mpa", "李四", "Mate 60")
        assertEquals(Joined("w1", "秋季填图", "m2", "m1", null, "t2"), joined)
        val body = Json.parseToJsonElement(fake.sent[1].third!!).jsonObject
        assertEquals("k7qx2mpa", body.getValue("invite_code").jsonPrimitive.content)
        assertEquals("POST" to "/api/v1/join", fake.sent[1].first to fake.sent[1].second)

        val refused = assertFailsWith<ServerError> { client.join("wrong", "x", "y") }
        assertEquals(404 to "bad_invite", refused.status to refused.code)
    }

    @Test
    fun fieldsAddedAndWhatARefusalBrings() {
        val layer = """{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 3, "seq": 9,
            "fields": [{"id": "f1", "name": "点名", "type": "string"}, {"id": "f2", "name": "岩性", "type": "string"}]}"""
        val fake = Fake(
            listOf(
                Reply(200, layer),
                Reply(409, """{"error": "name_taken", "message": "", "field": {"id": "f2", "name": "岩性", "type": "string", "options": ["花岗岩"]}}"""),
                Reply(409, """{"error": "stale", "message": "", "layer": $layer}"""),
            ),
        )
        val client = SyncClient(fake)
        val made = client.addFields("w1", "t1", "L1", 1, listOf(FieldDef("f2", "岩性", "string")))
        assertEquals(3L to listOf("f1", "f2"), made.schemaVersion to made.fields.map { it.id })
        val sent = Json.parseToJsonElement(fake.sent[0].third!!).jsonObject
        assertEquals("POST" to "/api/v1/workspaces/w1/layers/L1/schema", fake.sent[0].first to fake.sent[0].second)
        assertEquals(1L, sent.getValue("base_version").jsonPrimitive.content.toLong())
        assertEquals("add_field", sent.getValue("ops").jsonArray.single().jsonObject.getValue("op").jsonPrimitive.content)
        val taken = assertFailsWith<ServerError> { client.addFields("w1", "t1", "L1", 3, listOf(FieldDef("f9", "岩性", "integer"))) }
        assertEquals(FieldDef("f2", "岩性", "string", Json.parseToJsonElement("""["花岗岩"]""").jsonArray), client.fieldIn(taken))
        val stale = assertFailsWith<ServerError> { client.addFields("w1", "t1", "L1", 3, emptyList()) }
        assertEquals(3L, client.layerIn(stale)!!.schemaVersion)
        assertEquals(null, client.layerIn(taken))
    }

    @Test
    fun fieldsRenamedAndDeletedOnlineAndALayerDeleted() {
        val layer = """{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 4, "seq": 10,
            "fields": [{"id": "f1", "name": "点名", "type": "string"}]}"""
        val fake = Fake(listOf(Reply(200, layer), Reply(200, layer), Reply(200, """{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490",
            "schema_version": 4, "seq": 11, "fields": [], "deleted": {"value": true, "by": "m1", "at": "2026-11-28T10:00:00Z", "seq": 11}}""")))
        val client = SyncClient(fake)
        assertEquals(4L, client.renameField("w1", "t1", "L1", 3, "f2", "岩石").schemaVersion)
        assertEquals(4L, client.deleteField("w1", "t1", "L1", 3, "f2").schemaVersion)
        assertTrue(client.deleteLayer("w1", "t1", "L1").deleted)
        val (rename, delete) = fake.sent.take(2).map { Json.parseToJsonElement(it.third!!).jsonObject }
        assertEquals(3L, rename.getValue("base_version").jsonPrimitive.content.toLong())
        assertEquals(
            listOf("rename_field" to "岩石", "delete_field" to null),
            listOf(rename, delete).map { o -> o.getValue("ops").jsonArray.single().jsonObject.let { it.getValue("op").jsonPrimitive.content to it["name"]?.jsonPrimitive?.content } },
        )
        assertEquals("f2", delete.getValue("ops").jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content)
        assertEquals("DELETE" to "/api/v1/workspaces/w1/layers/L1", fake.sent[2].first to fake.sent[2].second)
    }

    @Test
    fun theLeaderArchivesTheWorkspaceAndMembersSeeIt() {
        val fake = Fake(
            listOf(
                Reply(200, """{"id": "w1", "name": "野外组", "leader": "m1", "archived_at": "2026-11-28T10:00:00Z", "access_version": 3}"""),
                Reply(200, """{"id": "w1", "name": "野外组", "leader": "m1", "invite_code": "K7QX2MPA", "access_version": 3}"""),
            ),
        )
        val client = SyncClient(fake)
        client.archive("w1", "t1", true)
        assertEquals("PATCH" to "/api/v1/workspaces/w1", fake.sent[0].first to fake.sent[0].second)
        assertEquals("""{"archived":true}""", fake.sent[0].third)
        assertEquals(WorkspaceInfo("野外组", "m1", false, "K7QX2MPA", 3, 3), client.workspace("w1", "t1"))
    }

    @Test
    fun anOwnTeamSaysMembersDoNotWriteToEachOther() {
        val fake = Fake(listOf(Reply(200, """{"id": "w1", "name": "各自组", "leader": "m1", "access_version": 1, "member_dms": false}""")))
        assertEquals(false, SyncClient(fake).workspace("w1", "t1").memberDms)
    }

    @Test
    fun theTypeTheLeaseAndTheInviteAreSetAndLookedAt() {
        val fake = Fake(
            listOf(
                Reply(201, """{"workspace": {"id": "w1", "name": "保密组", "leader": "m1", "access_version": 1, "keep_lease_days": 3}, "member": {"id": "m1"}, "token": "t1"}"""),
                Reply(200, """{"id": "w1", "name": "保密组", "leader": "m1", "keep_lease_days": 14, "access_version": 2}"""),
                Reply(200, """{"name": "保密组", "view_rows": "all", "keep_rows": "none", "export_data": false}"""),
                Reply(404, """{"error": "bad_invite", "message": "invalid invite code"}"""),
                Reply(200, """{"access_version": 5, "leader": false, "permissions": {"keep_rows": "team", "export_data": true}, "layers": {"L1": {"view_rows": "own", "keep_rows": "own"}}}"""),
                Reply(200, """[{"id": "r1", "name": "副组长", "position": 9, "permissions": {}, "version": 1}, {"id": "member", "name": "组员", "position": 0, "permissions": {"edit_rows": "all", "keep_rows": "team", "send_messages": true}, "version": 4}]"""),
                Reply(200, """{"id": "member", "name": "组员", "position": 0, "permissions": {"edit_rows": "own", "keep_rows": "own"}, "version": 5}"""),
            ),
        )
        val client = SyncClient(fake)
        client.create("保密组", "张三", "S24", WorkspaceTypes.SECRET)
        assertEquals("""{"name":"保密组","nickname":"张三","device":"S24","type":"secret"}""", fake.sent[0].third)
        assertEquals(14, client.setKeepLease("w1", "t1", 14).keepLeaseDays)
        assertEquals("""{"keep_lease_days":14}""", fake.sent[1].third)
        assertEquals(InvitePreview("保密组", Level.ALL, Level.NONE, false), client.invite(" K7QX2MPA "))
        assertEquals("GET" to "/api/v1/invites/K7QX2MPA", fake.sent[2].first to fake.sent[2].second)
        assertEquals(null, fake.tokens[2])
        assertEquals("bad_invite", assertFailsWith<ServerError> { client.invite("NOPE2345") }.code)
        val access = client.access("w1", "t1")
        assertEquals(5, access.version)
        assertEquals(Level.OWN, access.level(Workspace.KEEP_ROWS, "L1"))
        assertEquals(Level.TEAM, access.level(Workspace.KEEP_ROWS, "a layer not listed"))
        assertEquals(Level.OWN, access.leastKept)
        val base = client.baseRole("w1", "t1")
        assertEquals(4, base.version)
        assertEquals(WorkspaceTypes.COLLAB, WorkspaceTypes.of(base.permissions + mapOf("view_rows" to Level.ALL, "delete_rows" to Level.ALL, "export_data" to Level.ALL, "create_view_links" to Level.ALL, "create_ai_links" to Level.ALL)))
        assertEquals(null, WorkspaceTypes.of(base.permissions), "a base role short of the preset is custom")
        client.setBaseRole("w1", "t1", WorkspaceTypes.applied(base.permissions, WorkspaceTypes.OWN), base.version)
        assertEquals("PATCH" to "/api/v1/workspaces/w1/roles/member", fake.sent[6].first to fake.sent[6].second)
        val sent = Json.parseToJsonElement(fake.sent[6].third!!).jsonObject
        assertEquals("4", sent.getValue("base_version").toString())
        assertEquals(WorkspaceTypes.OWN, WorkspaceTypes.of(sent.getValue("permissions").jsonObject.mapValues { Level.of(it.value) }))
        assertEquals("true", sent.getValue("permissions").jsonObject.getValue("send_messages").toString(), "the others stay")
    }

    @Test
    fun aBaseRoleThatSaysNothingIsShared() {
        val shared = WorkspaceTypes.PRESETS.getValue(WorkspaceTypes.SHARED) - setOf("view_rows", "keep_rows")
        assertEquals(WorkspaceTypes.SHARED, WorkspaceTypes.of(shared))
        assertEquals(WorkspaceTypes.SECRET, WorkspaceTypes.of(WorkspaceTypes.PRESETS.getValue(WorkspaceTypes.SECRET) - "export_data"), "absent export is off")
    }

    @Test
    fun theLeaderHandsOver() {
        val fake = Fake(
            listOf(
                Reply(200, """{"id": "w1", "name": "野外组", "leader": "m2", "access_version": 4}"""),
                Reply(403, """{"error": "forbidden", "message": "only the leader can hand over"}"""),
            ),
        )
        val client = SyncClient(fake)
        assertEquals("m2", client.handOver("w1", "t1", "m2").leader)
        assertEquals("POST" to "/api/v1/workspaces/w1/leader", fake.sent[0].first to fake.sent[0].second)
        assertEquals("""{"member":"m2"}""", fake.sent[0].third)
        assertEquals("forbidden", assertFailsWith<ServerError> { client.handOver("w1", "t1", "m2") }.code)
    }

    @Test
    fun aTransferCodeIsIssuedForTheMember() {
        val fake = Fake(listOf(Reply(201, """{"code": "K7QX2MPAB3CD", "expires_at": "2026-11-28T10:10:00Z"}""")))
        val issued = SyncClient(fake).transferCode("w1", "t2", "m2")
        assertEquals("POST" to "/api/v1/workspaces/w1/members/m2/transfer-code", fake.sent[0].first to fake.sent[0].second)
        assertEquals(TransferCode("K7QX2MPAB3CD", java.time.Instant.parse("2026-11-28T10:10:00Z")), issued)
    }

    @Test
    fun aMemberLeavesAndTheLeaderMustHandOverFirst() {
        val fake = Fake(listOf(Reply(204, ""), Reply(409, """{"error": "leader_must_transfer", "message": "the leader must hand over before leaving"}""")))
        val client = SyncClient(fake)
        client.removeMember("w1", "t2", "m2")
        assertEquals("DELETE" to "/api/v1/workspaces/w1/members/m2", fake.sent[0].first to fake.sent[0].second)
        assertEquals("leader_must_transfer", assertFailsWith<ServerError> { client.removeMember("w1", "t1", "m1") }.code)
    }

    @Test
    fun theReadOnlyPresetIsKnownByWhatItIsNotByItsName() {
        val fake = Fake(
            listOf(
                Reply(200, """[{"id": "r1", "name": "访客", "position": 1, "permissions": {}, "layer_defaults": {"edit_rows": "none", "delete_rows": "none"}, "version": 1},
                    {"id": "r2", "name": "只读", "position": 2, "permissions": {"export_data": true}, "layer_defaults": {"edit_rows": "none", "delete_rows": "none"}, "version": 1},
                    {"id": "member", "name": "组员", "position": 0, "permissions": {"edit_rows": "all"}, "layer_defaults": {}, "version": 3}]"""),
            ),
        )
        val roles = SyncClient(fake).roles("w1", "t1")
        assertEquals(listOf(true, false, false), roles.map { it.readOnly }, "no permissions of its own, and the read-only defaults")
        assertEquals(mapOf(Workspace.EDIT_ROWS to Level.NONE, Workspace.DELETE_ROWS to Level.NONE), roles[0].layerDefaults)
    }

    @Test
    fun theMembersAreListedByIdNicknameAndRoles() {
        val fake = Fake(
            listOf(
                Reply(200, """[{"id": "m1", "nickname": "张三", "roles": ["leader"], "joined_at": "2026-11-28T00:00:00Z"}, {"id": "m2", "nickname": "李四", "roles": [], "joined_at": "2026-11-28T00:00:00Z"}]"""),
                Reply(200, """{"members": []}"""),
            ),
        )
        val client = SyncClient(fake)
        assertEquals(listOf(Member("m1", "张三", listOf("leader")), Member("m2", "李四")), client.members("w 1", "t1"))
        assertEquals("GET" to "/api/v1/workspaces/w%201/members", fake.sent[0].first to fake.sent[0].second)
        assertEquals("t1", fake.tokens[0])
        assertFailsWith<java.io.IOException>("an answer of another shape") { client.members("w1", "t1") }
    }

    @Test
    fun pushingAndPulling() {
        val fake = Fake(
            listOf(
                Reply(
                    200,
                    """{"results": [
                        {"id": "c1", "status": "applied", "seq": 18, "conflicts": [{"kind": "value", "field": "f1",
                          "kept": {"value": "D001", "by": "m1", "at": "2026-11-28T11:50:00Z", "seq": 17},
                          "lost": {"value": "D009", "by": "m2", "at": "2026-11-28T11:00:00Z", "seq": 18}}]},
                        {"id": "c2", "status": "rejected", "error": "forbidden", "message": "edit_rows is required"}], "seq": 18}""",
                ),
                Reply(
                    200,
                    """{"layers": [{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490", "fields": [{"id": "f1", "name": "点名", "type": "string"}],
                          "schema_version": 2, "name": {"value": "野外点", "by": "m1", "at": "2026-11-28T10:00:00Z", "seq": 3}, "deleted": null, "seq": 3}],
                        "rows": [{"layer": "L1", "id": "r1", "conflicted": true, "deleted": {"value": false, "by": "m1", "at": "2026-11-28T12:00:00Z", "seq": 18},
                          "fields": {"f1": {"value": "D001", "by": "m1", "at": "2026-11-28T19:50:00.5+08:00", "seq": 17}, "geom": {"value": {"type": "Point", "coordinates": [114.3, 30.6]}, "by": "m1", "at": "2026-11-28T11:50:00Z", "seq": 17}}}],
                        "conflicts": [{"id": "k1", "layer": "L1", "row": "r1", "seq": 18, "resolved": false, "kind": "value", "field": "f1"}],
                        "seq": 25, "more": true}""",
                ),
            ),
        )
        val client = SyncClient(fake)
        val now = Instant.parse("2026-11-28T12:00:00Z")
        val change = PushChange("c1", "L1", "r1", 5, mapOf("f1" to FieldEdit(JsonPrimitive("D009"), Instant.parse("2026-11-28T11:00:00Z"))))
        val deletion = PushChange("c2", "L1", "r2", 7, emptyMap(), delete = FieldEdit(JsonPrimitive(true), now))
        val (results, seq) = client.push("w 1", "t2", now, listOf(change, deletion))
        assertEquals("/api/v1/workspaces/w%201/rows", fake.sent[0].second, "a workspace id goes as one path segment")
        assertEquals("t2", fake.tokens[0])
        val sent = Json.parseToJsonElement(fake.sent[0].third!!).jsonObject
        assertEquals("2026-11-28T12:00:00Z", sent.getValue("client_now").jsonPrimitive.content)
        val changes = sent.getValue("changes").jsonArray
        assertEquals("2026-11-28T11:00:00Z", changes[0].jsonObject.getValue("set").jsonObject.getValue("f1").jsonObject.getValue("edited_at").jsonPrimitive.content)
        assertTrue("set" !in changes[1].jsonObject && changes[1].jsonObject.getValue("delete").jsonObject.getValue("value").jsonPrimitive.content == "true")
        assertEquals(18L, seq)
        assertEquals(PushResult.APPLIED, results[0].status)
        assertEquals("D009", (results[0].conflicts.single().lost!!.value as JsonPrimitive).content)
        assertEquals(PushResult.REJECTED to "forbidden", results[1].status to results[1].error)

        val page = client.pull("w1", "t2", 17, limit = 500)
        assertEquals("/api/v1/workspaces/w1/changes?since=17&limit=500", fake.sent[1].second)
        assertEquals(25L to true, page.seq to page.more)
        val layer = page.layers.single()
        assertEquals(listOf(FieldDef("f1", "点名", "string")), layer.fields)
        assertEquals("野外点" to 2L, layer.name to layer.schemaVersion)
        val row = page.rows.single()
        assertTrue(row.conflicted && !row.deleted, "restored, not deleted")
        assertEquals(17L, row.fields.getValue("geom").seq)
        assertEquals(Instant.parse("2026-11-28T11:50:00.5Z"), row.fields.getValue("f1").at, "an offset is read as well as Z")
        assertEquals("k1", page.conflicts.single().id)
    }

    @Test
    fun theHttpTransportSpeaksJsonWithTheToken() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var seen = ""
        server.createContext("/api/v1/workspaces/w1/rows") { exchange ->
            seen = exchange.requestHeaders.getFirst("Authorization") + " " + exchange.requestHeaders.getFirst("Content-Type") + " " +
                exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            val answer = """{"results": [], "seq": 3}""".toByteArray()
            exchange.sendResponseHeaders(200, answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
        }
        server.createContext("/api/v1/workspaces/w1/changes") { exchange ->
            val answer = """{"error": "unauthorized", "message": "missing, invalid or revoked token"}""".toByteArray()
            exchange.sendResponseHeaders(401, answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
        }
        server.start()
        try {
            val client = SyncClient(HttpTransport("http://127.0.0.1:${server.address.port}/"))
            val (results, seq) = client.push("w1", "secret", Instant.parse("2026-11-28T12:00:00Z"), emptyList())
            assertTrue(results.isEmpty() && seq == 3L)
            assertTrue(seen.startsWith("Bearer secret application/json; charset=utf-8 {\"client_now\""), seen)
            val refused = assertFailsWith<ServerError> { client.pull("w1", "stale", 0) }
            assertEquals(401 to "unauthorized", refused.status to refused.code)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun aServerOutOfReachIsGivenUpOnSoonerThanASlowAnswer() {
        // openConnection connects nothing yet: the timeouts are what the connection would wait with.
        val c = HttpTransport("http://127.0.0.1:9/").connect("/api/v1/info")
        assertEquals(10_000, c.connectTimeout)
        assertEquals(30_000, c.readTimeout)
    }

    // Roles, overrides, restoring a layer and the team's model (protocol v1 5.2, 5.4, 5.5, 5.6, 13): the method, the path and the body
    // each sends, with names a path must not take as they are: a space, a slash, a question mark, a hash, an ampersand, Chinese.
    // The escapes are UTF-8 percent-encoded by hand (Python's urllib.parse.quote with nothing safe gives the same).
    @Test
    fun rolesOverridesARestoreAndTheTeamModelGoWhereTheProtocolSaysWithEveryNameEscaped() {
        val ws = "秋季 填图/2026"
        val wsPath = "/api/v1/workspaces/%E7%A7%8B%E5%AD%A3%20%E5%A1%AB%E5%9B%BE%2F2026"
        val layer = """{"id": "L 1?x", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 4, "seq": 3, "fields": []}"""
        val fake = Fake(
            listOf(
                Reply(201, """{"id": "r9", "name": "测量员 a&b", "position": 3, "permissions": {"view_rows": "own", "manage_layers": true, "odd": "maybe"}, "layer_defaults": {}, "version": 1}"""),
                Reply(200, """{"id": "m2", "nickname": "李四", "roles": ["r9"]}"""),
                Reply(204, ""),
                Reply(200, """{"r9": {"edit_rows": "none", "view_rows": "team", "odd": 7}, "broken": 5}"""),
                Reply(204, ""),
                Reply(200, layer),
                Reply(200, """{"provider": "none"}"""),
                Reply(200, """[{"id": "e1"}]"""),
                Reply(200, """{"not": "a list"}"""),
            ),
        )
        val client = SyncClient(fake)

        val role = client.createRole(ws, "t", "测量员 a&b", 3, mapOf(Workspace.VIEW_ROWS to Level.OWN, "manage_layers" to Level.ALL), emptyMap())
        assertEquals(mapOf(Workspace.VIEW_ROWS to Level.OWN, "manage_layers" to Level.ALL), role.permissions, "a level the phone does not know is left out")
        assertEquals("POST" to "$wsPath/roles", fake.sent[0].first to fake.sent[0].second)
        val made = Json.parseToJsonElement(fake.sent[0].third!!).jsonObject
        assertEquals("own", made.getValue("permissions").jsonObject.getValue("view_rows").jsonPrimitive.content)
        assertEquals("true", made.getValue("permissions").jsonObject.getValue("manage_layers").toString(), "a yes-or-no permission goes as true")

        client.setMemberRoles(ws, "t", "m 2", emptyList())
        assertEquals("PATCH" to "$wsPath/members/m%202", fake.sent[1].first to fake.sent[1].second)
        assertEquals("""{"roles":[]}""", fake.sent[1].third, "an empty list takes every role away, and is sent")

        client.deleteRole(ws, "t", "测量员 a&b")
        assertEquals("DELETE" to "$wsPath/roles/%E6%B5%8B%E9%87%8F%E5%91%98%20a%26b", fake.sent[2].first to fake.sent[2].second)

        assertEquals(mapOf("r9" to mapOf(Workspace.EDIT_ROWS to Level.NONE, Workspace.VIEW_ROWS to Level.TEAM)), client.layerOverrides(ws, "t", "L 1?x"))
        assertEquals("$wsPath/layers/L%201%3Fx/overrides", fake.sent[3].second)

        client.setLayerOverride(ws, "t", "L 1?x", "e#1", emptyMap())
        assertEquals(Triple("PUT", "$wsPath/layers/L%201%3Fx/overrides/e%231", "{}"), fake.sent[4], "no overrides left is an empty object")

        assertEquals("L 1?x", client.restoreLayer(ws, "t", "L 1?x").id)
        assertEquals(Triple("POST", "$wsPath/layers/L%201%3Fx/restore", null), fake.sent[5])

        client.setTeamAILogging(ws, "t", Json.parseToJsonElement("""{"on": false}""").jsonObject)
        assertEquals("PUT" to "$wsPath/ai/logging", fake.sent[6].first to fake.sent[6].second)

        assertEquals(1, client.teamAILogs(ws, "t", before = "e#1&x", limit = 7).size)
        assertEquals("$wsPath/ai/logs?limit=7&before=e%231%26x", fake.sent[7].second)
        assertFailsWith<java.io.IOException> { client.teamAILogs(ws, "t", null) }
        assertEquals("$wsPath/ai/logs?limit=50", fake.sent[8].second)
    }
}
