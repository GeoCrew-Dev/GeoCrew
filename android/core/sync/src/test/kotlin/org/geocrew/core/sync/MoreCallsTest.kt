package org.geocrew.core.sync

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// The rest of the phone's calls (protocol v1 5.3, 7.3, 9, 11.1, 13.1): the method, the path and the body each sends, and what the answers become.
// Escapes are UTF-8 percent-encoded by hand (Python's urllib.parse.quote with nothing safe gives the same).
class MoreCallsTest {
    private class Fake(private val replies: List<Reply>) : Transport {
        val sent = mutableListOf<Triple<String, String, String?>>()
        val fetched = mutableListOf<Pair<String, Long>>()

        override fun send(method: String, path: String, token: String?, body: String?): Reply {
            sent += Triple(method, path, body)
            return replies[sent.size + fetched.size - 1]
        }

        // A file's bytes, as a server that takes ranges would send them: from byte [from] on; the whole file from 0.
        override fun fetch(path: String, token: String?, from: Long, open: (whole: Boolean) -> OutputStream): Reply {
            fetched += path to from
            val reply = replies[sent.size + fetched.size - 1]
            if (reply.status in 200..299) open(from == 0L).use { it.write(FILE, from.toInt(), FILE.size - from.toInt()) }
            return reply
        }
    }

    private val ws = "秋季 填图/2026"
    private val wsPath = "/api/v1/workspaces/%E7%A7%8B%E5%AD%A3%20%E5%A1%AB%E5%9B%BE%2F2026"
    private val layer = """{"id": "L1", "geometry_type": "Point", "crs": "EPSG:4490", "schema_version": 5, "seq": 3, "fields": []}"""

    @Test
    fun aTransferCodeJoinsAsTheSameMember() {
        val fake = Fake(
            listOf(
                Reply(200, """{"workspace": {"id": "w1", "name": "秋季填图", "leader": "m1"}, "member": {"id": "m2"}, "token": "t9"}"""),
                Reply(410, """{"error": "bad_transfer_code", "message": "the code was used"}"""),
                Reply(502, "<html>bad gateway</html>"),
            ),
        )
        val client = SyncClient(fake)
        assertEquals(Joined("w1", "秋季填图", "m2", "m1", null, "t9"), client.joinWithTransferCode("  K7QX 2MPA ", "Mate 60 \"Pro\""))
        assertEquals("POST" to "/api/v1/join", fake.sent[0].first to fake.sent[0].second)
        val body = Json.parseToJsonElement(fake.sent[0].third!!).jsonObject
        assertEquals("  K7QX 2MPA ", body.getValue("transfer_code").jsonPrimitive.content, "the code goes as typed: the server reads it")
        assertEquals("Mate 60 \"Pro\"", body.getValue("device").jsonPrimitive.content, "quotes in a device name survive")
        assertFalse("invite" in body.keys)
        assertEquals("bad_transfer_code", assertFailsWith<ServerError> { client.joinWithTransferCode("x", "y") }.code)
        val html = assertFailsWith<ServerError> { client.joinWithTransferCode("x", "y") }
        assertEquals("http_502" to 502, html.code to html.status, "an answer that is no JSON")
    }

    @Test
    fun theOptionsOfAFieldAreSetEmptiedOrTakenOff() {
        val fake = Fake(List(3) { Reply(200, layer) })
        val client = SyncClient(fake)
        assertEquals(5, client.setOptions(ws, "t", "L 1?", 4, "岩性", listOf("灰岩", "灰岩", " 砂岩 ", "")).schemaVersion)
        assertEquals("POST" to "$wsPath/layers/L%201%3F/schema", fake.sent[0].first to fake.sent[0].second)
        val sent = Json.parseToJsonElement(fake.sent[0].third!!).jsonObject
        assertEquals(4, sent.getValue("base_version").jsonPrimitive.content.toInt())
        val op = sent.getValue("ops").jsonArray.single().jsonObject
        assertEquals("set_options", op.getValue("op").jsonPrimitive.content)
        assertEquals("岩性", op.getValue("id").jsonPrimitive.content)
        assertEquals(listOf("灰岩", "灰岩", " 砂岩 ", ""), op.getValue("options").jsonArray.map { it.jsonPrimitive.content }, "sent as given: the server checks them")
        client.setOptions(ws, "t", "L1", 5, "岩性", emptyList())
        assertEquals(JsonArray(emptyList()), Json.parseToJsonElement(fake.sent[1].third!!).jsonObject.getValue("ops").jsonArray.single().jsonObject["options"])
        client.setOptions(ws, "t", "L1", 6, "岩性", null)
        assertNull(Json.parseToJsonElement(fake.sent[2].third!!).jsonObject.getValue("ops").jsonArray.single().jsonObject["options"], "no list: no options key at all")
    }

