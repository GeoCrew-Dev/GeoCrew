package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.sync.NewsKind
import org.geocrew.core.sync.Reply
import org.geocrew.core.sync.Transport
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// What a project kept connected in the background tells: what the channel says, and what it missed (protocol v1 10, 11, 14).
@RunWith(AndroidJUnit4::class)
class TeamNewsTest {
    private class FakeServer : Transport {
        var offline = false
        var old = false // from before calls and tasks
        val messages = mutableListOf<Triple<Int, String, String>>() // seq, channel, as the server writes it
        val calls = LinkedHashMap<String, String>()
        val tasks = mutableListOf<Pair<Int, String>>()
        var read = mapOf<String, Int>()

        fun message(seq: Int, channel: String, author: String, text: String, mentions: String = "", more: String = ""): String =
            """{"id": "m$seq", "seq": $seq, "channel": "$channel", "author": "$author", "at": "2026-12-24T08:00:05Z", "text": "$text", "mentions": [$mentions], "reactions": {}$more}"""
                .also { messages += Triple(seq, channel, it) }

        fun call(id: String, seq: Int, kind: String, more: String = "") =
            """{"id": "$id", "seq": $seq, "channel": "lobby", "author": "a", "at": "2026-12-24T08:00:05Z", "text": "", "reactions": {}, "call": {"kind": "$kind", "at": "2026-12-24T07:41:30Z", "answers": []$more}}"""
                .also { calls[id] = it }

        fun task(seq: Int, version: Int = 1, state: String = "sent") {
            tasks += seq to """{"id": "t1", "seq": $seq, "version": $version, "by": "a", "at": "2026-12-24T08:00:05Z", "text": "拍照", "cancelled_at": null, "assignees": [{"member": "me", "state": "$state", "at": null}]}"""
        }

