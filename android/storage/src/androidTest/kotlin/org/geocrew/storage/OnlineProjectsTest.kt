package org.geocrew.storage

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Online projects (ADR 0018): what stays on the phone while one is closed, and that it reads only through the app.
@RunWith(AndroidJUnit4::class)
class OnlineProjectsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val online = File(context.noBackupFilesDir, "online-test")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        online.deleteRecursively()
        workspace = workspaceIn()
    }

    // As the app makes it at start: the same folders each time.
    private fun workspaceIn(): Workspace {
        val ws = Workspace(Projects(File(context.filesDir, "GeoCrew-online-test").apply { deleteRecursively() }, File(context.noBackupFilesDir, "journals-online-test"), online))
        registry = ActionRegistry().apply {
            ws.actions.forEach(::register)
            AttachmentActions(ws, File(context.filesDir, "GeoCrew-online-test")).actions.forEach(::register)
        }
        return ws
    }

    private fun run(action: String, params: String = "{}"): JsonObject {
        val done = runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }
        assertTrue(done is Outcome.Done, "$action: $done")
        return done.output as? JsonObject ?: JsonObject(emptyMap())
    }

    // The code [action] fails with.
    private fun failure(action: String, params: String = "{}"): String {
        val done = runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }
        assertTrue(done is Outcome.Failed, "$action: $done")
        return done.code
    }

    @Test
    fun anOnlineProjectsDataDoesNotLeaveTheApp() {
        assertTrue(workspace.createAndOpen("不导出", "zh", online = true) is ActionResult.Done)
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        assertEquals(Workspace.ONLINE_PROJECT, failure(Workspace.EXPORT, """{"format": "kml"}"""))
        assertEquals(Workspace.ONLINE_PROJECT, failure(Workspace.EXPORT, """{"format": "geojson", "layer": "野外点"}"""))
        assertTrue(workspace.isOnline("不导出"))
    }

    @Test
    fun aSealedFileReadsBackAsItWas() {
        val file = File(context.cacheDir, "sealing-test.bin").apply { writeBytes(ByteArray(200_000) { (it * 7).toByte() }) }
        val bytes = file.readBytes()
        Sealing.seal(file)
        val sealed = File(file.path + Sealing.SUFFIX)
        assertFalse(file.exists())
        assertTrue(sealed.isFile)
        assertFalse(sealed.readBytes().toList().windowed(16, 4096).any { w -> bytes.toList().windowed(16, 4096).contains(w) }, "nothing of it shows")
        Sealing.unseal(sealed)
        assertTrue(file.readBytes().contentEquals(bytes))

        // One altered does not read.
        Sealing.seal(file)
        sealed.writeBytes(sealed.readBytes().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
        assertTrue(runCatching { Sealing.unseal(sealed) }.isFailure)
        sealed.delete()
        File(file.path + ".part").delete()
    }

    @Test
    fun aClosedOnlineProjectKeepsOnlyWhatItHasToSendSealed() {
        assertTrue(workspace.createAndOpen("在线组", "zh", online = true) is ActionResult.Done)
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val project = checkNotNull(workspace.current)
        project.data { Outbox.ensureRows(it) }
        project.link("w1")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.4, 30.6]}, "properties": {"点名": "D002"}}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        // D001 reached the team: its changes went, and a pull saw it at seq 3.
        project.data { ds ->
            val layer = project.layers.single { it.name == "野外点" }
            val fid = rows(ds, "SELECT (fid + 0) AS f FROM 野外点 WHERE 点名 = 'D001'").single()["f"]
            val uuid = rows(ds, "SELECT uuid FROM ${ProjectFormat.ROWS_TABLE} WHERE layer_id = '${layer.id}' AND fid = $fid").single()["uuid"]
            ds.sql("DELETE FROM ${ProjectFormat.OUTBOX_TABLE} WHERE row = '$uuid'")
            ds.sql("UPDATE ${ProjectFormat.ROWS_TABLE} SET seq = 3 WHERE uuid = '$uuid'")
            ds.sql("INSERT OR REPLACE INTO ${ProjectFormat.PROJECT_TABLE} (key, value) VALUES ('${ProjectFormat.PULLED_KEY}', '3')")
        }
        val folder = project.folder
        assertTrue(folder.path.startsWith(online.path), "kept in the app's own files, not the user's folder")

        run(Workspace.CLOSE)
        val left = folder.walkTopDown().filter { it.isFile }.toList()
        assertTrue(left.isNotEmpty() && left.all { Sealing.sealed(it) }, "only sealed files: $left")
        val listed = run(Workspace.LIST).getValue("projects").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "在线组" }
        assertEquals("true", listed.getValue("online").jsonPrimitive.content)
        assertFalse("features" in listed, "nothing more is told of it")

        // Opened again: only the point still to send, and the next pull starts over.
        run(Workspace.OPEN, """{"name": "在线组"}""")
        val again = checkNotNull(workspace.current)
        assertEquals(listOf("D002"), again.target("野外点").store.features().map { it.properties.getValue("点名").jsonPrimitive.content })
        again.data { ds ->
            assertTrue(rows(ds, "SELECT value FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = '${ProjectFormat.PULLED_KEY}'").isEmpty())
            assertEquals(1, rows(ds, "SELECT uuid FROM ${ProjectFormat.ROWS_TABLE}").size)
            assertTrue(Outbox.waiting(ds).isNotEmpty())
        }
    }

    @Test
    fun aClosedOnlineProjectKeepsOnlyTheFilesItHasToUpload() {
        assertTrue(workspace.createAndOpen("照片在线", "zh", online = true) is ActionResult.Done)
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val project = checkNotNull(workspace.current)
        project.data { Outbox.ensureRows(it) }
        project.link("w1")
        run(Editing.START, """{"layer": "野外点"}""")
        fun photo(name: String, color: Int): JsonObject {
            val file = File(context.cacheDir, name)
            file.outputStream().use { Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            return run(AttachmentActions.IMPORT, """{"path": "${file.path}"}""")
        }
        val sent = photo("已发出.jpg", Color.RED)
        val waiting = photo("没发出.jpg", Color.BLUE)
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001"}, "attachments": [$sent]}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.4, 30.6]}, "properties": {"点名": "D002"}, "attachments": [$waiting]}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        fun file(o: JsonObject, key: String) = o.getValue(key).jsonPrimitive.content
        val layer = project.layers.single { it.name == "野外点" }
        // D001, its photo row and its files reached the team.
        project.data { ds ->
            val fid = rows(ds, "SELECT (fid + 0) AS f FROM 野外点 WHERE 点名 = 'D001'").single()["f"]
            val uuid = rows(ds, "SELECT uuid FROM ${ProjectFormat.ROWS_TABLE} WHERE layer_id = '${layer.id}' AND fid = $fid").single()["uuid"]
            val photoRows = rows(
                ds,
                "SELECT a.uuid AS uuid FROM ${ProjectFormat.identifier(AttachmentTables.mapping(layer.id))} m " +
                    "JOIN ${AttachmentTables.TABLE} a ON a.id = m.related_id WHERE m.base_id = $fid",
            ).mapNotNull { it["uuid"] }
            assertEquals(4, rows(ds, "SELECT sha FROM ${ProjectFormat.UPLOADS_TABLE}").size, "two photos and their thumbnails to upload")
            for (row in photoRows + uuid) ds.sql("DELETE FROM ${ProjectFormat.OUTBOX_TABLE} WHERE row = '$row'")
            ds.sql("DELETE FROM ${ProjectFormat.UPLOADS_TABLE} WHERE sha IN ('${file(sent, "file")}', '${file(sent, "thumb")}')")
        }
        val folder = File(project.folder, ProjectFormat.ATTACHMENTS)

        run(Workspace.CLOSE)
        run(Workspace.OPEN, """{"name": "照片在线"}""")
        val again = checkNotNull(workspace.current)
        // The sent photo's row and files went with D001; the one still to upload stayed.
        assertEquals(
            setOf("${file(waiting, "file")}.jpg", "${file(waiting, "thumb")}.jpg"),
            folder.listFiles().orEmpty().map { it.name }.toSet(),
        )
        again.data { ds ->
            assertEquals(1, rows(ds, "SELECT uuid FROM ${AttachmentTables.TABLE}").size)
            assertEquals(2, rows(ds, "SELECT sha FROM ${ProjectFormat.UPLOADS_TABLE}").size)
        }
        val fid = again.target("野外点").store.features().single().fid
        assertEquals(file(waiting, "file"), run(AttachmentActions.LIST, """{"layer": "野外点", "fid": $fid}""").getValue("attachments").jsonArray.single().jsonObject.getValue("file").jsonPrimitive.content)
    }

    @Test
    fun onlineProjectsLeftOpenArePutAwayWhenTheAppRunsAgain() {
        assertTrue(workspace.createAndOpen("没关的", "zh", online = true) is ActionResult.Done)
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val folder = checkNotNull(workspace.current).folder
        // The app stops with it open: its file is as it was, plain.
        checkNotNull(workspace.current).close()
        assertTrue(File(folder, "没关的.gpkg").isFile)

        workspace = workspaceIn()
        run(Workspace.LIST)
        assertTrue(folder.walkTopDown().filter { it.isFile }.all { Sealing.sealed(it) })
        run(Workspace.OPEN, """{"name": "没关的"}""")
        assertEquals(listOf("野外点"), checkNotNull(workspace.current).layers.map { it.name })
    }
}
