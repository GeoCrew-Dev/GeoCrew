package org.geocrew.storage

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** A layer of a hundred thousand points, as docs/budgets.md has them: how long it takes to read, and how much memory it stays in. */
@RunWith(AndroidJUnit4::class)
class HundredThousandTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-many")
    private val journals = File(context.noBackupFilesDir, "journals-many")
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        journals.deleteRecursively()
        val workspace = Workspace(Projects(root, journals), room = Long.MAX_VALUE)
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            ImportActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
        }
    }

    private fun done(action: String, params: String): JsonObject =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }.let { assertIs<Outcome.Done>(it, it.toString()).output as? JsonObject ?: JsonObject(emptyMap()) }

    private fun used(): Long {
        repeat(4) { System.gc(); System.runFinalization(); Thread.sleep(50) }
        return Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
    }

    @Test
    fun aHundredThousandPointsAreReadInTimeAndTakeLittleMemory() {
        done(Workspace.CREATE, """{"name": "十万个点", "language": "zh"}""")
        val file = File(root, "${Projects.IMPORTS}/采样点.geojson").apply { parentFile!!.mkdirs() }
        file.bufferedWriter().use { out ->
            out.write("{\"type\":\"FeatureCollection\",\"features\":[")
            for (i in 0 until MANY) {
                if (i > 0) out.write(",\n")
                val (row, column) = i / 400 to i % 400
                out.write(
                    """{"type":"Feature","geometry":{"type":"Point","coordinates":[${108.7 + column * 0.0005 + 0.0001 * sin(i * 1.3)},${34.0 + row * 0.0005 + 0.0001 * sin(i * 0.7)}]},""" +
                        """"properties":{"点名":"S${100000 + i}","岩性":"${ROCKS[i % 5]}","倾向":${i * 37 % 360},"倾角":${i * 11 % 90},"铜":${i % 997 / 10.0},"描述":${if (i % 3 == 0) "\"层理清楚，节理两组\"" else "null"},"时间":"2026-12-24T08:${10 + i % 50}:00"}}""",
                )
            }
            out.write("]}")
        }
        var from = System.nanoTime()
        fun lap() = ((System.nanoTime() - from) / 1_000_000).also { from = System.nanoTime() }
        done(ImportActions.IMPORT, """{"path": "${file.path}"}""")
        val import = lap()
        val before = used()
        from = System.nanoTime()
        val layer = done(Workspace.FEATURES, """{"layer": "采样点", "srs": "EPSG:4490", "filtered": true}""")
        val read = lap()
        val each = (used() - before) / MANY
        Log.i(TAG, "layer.features of $MANY points: import $import ms, read $read ms, $each bytes each in memory")
        // One point changed: the rest is not read from the file again.
        val fid = layer.getValue("features").jsonArray[MANY / 2].jsonObject.getValue("id")
        done(Editing.START, """{"layer": "采样点"}""")
        from = System.nanoTime()
        done(Editing.VALUES, """{"layer": "采样点", "fid": $fid, "values": {"岩性": "花岗岩"}}""")
        val again = done(Workspace.FEATURES, """{"layer": "采样点", "srs": "EPSG:4490", "filtered": true}""")
        val changed = lap()
        Log.i(TAG, "one point changed and layer.features again: $changed ms")
        assertEquals("花岗岩", again.getValue("features").jsonArray[MANY / 2].jsonObject.getValue("properties").jsonObject.getValue("岩性").jsonPrimitive.content)
        assertTrue(changed < read / 2, "$changed ms after one point, $read ms the first time")
        val features = layer.getValue("features").jsonArray
        assertEquals(MANY, features.size)
        val last = features[MANY - 1].jsonObject
        assertEquals("S199999", last.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content)
        assertEquals("100000", last.getValue("id").jsonPrimitive.content)
        // It was 2360 before they were packed ([Packer]): 230 MB, of the 500 a phone is to get by with.
        assertTrue(each < MOST_BYTES, "$each bytes for each point")
    }

    private companion object {
        const val MANY = 100_000
        const val MOST_BYTES = 700
        const val TAG = "GeoCrewSpeed"
        val ROCKS = listOf("花岗岩", "片麻岩", "灰岩", "砂岩", "页岩")
    }
}