        override fun send(method: String, path: String, token: String?, body: String?): Reply {
            if (offline) throw IOException("no signal")
            val what = path.substringAfter("/w1/")
            fun query(name: String) = Regex("[?&]$name=(\\d+)").find(what)?.groupValues?.get(1)?.toInt() ?: 0
            return when {
                what == "channels" -> Reply(200, listOf("lobby" to "channel", "work" to "channel", "d1" to "dm").joinToString(prefix = "[", postfix = "]") { (id, kind) ->
                    val here = messages.filter { it.second == id }
                    val seen = read[id] ?: 0
                    """{"id": "$id", "kind": "$kind", "name": "$id", "can_send": true, "last_seq": ${here.maxOfOrNull { it.first } ?: 0}, "read_seq": $seen, "unread": ${here.count { it.first > seen }}, "version": 1}"""
                })
                what.startsWith("channels/") -> {
                    val here = messages.filter { it.second == what.substringAfter("channels/").substringBefore("/") && it.first > query("after") }
                    // Two to a page: what was missed is read to its end.
                    Reply(200, """{"messages": [${here.take(2).joinToString { it.third }}], "more": ${here.size > 2}}""")
                }
                what == "members" -> Reply(200, """[{"id": "a", "nickname": "甲", "roles": []}, {"id": "me", "nickname": "我", "roles": []}]""")
                old -> Reply(404, "404 page not found")
                what.startsWith("calls") -> Reply(200, """{"calls": [${calls.values.joinToString()}]}""")
                what.startsWith("tasks") -> {
                    val now = tasks.filter { it.first > query("after") }
                    Reply(200, """{"tasks": [${now.joinToString { it.second }}], "gone": [], "seq": ${maxOf(query("after"), now.maxOfOrNull { it.first } ?: 0)}, "more": false}""")
                }
                else -> error(path)
            }
        }
    }

    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "news-test")
    private val server = FakeServer()
    private var listener = TeamNews(dir) { _, _ -> server }.of("p")

    @Before
    fun setUp() {
        dir.deleteRecursively()
        SyncAccounts(dir).put("p", SyncAccount("https://fake", "w1", "me", "t1", background = true))
    }

    // The app started anew: only what is on disk is left.
    private fun restart() {
        listener = TeamNews(dir) { _, _ -> server }.of("p")
    }

    private fun heard(m: String) = listener.heard(Json.parseToJsonElement(m).jsonObject)
    private fun hello() = heard("""{"type": "hello", "member": "me", "online": []}""")
    private fun live(type: String, message: String) = heard("""{"type": "$type", "channel": "lobby", "message": $message}""")
    private fun List<NewsStep>.told() = filterIsInstance<NewsStep.Tell>().map { it.news.kind to it.news.text }
    private fun List<NewsStep>.over() = filterIsInstance<NewsStep.Over>().map { it.about }

    @Test
    fun whatWasThereBeforeIsNoNewsButAnOpenCallForHelpIs() {
        server.message(1, "d1", "a", "早")
        server.message(2, "lobby", "a", "@我", mentions = "\"me\"")
        server.task(1)
        server.call("c1", 3, "help")
        assertEquals(listOf(NewsKind.HELP to ""), hello().told())
        // Connected again, it is not told again; nor by the app started anew.
        assertEquals(emptyList(), hello().told())
        restart()
        assertEquals(emptyList(), hello().told())
    }

    @Test
    fun whatTheChannelSaysIsToldOnceWithWhoSaidIt() {
        hello()
        val said = server.message(5, "d1", "a", "你在哪")
        val steps = live("message", said)
        assertEquals(listOf(NewsKind.DIRECT to "你在哪"), steps.told())
        assertEquals("甲", (steps.single() as NewsStep.Tell).name)
        assertEquals(emptyList(), live("message", said).told())
        // To everyone, nobody in particular; then to the user.
        assertEquals(emptyList(), live("message", server.message(6, "lobby", "a", "收工")).told())
        assertEquals(listOf(NewsKind.MENTION to "@我 回来"), live("message", server.message(7, "work", "a", "@我 回来", mentions = "\"me\"")).told())
        // Taken back: no more to be told.
        assertEquals(listOf("channel:work"), live("message_changed", """{"id": "m7", "seq": 7, "channel": "work", "author": "a", "at": "2026-12-24T08:00:05Z", "deleted": true}""").over())
        assertEquals(emptyList(), live("message_changed", """{"id": "m6", "seq": 6, "channel": "lobby", "author": "a", "at": "2026-12-24T08:00:05Z", "deleted": true}""").over())
    }

    @Test
    fun whatHappenedWhileItWasDownIsReadWhenItIsBack() {
        hello()
        heard("""{"type": "${SyncActions.LIVE_LOST}"}""")
        for (i in 1..5) server.message(i, "d1", "a", "$i")
        server.message(6, "work", "a", "@我", mentions = "\"me\"")
        server.message(7, "lobby", "a", "早就读过", mentions = "\"me\"")
        server.read = mapOf("lobby" to 7)
        server.task(1)
        server.call("c1", 8, "rollcall", """, "waiting": ["me"], "due": "2026-12-24T09:00:00Z"""")
        val told = hello().told()
        // Every page of it, but not what the user read on another device meanwhile.
        assertEquals(listOf(NewsKind.MENTION to "@我") + (1..5).map { NewsKind.DIRECT to "$it" } + (NewsKind.ROLL to "") + (NewsKind.TASK to "拍照"), told)
        assertEquals(emptyList(), hello().told())
    }

    @Test
    fun whatCouldNotBeReadForWantOfSignalIsReadWithTheNextThatComes() {
        hello()
        server.message(1, "d1", "a", "一")
        server.offline = true
        assertEquals(emptyList(), hello().told())
        server.offline = false
        // The second's coming must not pass for having told the first.
        assertEquals(listOf(NewsKind.DIRECT to "一", NewsKind.DIRECT to "二"), live("message", server.message(2, "d1", "a", "二")).told())
    }

    @Test
    fun aCallIsToldAsItGoesOnAndTakenAwayOnceOver() {
        hello()
        assertEquals(listOf(NewsKind.HELP to ""), live("message", server.call("c1", 3, "help")).told())
        assertEquals(emptyList(), live("message_changed", server.call("c1", 3, "help", """, "place": {"lon": 1, "lat": 1}""")).told())
        assertEquals(listOf("call:c1"), live("message_changed", server.call("c1", 3, "help", """, "ended_at": "2026-12-24T09:00:00Z"""")).over())
        // Someone out is no news until late.
        assertEquals(emptyList(), live("message", server.call("c2", 4, "outing", """, "due": "2026-12-24T09:00:00Z"""")).told())
        assertEquals(listOf(NewsKind.LATE to ""), live("call_due", server.call("c2", 4, "outing", """, "due": "2026-12-24T09:00:00Z", "late_at": "2026-12-24T09:00:05Z"""")).told())
        // A roll call waits for the user, then its time is up.
        assertEquals(listOf(NewsKind.ROLL to ""), live("message", server.call("c3", 5, "rollcall", """, "waiting": ["me"]""")).told())
        assertEquals(listOf(NewsKind.ROLL to ""), live("call_due", server.call("c3", 5, "rollcall", """, "waiting": ["me"], "late_at": "2026-12-24T09:00:05Z"""")).told())
        assertEquals(listOf("call:c3"), live("message_changed", server.call("c3", 5, "rollcall", """, "waiting": []""")).over())
    }

    @Test
    fun aTaskIsToldAndTakenAwayOnceSeenAnywhere() {
        hello()
        server.task(4)
        assertEquals(listOf(NewsKind.TASK to "拍照"), heard("""{"type": "tasks_changed", "seq": 4}""").told())
        assertEquals(emptyList(), heard("""{"type": "tasks_changed", "seq": 4}""").told())
        server.task(5, state = "seen")
        assertEquals(listOf("task:t1"), heard("""{"type": "tasks_changed", "seq": 5}""").over())
        server.task(6, version = 2)
        assertEquals(1, heard("""{"type": "tasks_changed", "seq": 6}""").told().size)
    }

    @Test
    fun anOlderServerStillTellsOfMessages() {
        server.old = true
        hello()
        assertEquals(listOf(NewsKind.DIRECT to "在吗"), live("message", server.message(1, "d1", "a", "在吗")).told())
    }

    @Test
    fun forgottenItStartsAnewAndOutOfTheTeamNothingIsLeft() {
        hello()
        server.message(1, "d1", "a", "一")
        TeamNews(dir).forget("p")
        restart()
        // Turned on again after a while: what came meanwhile is not told all at once.
        assertEquals(emptyList(), hello().told())
        assertTrue(File(dir, "p.news.json").isFile)
        SyncAccounts(dir).remove("p")
        TeamNews(dir).forget("p")
        assertEquals(emptyList(), hello().told())
        assertFalse(File(dir, "p.news.json").exists())
    }

    @Test
    fun theSwitchIsKeptWithTheSignIn() {
        val accounts = SyncAccounts(dir)
        assertTrue(accounts.of("p")!!.background)
        accounts.put("q", SyncAccount("https://fake", "w2", "me", "t2"))
        accounts.putNicknames("q", mapOf("a" to "甲"))
        assertEquals(setOf("p", "q"), accounts.all().keys)
        assertFalse(accounts.of("q")!!.background)
        accounts.remove("p")
        assertEquals(setOf("q"), accounts.all().keys)
    }
}
