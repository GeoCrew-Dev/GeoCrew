package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertNull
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
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.sync.Level
import org.geocrew.core.sync.MyAccess
import org.geocrew.core.sync.Reply
import org.geocrew.core.sync.Transport
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Reviews (protocol v1 section 15) of features on the phone: D1 is the user's (m1), D2 and D3 another's (m2), D4 still to be sent.
@RunWith(AndroidJUnit4::class)
class ReviewActionsTest {
    // A server that keeps the reviews by row, two of them to a page.
    private class FakeServer : Transport {
        var offline = false
        var old = false
        val refuse = HashMap<String, String>() // why, by row
        var layers = listOf<String>()
        val reviews = LinkedHashMap<String, Pair<Int, String>>()
        val asked = mutableListOf<Pair<String, String?>>()
        var page: Reply? = null // what answers in the server's place
        private var seq = 0

        fun put(layer: String, row: String, state: String, verdict: String = state, note: String = "", by: String = "m2") {
            reviews.remove(row)
            reviews[row] = ++seq to """{"layer": "$layer", "row": "$row", "seq": $seq, "state": "$state", "verdict": {"state": "$verdict", "note": "$note", "by": "$by", "at": "2026-12-24T08:00:00Z"}}"""
        }

        override fun send(method: String, path: String, token: String?, body: String?): Reply {
            if (offline) throw IOException("no signal")
            asked += "$method ${path.substringAfter("/w1/")}" to body
            page?.let { return it }
            if (old) return Reply(404, "404 page not found")
            val o = body?.let { Json.parseToJsonElement(it).jsonObject }
            fun all() = layers.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }
            if (method == "PUT") {
                val layer = path.substringAfterLast("/")
                layers = if (o!!.getValue("on").jsonPrimitive.content == "true") layers + layer else layers - layer
                return Reply(200, """{"layers": ${all()}}""")
            }
            if (method == "GET") {
                val after = path.substringAfter("after=").toInt()
                val later = reviews.values.filter { it.first > after }
                val page = later.take(2)
                return Reply(200, """{"layers": ${all()}, "reviews": [${page.joinToString { it.second }}], "seq": ${page.lastOrNull()?.first ?: maxOf(after, seq)}, "more": ${later.size > 2}}""")
            }
            val rows = o!!.getValue("rows").jsonArray.map { r -> r.jsonObject.let { it.getValue("layer").jsonPrimitive.content to it.getValue("row").jsonPrimitive.content } }
            val (no, yes) = rows.partition { it.second in refuse }
            for ((layer, row) in yes) put(layer, row, o.getValue("state").jsonPrimitive.content, note = o["note"]?.jsonPrimitive?.content.orEmpty(), by = "m1")
            return Reply(200, """{"reviews": [${yes.joinToString { reviews.getValue(it.second).second }}], "refused": [${no.joinToString { """{"layer": "${it.first}", "row": "${it.second}", "error": "${refuse[it.second]}"}""" }}], "seq": $seq}""")
        }
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-reviews")
    private val accountsDir = File(context.noBackupFilesDir, "reviews-test")
    private val server = FakeServer()
    private lateinit var registry: ActionRegistry
    private lateinit var workspace: Workspace
    private lateinit var layer: String
    private lateinit var rows: Map<String, String> // row id by name
    private lateinit var fids: Map<String, Long>

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        accountsDir.deleteRecursively()
        workspace = Workspace(Projects(root, File(context.noBackupFilesDir, "journals-reviews").apply { deleteRecursively() }))
        registry = ActionRegistry()
        workspace.actions.forEach(registry::register)
        ReviewActions(workspace, accountsDir, lock = registry) { _, _ -> server }.actions.forEach(registry::register)
        output(run(Workspace.CREATE, """{"name": "审核", "language": "zh"}"""))
        output(run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}"""))
        val project = workspace.current!!
        val accounts = SyncAccounts(accountsDir)
        accounts.put(project.id, SyncAccount("https://fake", "w1", "m1", "t1"))
        accounts.putNicknames(project.id, mapOf("m1" to "甲", "m2" to "乙"))
        project.data { Outbox.ensureRows(it) }
        project.link("w1")
        output(run(Editing.START, """{"layer": "野外点"}"""))
        for (name in listOf("D1", "D2", "D3")) add(name)
        output(run(Editing.SAVE, """{"layer": "野外点"}"""))
        project.data { ds ->
            ds.sql("DELETE FROM ${ProjectFormat.OUTBOX_TABLE}")
            ds.sql("UPDATE ${ProjectFormat.ROWS_TABLE} SET owner = 'm2', seq = 7")
            ds.sql("INSERT OR REPLACE INTO ${ProjectFormat.PROJECT_TABLE} (key, value) VALUES ('${ProjectFormat.PULLED_KEY}', '41')")
        }
        fids = names()
        project.data { it.sql("UPDATE ${ProjectFormat.ROWS_TABLE} SET owner = 'm1' WHERE fid = ${fids["D1"]}") }
        add("D4")
        output(run(Editing.SAVE, """{"layer": "野外点"}"""))
        fids = names()
        layer = project.layers.single { it.name == "野外点" }.id
        rows = fids.mapValues { project.rowId(layer, it.value)!! }
    }

    private fun names(): Map<String, Long> = workspace.current!!.data { ds -> rows(ds, "SELECT (fid + 0) AS f, 点名 AS n FROM 野外点").associate { it["n"]!! to it["f"]!!.toLong() } }

    private fun add(name: String) = output(run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.1, 30.6]}, "properties": {"点名": "$name"}}"""))

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun output(outcome: Outcome): JsonObject {
        assertTrue(outcome is Outcome.Done, outcome.toString())
        return outcome.output as? JsonObject ?: JsonObject(emptyMap())
    }

    private fun code(outcome: Outcome) = (outcome as Outcome.Failed).code
    private fun JsonObject.str(key: String) = this[key]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.all(key: String) = getValue(key).jsonArray.map { it.jsonObject }
    private fun list(params: String = "{}") = output(run(ReviewActions.LIST, params))
    private fun mark(state: String, vararg names: String, note: String = "") =
        run(ReviewActions.MARK, """{"state": "$state", "note": "$note", "features": [${names.joinToString { """{"layer": "野外点", "fid": ${fids[it] ?: 999}}""" }}]}""")

    @Test
    fun whoCollectedAFeatureSeesWhatIsMissing() {
        assertEquals(emptyList(), list().all("layers"), "no layer is under review")
        server.layers = listOf(layer)
        server.put(layer, rows.getValue("D1"), "returned", note = "缺产状")
        server.put(layer, rows.getValue("D2"), "returned", note = "照片糊了")
        server.put(layer, rows.getValue("D3"), "passed")
        val l = list()
        val counts = l.all("layers").single()
        assertEquals(listOf("野外点", "1", "1", "2"), listOf("layer", "pending", "passed", "returned").map { counts.str(it) }, "D4 is not reviewed yet; read over two pages")
        assertEquals("1", l.str("mine_returned"))
        assertEquals(listOf("D1" to "true", "D2" to "false"), l.all("features").map { it.str("name") to it.str("mine") })
        assertEquals(listOf("缺产状", "乙"), l.all("features")[0].let { listOf(it.str("note"), it.str("by_name")) })
        assertEquals("乙", l.all("features")[1].str("collector"))
        assertEquals(2, l.all("returned").size)
        // Without signal: what was read, and that it may be old.
        server.offline = true
        assertEquals("true" to 2, list().let { it.str("offline") to it.all("features").size })
        server.offline = false
        server.page = Reply(302, "<html>请先登录</html>")
        assertEquals("true" to 2, list().let { it.str("offline") to it.all("features").size })
        assertEquals(ChatActions.OFFLINE, code(mark("passed", "D3")))
        server.page = null
        val one = output(run(ReviewActions.FEATURE, """{"layer": "野外点", "fid": ${fids["D1"]}}"""))
        assertEquals("true" to "缺产状", one.str("under_review") to one.getValue("feature").jsonObject.str("note"))
        assertEquals("true", output(run(ReviewActions.FEATURE, """{"layer": "野外点", "fid": ${fids["D4"]}}""")).getValue("feature").jsonObject.str("unsent"))
        // D1 put right: to be looked at again, with what was said before.
        server.offline = false
        server.put(layer, rows.getValue("D1"), "pending", verdict = "returned", note = "缺产状")
        assertEquals(listOf("D1" to "returned", "D4" to null), list("""{"state": "pending"}""").all("features").map { it.str("name") to it.str("before") })
        assertEquals("GET reviews?after=3", server.asked.last().first, "only what changed since")
    }

    @Test
    fun aReviewerPassesAndReturnsWhatTheySee() {
        server.layers = listOf(layer)
        list()
        assertEquals(ReviewActions.NO_REASON, code(mark("returned", "D2", note = "  ")))
        server.refuse[rows.getValue("D3")] = ReviewActions.CHANGED
        val r = output(mark("returned", "D2", "D3", "nosuch", note = "缺产状"))
        assertEquals("1", r.str("marked"))
        assertEquals(setOf(fids["D3"].toString() to "changed", "999" to "unsent"), r.all("refused").map { it.str("fid") to it.str("error") }.toSet())
        assertTrue(""""base_seq":41""" in server.asked.last().second!!, "as the phone had it: what changed since is refused")
        assertEquals(listOf("D2" to "true"), list("""{"cached": true}""").all("features").map { it.str("name") to it.str("by_me") })
        output(mark("passed", "D2"))
        assertEquals("1", list("""{"cached": true}""").all("layers").single().str("passed"))
        server.offline = true
        assertEquals(ChatActions.OFFLINE, code(mark("passed", "D3")))
    }

    @Test
    fun whatIsReviewedIsWhatWasLookedAt() {
        server.layers = listOf(layer)
        val seen = output(run(ReviewActions.FEATURE, """{"layer": "野外点", "fid": ${fids["D2"]}}""")).str("seq")
        assertEquals("41", seen)
        // A teammate's change came in while the form was open.
        workspace.current!!.data { it.sql("UPDATE ${ProjectFormat.PROJECT_TABLE} SET value = '45' WHERE key = '${ProjectFormat.PULLED_KEY}'") }
        fun base() = Regex("\"base_seq\":(\\d+)").find(server.asked.last().second!!)!!.groupValues[1]
        output(run(ReviewActions.MARK, """{"state": "passed", "seen": $seen, "features": [{"layer": "野外点", "fid": ${fids["D2"]}}]}"""))
        assertEquals("41", base(), "the server refuses it, not passes what nobody looked at")
        assertEquals("45", list().str("seq"))
        output(run(ReviewActions.MARK, """{"state": "passed", "seen": 999, "features": [{"layer": "野外点", "fid": ${fids["D2"]}}]}"""))
        assertEquals("45", base())
        // One with a change of the reviewer's own still here: the team has it as it was, and is not asked.
        val asked = server.asked.size
        val r = output(mark("passed", "D4"))
        assertEquals(listOf("0", ReviewActions.UNSENT), listOf(r.str("marked"), r.all("refused").single().str("error")))
        assertEquals(asked, server.asked.size)
    }

    @Test
    fun onlyTheLeaderPutsALayerUnderReview() {
        val accounts = SyncAccounts(accountsDir)
        val id = workspace.current!!.id
        accounts.putTeam(id, Team("m2", archived = false, access = MyAccess(1, false, mapOf("review" to Level.ALL), emptyMap())))
        assertEquals("true" to "false", list().let { it.str("can_review") to it.str("can_set") })
        accounts.putTeam(id, Team("m2", archived = false, access = MyAccess(1, false, emptyMap(), emptyMap())))
        assertEquals("false", list().str("can_review"))
        accounts.putTeam(id, Team("m1", archived = false))
        assertEquals("true" to "true", list().let { it.str("can_review") to it.str("can_set") })
        assertEquals("true", output(run(ReviewActions.LAYER, """{"layer": "野外点", "on": true}""")).str("on"))
        assertEquals("4", list("""{"cached": true}""").all("layers").single().str("pending"))
        // Off again: nothing is marked any more, on the map or in the list.
        output(mark("returned", "D2", note = "x"))
        output(run(ReviewActions.LAYER, """{"layer": "野外点", "on": false}"""))
        assertEquals(0 to 0, list().let { it.all("features").size to it.all("returned").size })
    }

    @Test
    fun aDeletedFeatureIsNotListedAndReadingAnewDropsWhatIsHidden() {
        server.layers = listOf(layer)
        server.put(layer, rows.getValue("D1"), "returned", note = "a")
        server.put(layer, rows.getValue("D2"), "returned", note = "b")
        assertEquals(2, list().all("features").size)
        output(run(Editing.DELETE, """{"layer": "野外点", "fids": [${fids["D2"]}]}"""))
        output(run(Editing.SAVE, """{"layer": "野外点"}"""))
        assertEquals(listOf("D1"), list().all("features").map { it.str("name") })
        // The user may not see it any more: gone when read anew.
        server.reviews.remove(rows.getValue("D1"))
        assertEquals(1, list().all("features").size)
        assertEquals(0, list("""{"again": true}""").all("features").size)
    }

    @Test
    fun anOlderServerHasNone() {
        server.old = true
        assertEquals(ReviewActions.OLD_SERVER, code(run(ReviewActions.LIST)))
        assertNull(server.asked.last().second)
    }
}