    @Test
    fun theTeamModelIsReadAndSet() {
        val fake = Fake(listOf(Reply(200, """{"provider": "openai", "model": "x", "key_set": true}"""), Reply(200, """{"provider": "none"}"""), Reply(403, """{"error": "forbidden"}""")))
        val client = SyncClient(fake)
        assertEquals("openai", client.teamAI(ws, "t").getValue("provider").jsonPrimitive.content)
        assertEquals(Triple("GET", "$wsPath/ai", null), fake.sent[0])
        val settings = Json.parseToJsonElement("""{"provider": "none", "note": "关 & 停"}""").jsonObject
        assertEquals("none", client.setTeamAI(ws, "t", settings).getValue("provider").jsonPrimitive.content)
        assertEquals("PUT" to "$wsPath/ai", fake.sent[1].first to fake.sent[1].second)
        assertEquals(settings, Json.parseToJsonElement(fake.sent[1].third!!).jsonObject, "the settings go as they are")
        assertEquals(403, assertFailsWith<ServerError> { client.setTeamAI(ws, "t", settings) }.status, "only the leader")
    }

    @Test
    fun aFileIsFetchedWholeOrFromWhereItStopped() {
        val fake = Fake(listOf(Reply(200, ""), Reply(206, ""), Reply(416, ""), Reply(404, ""), Reply(404, """{"error": "no_file", "message": "gone"}""")))
        val client = SyncClient(fake)
        val sha = "9F86 d0/../x"
        val whole = ByteArrayOutputStream()
        var wasWhole: Boolean? = null
        assertEquals(200, client.fetchFile(ws, "t", sha, 0) { w -> wasWhole = w; whole })
        assertEquals(wasWhole, true)
        assertEquals(FILE.toList(), whole.toByteArray().toList())
        assertEquals("$wsPath/files/9F86%20d0%2F..%2Fx" to 0L, fake.fetched[0], "a slash in a hash cannot climb the path")
        val rest = ByteArrayOutputStream()
        assertEquals(206, client.fetchFile(ws, "t", sha, 3) { w -> wasWhole = w; rest })
        assertEquals(false, wasWhole)
        assertEquals(FILE.drop(3), rest.toByteArray().toList())
        assertEquals(416, client.fetchFile(ws, "t", sha, FILE.size.toLong()) { error("nothing to write") }, "already all here: no error")
        assertEquals("http_404", assertFailsWith<ServerError> { client.fetchFile(ws, "t", sha, 0) { ByteArrayOutputStream() } }.code, "an empty error body")
        assertEquals("no_file", assertFailsWith<ServerError> { client.fetchFile(ws, "t", sha, 0) { ByteArrayOutputStream() } }.code)
    }

    @Test
    fun aChannelIsMadeForSomeRolesOrForAllAndDeleted() {
        val fake = Fake(
            listOf(
                Reply(201, """{"id": "c 1", "kind": "channel", "name": "钻探 #2", "can_send": true, "version": 1, "view_roles": null, "send_roles": []}"""),
                Reply(201, """{"id": "c2", "name": "x", "version": 1, "view_roles": ["r1"], "send_roles": ["r1"]}"""),
                Reply(204, ""),
                Reply(404, """{"error": "no_channel"}"""),
            ),
        )
        val chat = ChatClient(fake)
        val made = chat.createChannel(ws, "t", "c 1", "钻探 #2")
        assertEquals("POST" to "$wsPath/channels", fake.sent[0].first to fake.sent[0].second)
        val body = Json.parseToJsonElement(fake.sent[0].third!!).jsonObject
        assertEquals(JsonNull, body["view_roles"], "no roles named: everyone, sent as null")
        assertEquals(JsonNull, body["send_roles"])
        assertNull(made.viewRoles, "everyone sees it")
        assertEquals(emptyList(), made.sendRoles, "nobody but the leader sends")
        chat.createChannel(ws, "t", "c2", "x", viewRoles = listOf("r1"), sendRoles = emptyList())
        val second = Json.parseToJsonElement(fake.sent[1].third!!).jsonObject
        assertEquals(listOf("r1"), second.getValue("view_roles").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(JsonArray(emptyList()), second["send_roles"], "an empty list is not everyone")
        chat.deleteChannel(ws, "t", "钻探 #2&?")
        assertEquals(Triple("DELETE", "$wsPath/channels/%E9%92%BB%E6%8E%A2%20%232%26%3F", null), fake.sent[2])
        assertEquals("no_channel", assertFailsWith<ServerError> { chat.deleteChannel(ws, "t", "gone") }.code)
    }

    private companion object {
        val FILE = byteArrayOf(0, 1, 2, -1, 127, -128, 10, 13)
    }
}
