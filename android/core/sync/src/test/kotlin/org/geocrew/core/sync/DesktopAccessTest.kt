package org.geocrew.core.sync

import java.io.IOException
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DesktopAccessTest {
    private val asked = mutableListOf<String>()
    private fun client(status: Int, answer: String) = DesktopAccessClient { method, path, _, body ->
        asked += listOfNotNull(method, path, body).joinToString(" ")
        Reply(status, answer)
    }

    @Test
    fun tokensAreListedMadeAndEnded() {
        val list = client(200, """{"unread": ["l9"], "tokens": [{"id": "a", "name": "办公室", "member": "m1", "created_at": "2026-12-24T01:02:03Z", "last_used_at": "2026-12-24T05:06:00Z"},
            {"id": "b", "name": "家里", "member": "m2", "created_at": "2026-12-24T01:02:03Z", "last_used_at": null}]}""").list("w 1", "t")
        assertEquals(listOf("办公室", "家里") to listOf("l9"), list.tokens.map { it.name } to list.unread)
        assertEquals(Instant.parse("2026-12-24T05:06:00Z"), list.tokens[0].used)
        assertNull(list.tokens[1].used)
        val (made, token) = client(201, """{"id": "c", "name": "QGIS", "member": "m1", "created_at": "2026-12-24T01:02:03Z", "last_used_at": null, "token": "ABCDE-FGHJK"}""").create("w1", "t", "QGIS")
        assertEquals("c" to "ABCDE-FGHJK", made.id to token)
        client(204, "").revoke("w1", "t", "c/1")
        assertEquals(
            listOf("GET /api/v1/workspaces/w%201/ogc-tokens", """POST /api/v1/workspaces/w1/ogc-tokens {"name":"QGIS"}""", "DELETE /api/v1/workspaces/w1/ogc-tokens/c%2F1"),
            asked,
        )
    }

    @Test
    fun aPageThatIsNoAnswerIsNotTakenForAnEmptyList() {
        assertFailsWith<IOException> { client(200, "<html>sign in</html>").list("w1", "t") }
        assertFailsWith<IOException> { client(200, "{}").list("w1", "t") }
        assertFailsWith<IOException> { client(201, """{"id": "c"}""").create("w1", "t", "QGIS") }
        assertEquals("too_many", assertFailsWith<ServerError> { client(409, """{"error": "too_many", "message": "20"}""").create("w1", "t", "QGIS") }.code)
    }

    // Protocol v1 4.9, layer by layer: what may be exported is what a token reads.
    @Test
    fun whatATokenReadsIsWhatMayBeTakenAway() {
        val overall = mapOf("export_data" to Level.ALL, "view_rows" to Level.ALL, "keep_rows" to Level.ALL)
        fun layer(view: Level, keep: Level) = mapOf("view_rows" to view, "keep_rows" to keep)
        val layers = mapOf(
            "all" to layer(Level.ALL, Level.ALL), "seen own" to layer(Level.OWN, Level.ALL), "team" to layer(Level.ALL, Level.TEAM),
            "own" to layer(Level.ALL, Level.OWN), "none" to layer(Level.ALL, Level.NONE),
        )
        assertEquals(DesktopReach(true, listOf("seen own", "team", "own"), listOf("none")), DesktopReach.of(MyAccess(1, false, overall, layers)))
        assertEquals(DesktopReach(true, emptyList(), emptyList()), DesktopReach.of(MyAccess(1, true, overall, layers)))
        assertEquals(false, DesktopReach.of(MyAccess(1, false, overall - "export_data", layers)).may)
    }

    @Test
    fun theAddressIsTheServersOwnWithOgc() {
        assertEquals("https://geo.example.org:8443/ogc", DesktopAccessClient.address("https://geo.example.org:8443/"))
        assertEquals("http://192.168.1.5:8080/ogc", DesktopAccessClient.address("http://192.168.1.5:8080"))
    }
}
