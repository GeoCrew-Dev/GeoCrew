package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.tracks.RecordedTrack
import org.geocrew.core.project.tracks.TrackGpx
import org.geocrew.core.project.tracks.TrackSpot
import org.geocrew.core.project.tracks.TrackStats
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** A recorded track goes out as GPX with its times and heights, also from a layer in a projected CRS, and as before when its file is missing or broken. */
@RunWith(AndroidJUnit4::class)
class TrackExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-tracks")
    private lateinit var registry: ActionRegistry
    private lateinit var workspace: Workspace

    private val track = RecordedTrack(
        "早上", listOf(
            List(3) { TrackSpot(114.3 + it * 1e-3, 30.6, 120.5 + it, 4.0, 1_800_000_000_000L + it * 10_000L) },
            List(2) { TrackSpot(114.31 + it * 1e-3, 30.6, null, 4.0, 1_800_000_600_000L + it * 10_000L) },
        ),
    )

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        workspace = Workspace(Projects(root, File(context.noBackupFilesDir, "journals-tracks").apply { deleteRecursively() }))
        registry = ActionRegistry().apply { (workspace.actions + AttachmentActions(workspace, root).actions).forEach(::register) }
        run(Workspace.CREATE, """{"name": "轨", "language": "zh"}""")
    }

    private fun run(action: String, params: String = "{}"): JsonObject {
        val done = runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }
        assertTrue(done is Outcome.Done, "$action $params: $done")
        return done.output as? JsonObject ?: JsonObject(emptyMap())
    }

    // The track as a line of [layer] at [coordinates], with its file.
    private fun add(layer: String, coordinates: String) {
        val file = File(context.cacheDir, "track-in").apply { writeText(java.io.StringWriter().also { TrackGpx.write(it, track) }.toString()) }
        val attachment = run(AttachmentActions.IMPORT, """{"path": "${file.path}", "name": "轨迹.gpx", "type": "${TrackGpx.TYPE}"}""")
        assertTrue(attachment.getValue("path").jsonPrimitive.content.endsWith(".gpx"), "other apps know it by its extension")
        run(Editing.START, """{"layer": "$layer"}""")
        run(Editing.ADD, """{"layer": "$layer", "geometry": {"type": "LineString", "coordinates": $coordinates}, "properties": {"名称": "T1"}, "attachments": [$attachment]}""")
        run(Editing.SAVE_ALL)
    }

    private val degrees = "[[114.3, 30.6], [114.301, 30.6], [114.302, 30.6], [114.31, 30.6], [114.311, 30.6]]"

    private fun exported(layer: String): File = File(run(Workspace.EXPORT, """{"format": "gpx", "layer": "$layer"}""").getValue("path").jsonPrimitive.content)

    @Test
    fun aTrackGoesOutWithItsTimesAndItsPause() {
        run(Workspace.LAYER_CREATE, """{"name": "轨迹", "language": "zh", "template": "track"}""")
        add("轨迹", degrees)
        val out = exported("轨迹").inputStream().use { TrackGpx.read(it) }.single()
        assertEquals("T1", out.name)
        assertEquals(track.parts.map { part -> part.map { it.time to it.height } }, out.parts.map { part -> part.map { it.time to it.height } })
        assertEquals(TrackStats.of(track).recorded, TrackStats.of(out).recorded)

        // In a layer of its own CRS (three-degree zone 38 of CGCS2000), whose way there and back is not to the last digit.
        run(Workspace.LAYER_CREATE, """{"name": "高斯", "language": "zh", "template": "track", "srs": "EPSG:4526"}""")
        val moved = Crs.transform(listOf(Json.parseToJsonElement("""{"type": "LineString", "coordinates": $degrees}""").jsonObject), Crs.LONGITUDE_LATITUDE, "EPSG:4526").single()!!
        add("高斯", moved.getValue("coordinates").toString())
        assertEquals(track.parts.map { part -> part.map { it.time } }, exported("高斯").inputStream().use { TrackGpx.read(it) }.single().parts.map { part -> part.map { it.time } })
    }

    @Test
    fun withoutItsFileOrWithABrokenOneTheLineStillGoesOut() {
        run(Workspace.LAYER_CREATE, """{"name": "轨迹", "language": "zh", "template": "track"}""")
        add("轨迹", degrees)
        val kept = workspace.current!!.attachments.listFiles()!!.single()
        kept.writeText("not a track")
        assertEquals(5, exported("轨迹").inputStream().use { TrackGpx.read(it) }.single().parts.single().size)
        assertTrue(kept.delete())
        assertTrue("<time>" !in exported("轨迹").readText())
    }
}
