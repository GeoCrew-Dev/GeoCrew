package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.sync.Reply
import org.geocrew.core.sync.Transport
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Calls for help, roll calls and outings (protocol v1 11.6): what waits without signal goes when there is some, whatever
// project is open; and what the phone shows meanwhile.
@RunWith(AndroidJUnit4::class)
class CallActionsTest {
    // A server that keeps the calls it was sent, or loses its answer on the way back.
    private class FakeServer : Transport {
        var offline = false
        var loseAnswer = false
        var refuse: Reply? = null
        var old = false
        val calls = LinkedHashMap<String, String>() // by id, as the server writes them
        val asked = mutableListOf<Pair<String, JsonObject?>>()
        private var seq = 0

        fun put(id: String, kind: String, by: String, more: String = "", answers: String = "", ended: Boolean = false) {
            calls[id] = """{"id": "$id", "seq": ${++seq}, "channel": "lobby", "author": "$by", "at": "2026-12-24T08:00:05Z", "text": "", "edited_at": null, "reactions": {},
                "call": {"kind": "$kind", "at": "2026-12-24T07:41:30Z", "late_at": null, "ended_at": ${if (ended) "\"2026-12-24T09:00:00Z\"" else "null"}, "ended_by": ${if (ended) "\"m1\"" else "null"}, "answers": [$answers]$more}}"""
        }

        override fun send(method: String, path: String, token: String?, body: String?): Reply {
            if (offline) throw IOException("no signal")
            val o = body?.let { Json.parseToJsonElement(it).jsonObject }
            asked += "$method ${path.substringAfter("/w1")}" to o
            if (old) return Reply(404, "404 page not found")
            refuse?.let { refuse = null; return it }
            if (method == "GET") return Reply(200, """{"calls": [${calls.values.joinToString()}]}""")
            val id = if (path.endsWith("/calls")) o!!.getValue("id").jsonPrimitive.content else path.substringAfter("/calls/").substringBefore("/")
            when {
                path.endsWith("/calls") -> put(id, o!!.getValue("kind").jsonPrimitive.content, "m1", o["place"]?.let { """, "place": $it""" }.orEmpty())
                id !in calls -> return Reply(404, """{"error": "not_found", "message": ""}""")
                path.endsWith("/end") -> put(id, "help", "m1", ended = true)
                path.endsWith("/place") -> {}
                path.endsWith("/answer") -> put(id, "help", "m2", answers = """{"member": "m1", "state": ${o!!.getValue("state")}, "at": "2026-12-24T08:10:00Z"}""")
            }
            if (loseAnswer) throw IOException("the answer was lost")
            return Reply(200, calls.getValue(id))
        }
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-calls")
    private val accountsDir = File(context.noBackupFilesDir, "calls-test")
    private val server = FakeServer()
    private lateinit var registry: ActionRegistry
    private lateinit var workspace: Workspace
    private lateinit var calls: CallActions

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        accountsDir.deleteRecursively()
        workspace = Workspace(Projects(root, File(context.noBackupFilesDir, "journals-calls").apply { deleteRecursively() }))
        registry = ActionRegistry().apply { workspace.actions.forEach(::register) }
        restart()
        run(Workspace.CREATE, """{"name": "求助", "language": "zh"}""")
        val id = workspace.current!!.id
        SyncAccounts(accountsDir).put(id, SyncAccount("https://fake", "w1", "m1", "t1"))
        SyncAccounts(accountsDir).putNicknames(id, mapOf("m1" to "甲", "m2" to "乙"))
    }

    // The app started anew: only what is on disk is left.
    private fun restart() {
        val fresh = ActionRegistry()
        workspace.actions.forEach(fresh::register)
        calls = CallActions(workspace, accountsDir, lock = fresh) { _, _ -> server }
        calls.actions.forEach(fresh::register)
        registry = fresh
    }

    private fun run(action: String, params: String = "{}", caller: Caller = Caller.USER): Outcome =
        runBlocking { registry.invoke(caller, action, Json.parseToJsonElement(params).jsonObject) }

    private fun output(outcome: Outcome): JsonObject {
        assertTrue(outcome is Outcome.Done, outcome.toString())
        return outcome.output.jsonObject
    }

    private fun JsonObject.str(key: String) = this[key]?.jsonPrimitive?.contentOrNull
    private fun list(params: String = """{"cached": true}""") = output(run(CallActions.LIST, params))
    private fun JsonObject.all() = getValue("calls").jsonArray.map { it.jsonObject }
    private val spot = """"place": {"lon": 116.391, "lat": 39.907, "accuracy": 8, "at": "2026-12-24T07:41:28Z"}"""

