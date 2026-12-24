package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.sync.KeyChanged
import org.geocrew.core.sync.Reply
import org.geocrew.core.sync.Transport
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// The team's server at another address (ADR 0014): taken only when it is that team's, by its key and by what it knows.
@RunWith(AndroidJUnit4::class)
class ServerMoveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-move")
    private val accountsDir = File(context.noBackupFilesDir, "move-test")
    private val accounts = SyncAccounts(accountsDir)

    // The machines there are, by address: the key each shows, and the teams it has.
    private class Machine(val key: String?, val teams: Set<String>, val geocrew: Boolean = true)
    private val machines = mutableMapOf<String, Machine>()
    private val tokens = mutableListOf<String>() // where a token was sent
    private var moved = 0
    private lateinit var registry: ActionRegistry
    private lateinit var workspace: Workspace

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        accountsDir.deleteRecursively()
        workspace = Workspace(Projects(root, File(context.noBackupFilesDir, "journals-move").apply { deleteRecursively() }))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            register(ServerMove(workspace, accountsDir, lock = this, moved = { moved++ }) { server, pin -> reach(server, pin) }.action)
        }
        runBlocking { registry.invoke(Caller.USER, Workspace.CREATE, Json.parseToJsonElement("""{"name": "北山", "language": "zh"}""").jsonObject) }
        accounts.put(workspace.current!!.id, SyncAccount(OLD, "w1", "m1", "t1", "the-key", background = true))
        accounts.put("another", SyncAccount("$OLD/", "w2", "m2", "t2", "the-key"))
        accounts.put("elsewhere", SyncAccount("https://geo.example.org", "w3", "m3", "t3", "the-key"))
        // Behind the same old address, but this one was never on the machine that moved.
        accounts.put("stranger", SyncAccount(OLD, "w4", "m4", "t4", "the-key"))
    }

    private fun reach(server: String, pin: String?) = object : Transport {
        override fun send(method: String, path: String, token: String?, body: String?): Reply {
            val m = machines[server] ?: throw IOException("nothing there")
            if (m.key != pin) throw KeyChanged(m.key ?: "a trusted one")
            token?.let { tokens += "$server $it" }
            return when {
                !m.geocrew -> Reply(404, "<html>router</html>")
                path == "/api/v1/info" -> Reply(200, """{"protocol": 1, "version": "0.2.0", "capabilities": ["sync"], "limits": {"max_push_batch": 200, "max_pull_batch": 500, "max_file_size": 1}}""")
                path.substringAfterLast("/") in m.teams -> Reply(200, """{"id": "${path.substringAfterLast("/")}", "name": "北山", "leader": "m1", "keep_lease_days": 3}""")
                else -> Reply(401, """{"error": "unauthorized", "message": ""}""")
            }
        }
    }

    private fun move(server: String, pin: String? = null, caller: Caller = Caller.USER): Outcome = runBlocking {
        registry.invoke(caller, ServerMove.MOVE, Json.parseToJsonElement("""{"server": "$server"${pin?.let { """, "pin": "$it"""" }.orEmpty()}}""").jsonObject)
    }

    private fun code(o: Outcome) = (o as Outcome.Failed).code
    private val mine get() = accounts.of(workspace.current!!.id)!!

    @Test
    fun everyProjectOnThatServerGoesAlong() {
        machines[NEW] = Machine("the-key", setOf("w1", "w2"))
        val done = move(NEW)
        assertTrue(done is Outcome.Done, done.toString())
        assertEquals(2, done.output.jsonObject.getValue("projects").jsonPrimitive.content.toInt())
        // The same member, signed in as before, and still connected in the background.
        assertEquals(SyncAccount(NEW, "w1", "m1", "t1", "the-key", background = true), mine)
        assertEquals(NEW, accounts.of("another")!!.server)
        assertEquals("https://geo.example.org", accounts.of("elsewhere")!!.server)
        assertEquals(OLD, accounts.of("stranger")!!.server)
        assertEquals(1, moved)
        assertTrue(move("https://10.0.0.9:8080", caller = Caller.AI) !is Outcome.Done, "whom the phone trusts is not the AI's to say")
    }

    @Test
    fun anotherServerIsNotTaken() {
        val before = mine
        assertEquals(SyncActions.OFFLINE, code(move(NEW)))
        machines[NEW] = Machine("another-key", setOf("w1"))
        assertEquals(SyncActions.KEY_CHANGED, code(move(NEW)))
        machines[NEW] = Machine("the-key", emptySet(), geocrew = false)
        assertEquals(ServerMove.NO_GEOCREW, code(move(NEW)))
        assertEquals(emptyList(), tokens, "the token goes to no server that is not the team's by its key, nor to one that is no GeoCrew")
        machines[NEW] = Machine("the-key", setOf("w9"))
        assertEquals(ServerMove.NOT_THE_TEAM, code(move(NEW)))
        assertEquals(before, mine)
        assertEquals(0, moved)
    }

    @Test
    fun aNewKeyIsTakenOnceTheUserCheckedIt() {
        machines[NEW] = Machine("another-key", setOf("w1"))
        assertEquals(SyncActions.KEY_CHANGED, code(move(NEW, pin = "a-key-nobody-shows")))
        val done = move(NEW, pin = "another-key")
        assertTrue(done is Outcome.Done, done.toString())
        assertEquals("another-key", mine.pin)
        assertEquals(NEW, mine.server)
    }

    private companion object {
        const val OLD = "https://192.168.1.20:8080"
        const val NEW = "https://192.168.1.77:8080"
    }
}
