package org.geocrew.core.sync

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// Chat calls (protocol v1 section 11): what is sent, what the answers and realtime messages become.
class ChatTest {
    private class Fake(private val replies: List<Reply>) : Transport {
        val sent = mutableListOf<Triple<String, String, String?>>()

        override fun send(method: String, path: String, token: String?, body: String?): Reply {
            sent += Triple(method, path, body)
            return replies[sent.size - 1]
        }
    }

    private val voice = """{"id": "m2", "seq": 7, "channel": "lobby", "author": "a", "at": "2026-11-29T08:00:00Z",
        "files": [{"sha256": "9f86", "type": "audio/mp4", "size": 48213, "name": "语音.m4a", "duration_ms": 6400}],
        "ref": {"kind": "feature", "hidden": true}, "edited_at": null, "reactions": {"👍": ["b", "c"]}}"""

    @Test
    fun channelsMessagesAndRefusals() {
        val fake = Fake(
            listOf(
                Reply(200, """[{"id": "lobby", "kind": "channel", "name": "大厅", "can_send": true, "last_seq": 7, "read_seq": 5, "unread": 2, "version": 1, "view_roles": null, "send_roles": []},
                    {"id": "dm:a:b", "kind": "dm", "member": "b", "can_send": false, "last_seq": 0, "read_seq": 0, "unread": 0, "version": 1}]"""),
                Reply(201, voice),
                Reply(200, """{"messages": [$voice], "more": true}"""),
                Reply(409, """{"error": "not_uploaded", "message": "upload the file first", "sha256": "9f86"}"""),
                Reply(409, """{"error": "stale", "message": "changed", "channel": {"id": "c1", "kind": "channel", "name": "外业", "version": 4}}"""),
                Reply(200, voice),
            ),
        )
        val chat = ChatClient(fake)
        val chs = chat.channels("w 1", "t")
        assertEquals("/api/v1/workspaces/w%201/channels", fake.sent[0].second)
        assertEquals(2, chs[0].unread)
        assertNull(chs[0].viewRoles, "null is everyone")
        assertEquals(emptyList(), chs[0].sendRoles, "empty is the leader alone")
        assertTrue(chs[1].isDirect && chs[1].member == "b" && !chs[1].canSend)
        assertTrue(chs[0].rolesKnown && !chs[1].rolesKnown, "told the lists, or not")

        val sent = chat.send("w", "t", LOBBY, OutgoingMessage("m2", text = "到了", mentions = listOf("b"), files = listOf(MessageFile("9f86", "audio/mp4", 48213, "语音.m4a", durationMs = 6400)), ref = MessageRef.place(116.4, 39.9)))
        val body = Json.parseToJsonElement(fake.sent[1].third!!).jsonObject
        assertEquals("6400", body["files"]!!.jsonArray[0].jsonObject["duration_ms"]!!.jsonPrimitive.content)
        assertEquals("place", body["ref"]!!.jsonObject["kind"]!!.jsonPrimitive.content)
        assertTrue(sent.files.single().isVoice)
        assertTrue(sent.ref!!.hidden)
        assertEquals(listOf("b", "c"), sent.reactions["👍"])
        assertEquals(Instant.parse("2026-11-29T08:00:00Z"), sent.at)
        assertNull(sent.editedAt)

        val page = chat.messages("w", "t", LOBBY, before = 9, limit = 20)
        assertEquals("/api/v1/workspaces/w/channels/lobby/messages?before=9&limit=20", fake.sent[2].second)
        assertTrue(page.more)

        val missing = assertFailsWith<ServerError> { chat.send("w", "t", LOBBY, OutgoingMessage("m3", files = listOf(MessageFile("9f86", "audio/mp4", 1, "x")))) }
        assertEquals("9f86", ChatClient.missingFile(missing))
        val stale = assertFailsWith<ServerError> { chat.renameChannel("w", "t", "c1", "外业二组", 3) }
        assertEquals(4L, ChatClient.channelIn(stale)!!.version)

        chat.react("w", "t", LOBBY, "m2", "👍", true)
        assertEquals("PUT" to "/api/v1/workspaces/w/channels/lobby/messages/m2/reactions/%F0%9F%91%8D", fake.sent[5].first to fake.sent[5].second)
    }