    @Test
    fun helpWithoutSignalWaitsThroughARestartAndGoesWithTheProjectClosed() {
        server.offline = true
        val made = output(run(CallActions.HELP, """{"text": "脚崴了", $spot}"""))
        assertEquals("true", made.str("unsent"))
        val shown = list().all().single()
        assertEquals(listOf("true", "true", "true", "脚崴了"), listOf("unsent", "open", "can_end", "text").map { shown.str(it) })
        assertEquals("116.391", shown.getValue("place").jsonObject.str("lon"))
        // Where the user is later goes with it.
        run(CallActions.MOVE, """{"call": "${made.str("call")}", "place": {"lon": 116.4, "lat": 39.907}}""")

        run(Workspace.CLOSE)
        restart()
        assertEquals("true", output(run(CallActions.FLUSH)).str("help"))
        server.offline = false
        val done = output(run(CallActions.FLUSH))
        assertEquals("0" to "false", done.str("waiting") to done.str("help"))
        val sent = server.asked.single { it.first == "POST /calls" }.second!!
        assertEquals("脚崴了", sent.str("text"))
        assertEquals("116.391", sent.getValue("place").jsonObject.str("lon"))
        assertEquals("116.4", server.asked.single { it.first.endsWith("/place") }.second!!.str("lon"))
        run(Workspace.OPEN, """{"name": "求助"}""")
        assertNull(list("{}").all().single()["unsent"])
    }

    @Test
    fun nothingIsWrittenToAProjectBeingPutAway() {
        output(run(CallActions.LIST, "{}"))
        fun kept() = accountsDir.listFiles().orEmpty().filter { it.name.endsWith(".calls.json") }
        val before = kept().associate { it.name to it.readText() }
        var heard: Outcome? = null
        // Calls do not wait for other actions, closing among them.
        server.put("c9", "help", "m2")
        val other = Thread { heard = run(CallActions.LIST, "{}") }
        calls.whileClosing {
            other.start()
            other.join(500)
            assertTrue(other.isAlive, "it waits for the files to be put away")
            workspace.current!!.close()
        }
        other.join(10_000)
        assertEquals(SyncActions.CLOSED, (heard as Outcome.Failed).code)
        assertEquals(before, kept().associate { it.name to it.readText() })
    }

    @Test
    fun anAnswerLostOnTheWayIsNoSecondCall() {
        server.loseAnswer = true
        val id = output(run(CallActions.HELP)).str("call")
        assertEquals("true", list().all().single().str("unsent"))
        server.loseAnswer = false
        run(CallActions.FLUSH)
        assertEquals(listOf(id, id), server.asked.map { it.second!!.str("id") })
        assertNull(list().all().single()["unsent"])
        // Over before the answer came back: ended there, as the team has it.
        server.loseAnswer = true
        val second = output(run(CallActions.HELP)).str("call")
        server.offline = true
        run(CallActions.END, """{"call": "$second"}""")
        assertFalse(list().all().any { it.str("id") == second && it.str("open") == "true" })
        server.offline = false
        server.loseAnswer = false
        run(CallActions.FLUSH)
        assertTrue("\"ended_at\": \"" in server.calls.getValue(second!!))
        // One that never went is not heard of.
        server.offline = true
        val third = output(run(CallActions.OUTING, """{"text": "北坡", "due": "2026-12-24T18:00:00+08:00"}""")).str("call")
        assertTrue(list().all().any { it.str("id") == third })
        run(CallActions.END, """{"call": "$third"}""")
        assertFalse(list().all().any { it.str("id") == third })
        server.offline = false
        run(CallActions.FLUSH)
        assertFalse(third in server.calls)
    }

    @Test
    fun aRefusedCallForHelpSaysSoAndABadPlaceDoesNotStopIt() {
        server.refuse = Reply(400, """{"error": "invalid", "message": ""}""")
        val made = output(run(CallActions.HELP, "{$spot}"))
        assertEquals("false", made.str("unsent"))
        assertEquals(listOf(true, false), server.asked.map { "place" in it.second!! })
        server.old = true
        val refused = output(run(CallActions.HELP))
        // The server may be too old, or a Wi-Fi's page answered: said, and tried on.
        assertEquals("true" to CallActions.OLD_SERVER, refused.str("unsent") to list().all().first { it.str("id") == refused.str("call") }.str("in_the_way"))
        assertEquals(CallActions.OLD_SERVER, (run(CallActions.LIST) as Outcome.Failed).code)
        // It goes away when the user says so; a roll call refused is only said.
        run(CallActions.END, """{"call": "${refused.str("call")}"}""")
        server.old = false
        run(CallActions.FLUSH)
        server.refuse = Reply(403, """{"error": "forbidden", "message": "", "permission": "start_rollcall"}""")
        assertEquals("forbidden", (run(CallActions.ROLL, """{"due": "2026-12-24T18:00:00+08:00"}""") as Outcome.Failed).code)
        assertEquals(listOf(made.str("call")), list().all().map { it.str("id") })
    }

