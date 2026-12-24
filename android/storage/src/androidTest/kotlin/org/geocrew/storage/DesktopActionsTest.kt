package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.sync.Reply
import org.geocrew.core.sync.Transport
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Tokens for QGIS (protocol v1 section 17.1), and what they will not read, by the names this phone has.
@RunWith(AndroidJUnit4::class)
class DesktopActionsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-desktop")
    private val accountsDir = File(context.noBackupFilesDir, "desktop-test")
    private val asked = mutableListOf<String>()
    private var answer: (String) -> Reply = { throw IOException("no signal") }
    private lateinit var registry: ActionRegistry
    private lateinit var workspace: Workspace

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        accountsDir.deleteRecursively()
        workspace = Workspace(Projects(root, File(context.noBackupFilesDir, "journals-desktop").apply { deleteRecursively() }))
        val server = object : Transport {
            override fun send(method: String, path: String, token: String?, body: String?): Reply {
                asked += listOfNotNull(method, path.substringAfter("/w1/"), body).joinToString(" ")
                return answer(path)
            }
        }
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            DesktopActions(workspace, accountsDir, lock = this) { _, _ -> server }.actions.forEach(::register)
        }
        output(run(Workspace.CREATE, """{"name": "西山", "language": "zh"}"""))
        output(run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}"""))
        val project = workspace.current!!
        val accounts = SyncAccounts(accountsDir)
        accounts.put(project.id, SyncAccount("https://geo.example.org/", "w1", "m1", "t1"))
        accounts.putNicknames(project.id, mapOf("m1" to "甲", "m2" to "乙"))
    }

    private fun run(action: String, params: String = "{}", caller: Caller = Caller.USER): Outcome =
        runBlocking { registry.invoke(caller, action, Json.parseToJsonElement(params).jsonObject) }

    private fun output(outcome: Outcome): JsonObject {
        assertTrue(outcome is Outcome.Done, outcome.toString())
        return outcome.output as? JsonObject ?: JsonObject(emptyMap())
    }

    private fun code(outcome: Outcome) = (outcome as Outcome.Failed).code
    private fun JsonObject.str(key: String) = this[key]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.names(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun theListSaysWhoseAndWhatIsNotThere() {
        val points = workspace.current!!.layers.single { it.name == "野外点" }.id
        answer = { path ->
            if (path.endsWith("/access")) Reply(200, """{"access_version": 1, "leader": false, "permissions": {"export_data": true, "view_rows": "all", "keep_rows": "all"},
                "layers": {"$points": {"view_layer": true, "view_rows": "all", "keep_rows": "team"}, "elsewhere": {"view_rows": "all", "keep_rows": "none"}}}""")
            else Reply(200, """{"unread": ["$points", "elsewhere"], "tokens": [
                {"id": "a", "name": "办公室", "member": "m1", "created_at": "2026-12-24T01:02:03Z", "last_used_at": "2026-12-24T05:06:00Z"},
                {"id": "b", "name": "家里", "member": "m2", "created_at": "2026-12-24T01:02:03Z", "last_used_at": null}, {"id": "c", "name": "旧的", "member": "gone", "created_at": "2026-12-24T01:02:03Z", "last_used_at": null}]}""")
        }
        val o = output(run(DesktopActions.LIST))
        assertEquals("https://geo.example.org/ogc" to "true", o.str("address") to o.str("may"))
        val tokens = o.getValue("tokens").jsonArray.map { it.jsonObject }
        assertEquals(listOf("true" to null, null to "乙", null to null), tokens.map { it.str("me") to it.str("member") })
        assertEquals(listOf("2026-12-24T05:06:00Z", null, null), tokens.map { it.str("used") })
        // One this phone has not got has no name to say.
        assertEquals(Triple(listOf("野外点"), emptyList(), listOf("野外点")), Triple(o.names("own"), o.names("none"), o.names("unread")))
        // Not to the AI, a plugin or MCP either: the list has no token in it, but making one gives it out.
        assertEquals(ChatActions.USER_ONLY, code(run(DesktopActions.CREATE, """{"name": "x"}""", Caller.AI)))
        assertEquals(2, asked.size)
    }

    @Test
    fun aTokenIsMadeAndEndedAndWhatFailsSaysWhy() {
        answer = { Reply(201, """{"id": "a", "name": "办公室", "member": "m1", "created_at": "2026-12-24T01:02:03Z", "last_used_at": null, "token": "ABCDE-FGHJK"}""") }
        val made = output(run(DesktopActions.CREATE, """{"name": " 办公室 "}"""))
        assertEquals("ABCDE-FGHJK" to "https://geo.example.org/ogc", made.str("token") to made.str("address"))
        answer = { Reply(204, "") }
        output(run(DesktopActions.REVOKE, """{"id": "a"}"""))
        assertEquals(listOf("""POST ogc-tokens {"name":"办公室"}""", "DELETE ogc-tokens/a"), asked)
        // Ended already: as good as ended.
        answer = { Reply(404, """{"error": "not_found", "message": "not found"}""") }
        output(run(DesktopActions.REVOKE, """{"id": "a"}"""))
        answer = { Reply(409, """{"error": "too_many", "message": "20"}""") }
        assertEquals(DesktopActions.TOO_MANY, code(run(DesktopActions.CREATE, """{"name": "x"}""")))
        answer = { Reply(404, "404 page not found") }
        assertEquals(StatsActions.OLD_SERVER, code(run(DesktopActions.LIST)))
        // A Wi-Fi's sign-in page, whatever it says.
        for (page in listOf(Reply(403, "<html>login</html>"), Reply(200, "<html>login</html>"))) {
            answer = { page }
            assertEquals(ChatActions.OFFLINE, code(run(DesktopActions.CREATE, """{"name": "x"}""")))
        }
        answer = { throw IOException("no signal") }
        assertEquals(ChatActions.OFFLINE, code(run(DesktopActions.REVOKE, """{"id": "a"}""")))
    }
}
