package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.sync.Level
import org.geocrew.core.sync.MyAccess
import org.geocrew.core.sync.Workspace as Rules
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// What a team's project keeps on the phone while closed, by its keeping rules (protocol v1 4.9, ADR 0019).
@RunWith(AndroidJUnit4::class)
class KeepingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val online = File(context.noBackupFilesDir, "online-keep-test")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        online.deleteRecursively()
        workspace = Workspace(Projects(File(context.filesDir, "GeoCrew-keep-test").apply { deleteRecursively() }, File(context.noBackupFilesDir, "journals-keep-test"), online))
        registry = ActionRegistry().apply { workspace.actions.forEach(::register) }
    }

    private fun run(action: String, params: String = "{}"): JsonObject {
        val done = runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }
        assertTrue(done is Outcome.Done, "$action: $done")
        return done.output as? JsonObject ?: JsonObject(emptyMap())
    }

    // A team's project in the app's files with D1 made by this member, D2 and D3 by another, all sent; and D4 still to send.
    private fun teamProject(name: String): String {
        assertTrue(workspace.createAndOpen(name, "zh", online = true) is ActionResult.Done)
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val project = checkNotNull(workspace.current)
        project.data { Outbox.ensureRows(it) }
        project.link("w1")
        run(Editing.START, """{"layer": "野外点"}""")
        for ((i, point) in listOf("D1", "D2", "D3").withIndex()) {
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.${i + 1}, 30.6]}, "properties": {"点名": "$point"}}""")
        }
        run(Editing.SAVE, """{"layer": "野外点"}""")
        project.data { ds ->
            ds.sql("DELETE FROM ${ProjectFormat.OUTBOX_TABLE}")
            ds.sql("UPDATE ${ProjectFormat.ROWS_TABLE} SET owner = 'other'")
            val d1 = rows(ds, "SELECT (fid + 0) AS f FROM 野外点 WHERE 点名 = 'D1'").single()["f"]
            ds.sql("UPDATE ${ProjectFormat.ROWS_TABLE} SET owner = 'me' WHERE fid = $d1")
        }
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.9, 30.6]}, "properties": {"点名": "D4"}}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        return project.layers.single { it.name == "野外点" }.id
    }

    private fun rules(layer: String, level: Level, contact: Long = System.currentTimeMillis(), lease: Int = 3, export: Boolean = false) {
        val overall = mapOf(Rules.KEEP_ROWS to level, Rules.EXPORT_DATA to if (export) Level.ALL else Level.NONE)
        val access = MyAccess(1, false, overall, mapOf(layer to mapOf(Rules.KEEP_ROWS to level)))
        checkNotNull(workspace.current).data { Keeping.record(it, "me", access, lease, contact) }
    }

    private fun points(): Set<String> =
        checkNotNull(workspace.current).target("野外点").store.features().map { it.properties.getValue("点名").jsonPrimitive.content }.toSet()

    private fun closeAndOpen(name: String) {
        run(Workspace.CLOSE)
        run(Workspace.OPEN, """{"name": "$name"}""")
    }

    // A card's counts and picture stay, sealed, only for one that keeps rows of every layer (ADR 0018, 2026-11-29).
    @Test
    fun aCardKeepsItsPictureOnlyWhileEveryLayerKeepsRows() {
        val layer = teamProject("留卡片")
        rules(layer, Level.TEAM)
        val picture = File(context.cacheDir, "card.jpg").apply { writeBytes(byteArrayOf(-1, -40, 1, 2, 3)) }
        workspace.keepCardPicture("留卡片", picture)
        assertTrue(!picture.exists(), "the plain picture goes")
        run(Workspace.CLOSE)
        assertContentEquals(byteArrayOf(-1, -40, 1, 2, 3), workspace.cardPicture("留卡片"))
        fun card() = run(Workspace.LIST).getValue("projects").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "留卡片" }
        assertEquals("true" to "4", card()["kept"]?.jsonPrimitive?.content to card()["points"]?.jsonPrimitive?.content)
        assertTrue(File(online, "cards").listFiles().orEmpty().all { it.name.endsWith(".sealed") }, "nothing of the card plain on the phone")

        // A layer that keeps nothing: no card, and the one it had goes.
        run(Workspace.OPEN, """{"name": "留卡片"}""")
        rules(checkNotNull(workspace.current).layers.single { it.name == "野外点" }.id, Level.NONE)
        workspace.keepCardPicture("留卡片", File(context.cacheDir, "card.jpg").apply { writeBytes(byteArrayOf(9)) })
        run(Workspace.CLOSE)
        assertNull(workspace.cardPicture("留卡片"))
        assertNull(card()["kept"])
        assertNull(card()["points"])
    }

    @Test
    fun keepingOnesOwnLeavesOthersRowsBehindWhenClosed() {
        val layer = teamProject("只留自己的")
        rules(layer, Level.OWN)
        closeAndOpen("只留自己的")
        assertEquals(setOf("D1", "D4"), points(), "one's own, and what is still to send")
    }

    @Test
    fun teamKeptRowsStayUntilTheLeaseRunsOut() {
        val layer = teamProject("在队全留")
        rules(layer, Level.TEAM)
        closeAndOpen("在队全留")
        assertEquals(setOf("D1", "D2", "D3", "D4"), points())

        // Four days without the server on a three-day lease: put away to one's own.
        rules(checkNotNull(workspace.current).layers.single { it.name == "野外点" }.id, Level.TEAM, System.currentTimeMillis() - 4 * 24 * 3600_000L)
        closeAndOpen("在队全留")
        assertEquals(setOf("D1", "D4"), points())
    }

    @Test
    fun noLeaseKeepsTeamRowsHoweverLong() {
        val layer = teamProject("不收起")
        rules(layer, Level.TEAM, System.currentTimeMillis() - 40 * 24 * 3600_000L, lease = 0)
        closeAndOpen("不收起")
        assertEquals(setOf("D1", "D2", "D3", "D4"), points())
    }

    @Test
    fun leavingKeepsOnlyOnesOwnSentRows() {
        val layer = teamProject("离开")
        rules(layer, Level.TEAM)
        checkNotNull(workspace.current).prune(leaving = true)
        checkNotNull(workspace.current).data(Keeping::clear)
        // As the phone's own project now: closing keeps everything it has.
        rules(layer, Level.ALL)
        closeAndOpen("离开")
        assertEquals(setOf("D1"), points())
    }

    @Test
    fun movedOutUnderAFreeNameWhenTheNameIsTaken() {
        assertTrue(workspace.createAndOpen("同名", "zh") is ActionResult.Done)
        run(Workspace.CLOSE)
        teamProject("同名")
        checkNotNull(workspace.moveCurrent(false))
        assertEquals("同名 2", checkNotNull(workspace.current).name)
        assertTrue(!workspace.isOnline("同名 2"))
        assertEquals(setOf("D1", "D2", "D3", "D4"), points())
    }

    @Test
    fun exportGivesOnlyWhatMayStayAfterTheTeam() {
        val layer = teamProject("导出自己的")
        rules(layer, Level.TEAM)
        val refused = runBlocking { registry.invoke(Caller.USER, Workspace.EXPORT, Json.parseToJsonElement("""{"format": "geojson"}""").jsonObject) }
        assertEquals(Workspace.ONLINE_PROJECT, (refused as Outcome.Failed).code, "no export_data, no export")
        rules(layer, Level.TEAM, export = true)
        val path = run(Workspace.EXPORT, """{"format": "geojson", "layer": "野外点"}""").getValue("path").jsonPrimitive.content
        val text = File(path).readText()
        assertTrue("D1" in text && "D4" in text, "one's own, sent or not")
        assertTrue("D2" !in text && "D3" !in text, "nobody else's")
        // A whole GeoPackage holds nobody else's either, not even in the sync's own tables.
        val gpkg = File(run(Workspace.EXPORT, """{"format": "gpkg"}""").getValue("path").jsonPrimitive.content)
        org.geocrew.nativelib.VectorDataset.open(gpkg.path, update = false).use { ds ->
            assertEquals(listOf("D1", "D4"), rows(ds, "SELECT 点名 FROM 野外点 ORDER BY 点名").map { it["点名"] })
            assertTrue(rows(ds, "SELECT name FROM sqlite_master WHERE name = '${ProjectFormat.ROWS_TABLE}'").isEmpty())
        }
        assertTrue(!String(gpkg.readBytes(), Charsets.UTF_8).contains("D2"), "not in free pages either")
        // What a map on paper is drawn from says how many stay; the screen's map has them all.
        val leaving = run(Workspace.FEATURES, """{"layer": "野外点", "leaving": true}""")
        assertEquals(listOf("D1", "D4") to "2", leaving.getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }.sorted() to leaving["stays"].toString())
        assertEquals(4, run(Workspace.FEATURES, """{"layer": "野外点"}""").getValue("features").jsonArray.size)
        // The project itself still has the team's rows.
        assertEquals(setOf("D1", "D2", "D3", "D4"), points())
        rules(layer, Level.NONE, export = true)
        val none = runBlocking { registry.invoke(Caller.USER, Workspace.EXPORT, Json.parseToJsonElement("""{"format": "geojson", "layer": "野外点"}""").jsonObject) }
        assertEquals(Workspace.ONLINE_PROJECT, (none as Outcome.Failed).code, "a layer kept nowhere does not go out")
        assertEquals(Workspace.ONLINE_PROJECT, (runBlocking { registry.invoke(Caller.USER, Workspace.FEATURES, Json.parseToJsonElement("""{"layer": "野外点", "leaving": true}""").jsonObject) } as Outcome.Failed).code)
    }

    @Test
    fun aLayerKeptNowhereKeepsOnlyWhatIsStillToSend() {
        val layer = teamProject("不留")
        rules(layer, Level.NONE)
        closeAndOpen("不留")
        assertEquals(setOf("D4"), points())
    }
}