    @Test
    fun aWifiThatWantsASignInIsNoRefusal() {
        // A camp router, a Wi-Fi's sign-in page, a card out of credit: a web page in the server's place.
        for (page in listOf(302, 403, 511)) {
            server.refuse = Reply(page, "<html>请先登录</html>")
            val made = output(run(CallActions.HELP))
            assertEquals("true" to null, made.str("unsent") to made.str("failed"), "$page")
            assertEquals(CallActions.IN_THE_WAY, list().all().single { it.str("id") == made.str("call") }.str("in_the_way"))
            server.refuse = Reply(page, "<html>请先登录</html>")
            assertEquals("1" to "true", output(run(CallActions.FLUSH)).let { it.str("waiting") to it.str("help") })
            assertEquals("0", output(run(CallActions.FLUSH)).str("waiting"), "over the next network it goes")
            assertTrue(made.str("call") in server.calls)
            // That help is no longer needed is not lost there either: the team would go on looking.
            server.refuse = Reply(page, "<html>请先登录</html>")
            assertEquals("true", output(run(CallActions.END, """{"call": "${made.str("call")}"}""")).str("unsent"))
            run(CallActions.FLUSH)
            assertTrue("\"ended_at\": \"" in server.calls.getValue(made.str("call")!!))
        }
        // A roll call or an outing is said at once, with what was typed still in the form.
        server.refuse = Reply(302, "")
        assertEquals(CallActions.IN_THE_WAY, (run(CallActions.OUTING, """{"text": "北沟", "due": "2026-12-24T18:00:00+08:00"}""") as Outcome.Failed).code)
        assertEquals("0", output(run(CallActions.FLUSH)).str("waiting"))
    }

    @Test
    fun aPhoneWithNoRoomLeftStillCallsForHelp() {
        // Nothing can be written: a folder stands where the file would go.
        val file = File(accountsDir, workspace.current!!.id.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".callsend.json.part").apply { mkdirs() }
        assertEquals("false", output(run(CallActions.HELP, "{$spot}")).str("unsent"))
        assertEquals(1, server.calls.size)
        server.calls.clear()
        server.offline = true
        val waits = output(run(CallActions.HELP))
        assertEquals("true" to "true", list().all().single { it.str("id") == waits.str("call") }.let { it.str("unsent") to it.str("no_room") })
        server.offline = false
        assertEquals("0", output(run(CallActions.FLUSH)).str("waiting"), "it goes from memory")
        assertTrue(waits.str("call") in server.calls)
        file.delete()
    }

    @Test
    fun helpDoesNotWaitForAnAnalysis() = runBlocking {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        registry.register(object : Action {
            override val spec = ActionSpec(
                "test.long", "Long", "Takes minutes", Json.parseToJsonElement("""{"type": "object"}""").jsonObject, Risk.VIEW, Stability.STABLE,
            )

            override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
                started.countDown()
                finish.await()
                return ActionResult.Done()
            }
        })
        val long = launch(Dispatchers.IO) { registry.invoke(Caller.USER, "test.long") }
        started.await()
        val help = withTimeoutOrNull(10_000) { registry.invoke(Caller.USER, CallActions.HELP) }
        finish.countDown()
        long.join()
        assertEquals("false", output(help ?: error("help waited for the analysis")).str("unsent"))
    }

    @Test
    fun aRefusedCallForHelpIsSaidWithItsProjectClosed() {
        server.refuse = Reply(403, """{"error": "archived", "message": ""}""")
        run(CallActions.HELP)
        run(Workspace.CLOSE)
        assertEquals(listOf("0", "false", "archived"), output(run(CallActions.FLUSH)).let { o -> listOf("waiting", "help", "help_failed").map { o.str(it) } })
    }

    @Test
    fun anothersCallForHelpRingsOnceAndIsSeen() {
        server.put("h1", "help", "m2")
        val came = list("{}")
        assertEquals(listOf("h1"), came.getValue("alarms").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("乙", came.all().single().str("by_name"))
        run(CallActions.TOLD, """{"call": "h1"}""")
        assertEquals("seen", server.asked.last().second!!.str("state"))
        assertEquals(0, list().getValue("alarms").jsonArray.size)
        // On the way: kept without signal, and shown so.
        server.offline = true
        run(CallActions.ANSWER, """{"call": "h1", "state": "coming"}""")
        val shown = list("{}")
        assertEquals("true", shown.str("offline"))
        assertEquals("coming" to "true", shown.all().single().let { it.str("my_answer") to it.str("unsent") })
        // What the channel says is taken as it is, from the app alone.
        val heard = """{"heard": [{"id": "h1", "seq": 1, "author": "m2", "at": "2026-12-24T08:00:05Z", "call": {"kind": "help", "at": "2026-12-24T07:41:30Z", "ended_at": "2026-12-24T09:00:00Z", "ended_by": "m2", "answers": []}}]}"""
        assertEquals("false", list(heard).all().single().str("open"))
        assertFalse(run(CallActions.LIST, heard, Caller.AI) is Outcome.Done)
        calls.forget(workspace.current!!.id)
        assertEquals(0, accountsDir.listFiles()!!.count { "call" in it.name })
    }
}
