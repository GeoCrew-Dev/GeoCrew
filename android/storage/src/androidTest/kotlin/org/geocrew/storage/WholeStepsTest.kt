package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.edit.transaction
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// A step that fails half way, running out of memory too, leaves the project's file as it was, and the next one runs.
@RunWith(AndroidJUnit4::class)
class WholeStepsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-whole")
    private val journals = File(context.noBackupFilesDir, "journals-whole")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        journals.deleteRecursively()
        workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply { workspace.actions.forEach(::register) }
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output?.jsonObject ?: JsonObject(emptyMap())

    // Every row of every table of the project's file, GeoPackage's own among them, but for the layers' spatial indexes.
    private fun contents(): Map<String, List<Map<String, String?>>> = workspace.current!!.data { ds ->
        rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'rtree%' ORDER BY name").mapNotNull { it["name"] }
            .associateWith { t -> rows(ds, "SELECT * FROM \"${t.replace("\"", "\"\"")}\"") }
    }

    @Test
    fun anErrorHalfWayLeavesTheFileAsItWasAndTheNextStepRuns() {
        run(Workspace.CREATE, """{"name": "做到一半", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        for (i in 1..3) done(run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.$i, 30.6]}, "properties": {"点名": "D00$i"}}"""))
        run(Editing.SAVE_ALL)
        val project = workspace.current!!
        val before = contents()

        val full = OutOfMemoryError("as if there were no memory left")
        val stopped = assertFailsWith<OutOfMemoryError> {
            project.data { ds ->
                ds.transaction {
                    ds.sql("DELETE FROM \"野外点\" WHERE fid > 1")
                    ds.sql("CREATE TABLE geocrew_half (id INTEGER PRIMARY KEY)")
                    ds.sql("INSERT INTO geocrew_half VALUES (1)")
                    throw full
                }
            }
        }
        assertSame(full, stopped)
        assertEquals(before, contents(), "nothing of it is in the file")

        // Through a layer's store too, as a save and a sync write.
        val store = project.target("野外点").store
        assertFailsWith<OutOfMemoryError> {
            store.transaction {
                store.delete(1)
                store.add(null, JsonObject(emptyMap()))
                throw full
            }
        }
        assertEquals(before, contents())

        // With a transaction left open, each of these would fail.
        done(run(Workspace.GROUP_CREATE, """{"name": "一组", "layers": ["野外点"]}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "岩性", "type": "string"}"""))
        done(run(Editing.START, """{"layer": "野外点"}"""))
        done(run(Editing.ADD, """{"layer": "野外点", "properties": {"点名": "D004", "岩性": "灰岩"}}"""))
        done(run(Editing.SAVE_ALL))
        val names = done(run(Workspace.FEATURES, """{"layer": "野外点"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }
        assertEquals(listOf("D001", "D002", "D003", "D004"), names)
    }
}
