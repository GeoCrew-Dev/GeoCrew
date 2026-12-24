package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.junit.runner.RunWith

// What one who starts to listen later is told, and how often a position goes: the channel here is the test's own.
@RunWith(AndroidJUnit4::class)
class TeamLinesTest {
    private val server = Channel<String>(Channel.UNLIMITED)
    private var sent: ReceiveChannel<String>? = null
    private var clock = 1_000L

    private fun lines(then: suspend (TeamLines, suspend (String) -> Unit) -> Unit) = runBlocking(Dispatchers.Default) {
        val lines = TeamLines(this, { clock }) { _, outgoing, onMessage ->
            sent = outgoing
            for (m in server) onMessage(Json.parseToJsonElement(m).jsonObject)
        }
        val got = Channel<JsonObject>(Channel.UNLIMITED)
        val first = launch { lines.listen("p") { got.send(it) } }
        withTimeout(20_000) {
            then(lines) { m ->
                server.send(m)
                got.receive()
            }
        }
        first.cancelAndJoin()
    }

    // The first thing told to one who starts to listen now, or null when that is not at once.
    private suspend fun TeamLines.told(say: suspend (String) -> Unit): JsonObject = kotlinx.coroutines.coroutineScope {
        val got = Channel<JsonObject>(Channel.UNLIMITED)
        val job = launch { listen("p") { got.send(it) } }
        // Something of the server's comes after what is told at once, if anything is.
        kotlinx.coroutines.delay(100)
        say("""{"type": "changes", "seq": 9}""")
        got.receive().also { job.cancelAndJoin() }
    }

    private fun JsonObject.members(key: String) = (this[key] as JsonArray).map { (it as? JsonObject)?.get("member")?.jsonPrimitive?.content ?: it.jsonPrimitive.content }

    @Test
    fun whoComesLaterIsToldHowThingsStandNow() = lines { lines, say ->
        say("""{"type": "hello", "member": "me", "seq": 4, "online": ["a", "b"], "positions": [{"member": "a", "lon": 1, "lat": 1}, {"member": "b", "lon": 2, "lat": 2}]}""")
        say("""{"type": "presence", "member": "b", "online": false}""")
        say("""{"type": "presence", "member": "c", "online": true}""")
        say("""{"type": "position_stop", "member": "b"}""")
        clock += 14 * 60_000
        say("""{"type": "position", "member": "c", "lon": 3, "lat": 3}""")
        var hello = lines.told(say)
        assertEquals("hello", hello["type"]!!.jsonPrimitive.content)
        assertEquals("me", hello["member"]!!.jsonPrimitive.content)
        assertEquals(listOf("a", "c"), hello.members("online"))
        assertEquals(listOf("a", "c"), hello.members("positions"))
        // A quarter of an hour after the last of a, nobody knows where that is any more.
        clock += 61_000
        hello = lines.told(say)
        assertEquals(listOf("c"), hello.members("positions"))
    }

    @Test
    fun whileTheConnectionIsLostNothingIsToldAsIfItStood() = lines { lines, say ->
        say("""{"type": "hello", "member": "me", "online": ["a"], "positions": []}""")
        say("""{"type": "${SyncActions.LIVE_LOST}"}""")
        assertEquals("changes", lines.told(say)["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun aPositionGoesNoMoreOftenThanAskedWhoeverSaysIt() = lines { lines, say ->
        say("""{"type": "hello", "member": "me", "online": [], "positions": []}""")
        lines.share("p", 5_000) { "one" }
        assertEquals("one", sent!!.receive())
        clock += 3_000
        lines.share("p", 5_000) { "too soon" }
        assertTrue(sent!!.tryReceive().isFailure)
        // That sharing stopped goes at once.
        lines.send("p", "stop")
        assertEquals("stop", sent!!.receive())
        clock += 2_000
        lines.share("p", 5_000) { "two" }
        assertEquals("two", sent!!.receive())
        lines.share("nobody listens", 0) { "lost" }
    }

    @Test
    fun outOfTheTeamListeningEnds() = runBlocking(Dispatchers.Default) {
        val lines = TeamLines(this) { _, _, _ -> }
        withTimeout(5_000) { lines.listen("p") { awaitCancellation() } }
    }
}