    // Signing a computer in (protocol v1 12.1): which computer, then the yes.
    @Test
    fun webLogin() {
        val fake = Fake(
            listOf(
                Reply(200, """{"device": "Windows · Chrome", "expires_at": "2026-11-29T08:05:00Z"}"""),
                Reply(200, """{"device": {"id": "d9", "device": "Windows · Chrome", "created_at": "2026-11-29T08:01:00Z"}}"""),
                Reply(404, """{"error": "bad_code", "message": "the login code is wrong, used or out of time"}"""),
            ),
        )
        val sync = SyncClient(fake)
        assertEquals("Windows · Chrome", sync.webLoginDevice("w1", "t", " K7QX-2MPA "))
        assertEquals("GET" to "/api/v1/workspaces/w1/web-logins/K7QX-2MPA", fake.sent[0].first to fake.sent[0].second)
        assertEquals("Windows · Chrome", sync.approveWebLogin("w1", "t", "K7QX2MPA").name)
        assertEquals("K7QX2MPA", Json.parseToJsonElement(fake.sent[1].third!!).jsonObject["code"]!!.jsonPrimitive.content)
        assertEquals("bad_code", assertFailsWith<ServerError> { sync.approveWebLogin("w1", "t", "WRONG") }.code)
    }

    @Test
    fun realtimeEvents() {
        fun of(s: String) = ChatEvent.of(Json.parseToJsonElement(s).jsonObject)
        assertEquals("m2", (of("""{"type": "message", "channel": "lobby", "message": $voice}""") as ChatEvent.New).message.id)
        assertTrue(of("""{"type": "message_changed", "channel": "lobby", "message": $voice}""") is ChatEvent.Changed)
        assertEquals(ChatEvent.ChannelsChanged, of("""{"type": "channels_changed"}"""))
        assertNull(of("""{"type": "presence", "member": "a", "online": true}"""))
    }

    // Against a real server, set by GEOCREW_TEST_SERVER; skipped without it.
    @Test
    fun liveServer() {
        val base = System.getenv("GEOCREW_TEST_SERVER")?.takeIf { it.isNotBlank() } ?: return
        val sync = SyncClient(HttpTransport(base))
        if ("chat" !in sync.info().capabilities) return
        val chat = ChatClient(HttpTransport(base))
        val leader = sync.create("聊天联调", "组长", "JVM")
        val member = sync.join(leader.inviteCode!!, "组员", "JVM 2")
        val id = UUID.randomUUID().toString()
        val m = chat.send(member.workspace, member.token, LOBBY, OutgoingMessage(id, text = "到了"))
        assertEquals(m.seq, chat.send(member.workspace, member.token, LOBBY, OutgoingMessage(id, text = "到了")).seq, "a resend is the same message")
        assertEquals(1, chat.channels(leader.workspace, leader.token).single { it.id == LOBBY }.unread)
        chat.markRead(leader.workspace, leader.token, LOBBY, m.seq)
        assertEquals(0, chat.channels(leader.workspace, leader.token).single { it.id == LOBBY }.unread)
        val dm = chat.directMessages(leader.workspace, leader.token, member.member)
        chat.send(leader.workspace, leader.token, dm.id, OutgoingMessage(UUID.randomUUID().toString(), text = "收到"))
        assertEquals("收到", chat.messages(member.workspace, member.token, dm.id).messages.single().text)
        assertEquals(listOf(leader.member), chat.react(leader.workspace, leader.token, LOBBY, m.id, "👍", true).reactions["👍"])
    }
}
