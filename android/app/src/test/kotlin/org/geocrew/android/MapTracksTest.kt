package org.geocrew.android

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.graphics.Color
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test

// The track's buttons and the same steps asked for as actions, with a recorder that only keeps what it was told.
class MapTracksTest {
    private class Recorder : TrackRecording {
        override val track = MutableStateFlow<Track?>(null)
        var starts = true

        override fun start(projectId: String, projectName: String): Boolean {
            if (starts) track.value = Track(projectId, projectName, 0, emptyList(), 0.0, recording = true)
            return starts
        }

        override fun pause() {
            track.value = track.value?.copy(recording = false)
        }

        override fun resume(): Boolean {
            if (starts) track.value = track.value?.copy(recording = true)
            return starts
        }

        override fun discard() {
            track.value = null
        }

        override fun handOver(projectId: String, projectName: String): Boolean {
            track.value = track.value?.copy(projectId = projectId, projectName = projectName, recording = false)
            return starts
        }
    }

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val asked = ArrayList<Pair<String, JsonObject>>()
    private var added: Outcome = Outcome.Done(JsonObject(mapOf("fid" to JsonPrimitive(7))))
    private val recorder = Recorder()
    private val saving = TrackSaving()
    private val data = MapProject().apply { id = "p1" }
    private var may = true
    private var asksNotifications = false
    private var background = 0
    private var kept: org.geocrew.core.project.tracks.RecordedTrack? = null
    private var file: JsonObject? = JsonObject(mapOf("file" to JsonPrimitive("ab")))
    private var lines = emptyList<MapLayer>()

    private val edits = MapEdits(
        invoke = { action, params ->
            asked += action to params
            if (action == Workspace.FEATURES) Outcome.Done(JsonObject(emptyMap())) else added
        },
        history = { false to false },
        editorsShown = { false },
        sharingPosition = { false },
        data, TeamState(), SelectedState(), scope, SnackbarHostState(),
        FailureTexts(unsaved = "先保存", failed = Failures(emptyMap(), plain = ""), start = ""),
        MapEditTexts("", "", "", "", "", "", "", ""),
    )

    // As the map makes it anew each time the track changes.
    private val tracks
        get() = MapTracks(
            recorder, "工程", data, edits, saving, scope, SnackbarHostState(),
            own = recorder.track.value?.takeIf { it.projectId == data.id }, lines,
            MapTrackTexts(failed = "录不了", empty = "没有点", notKept = "没存上"),
            mayRecord = { may },
            askNotifications = { asksNotifications },
            askUnrestricted = { background++ },
            keepFile = { track -> track.recorded("x").let { kept = it }; file },
        )

    private fun points(n: Int) = (0 until n).map { TrackPoint(110.0 + it * 0.001, 30.0, null, null, it * 1000L) }

    private fun layer(name: String, geometry: String, visible: Boolean = true) = MapLayer(name, "id-$name", Color.Red, 0, visible, geometry)

    @After
    fun stop() = scope.cancel()

    @Test
    fun aTrackStartsOnceThePhoneMayRecordAndOnlyThenAsksAboutTheBackground() {
        may = false
        tracks.request()
        assertEquals(null to 0, recorder.track.value to background)
        may = true
        asksNotifications = true
        tracks.request() // starts once that is answered
        assertNull(recorder.track.value)
        recorder.starts = false
        tracks.begin()
        assertEquals("录不了" to 0, data.failure to background)
        recorder.starts = true
        tracks.begin()
        assertEquals("p1" to true, recorder.track.value?.let { it.projectId to it.recording })
        assertEquals(1, background)
    }

    @Test
    fun theStepsAskedForAsActionsDoAsTheButtons() {
        data.id = null
        assertEquals(MapActions.NO_MAP, tracks.step(TrackStep.START))
        data.id = "p1"
        for (step in listOf(TrackStep.PAUSE, TrackStep.RESUME, TrackStep.FINISH)) assertEquals(MapActions.NO_TRACK, tracks.step(step))
        recorder.track.value = Track("p2", "别的工程", 0, points(3), 0.0, recording = true)
        for (step in TrackStep.entries) assertEquals(MapActions.TRACK_ELSEWHERE, tracks.step(step))
        assertEquals(true, recorder.track.value?.recording, "another project's goes on")
        tracks.request()
        assertEquals("别的工程", saving.elsewhere?.projectName)
        // Whatever became of its project, it can be brought into this one, and is then ended as this one's own.
        tracks.takeOver()
        assertEquals("p1" to false, recorder.track.value?.let { it.projectId to it.recording })
        recorder.track.value = null
        fun recording(step: TrackStep): Boolean? {
            assertNull(tracks.step(step))
            return recorder.track.value?.recording
        }
        assertEquals(listOf(true, true, false, true, false, true), listOf(TrackStep.START, TrackStep.START, TrackStep.PAUSE, TrackStep.RESUME, TrackStep.PAUSE, TrackStep.START).map(::recording))
    }

    @Test
    fun anEndedTrackIsKeptPausedUntilItIsSavedAndOneOfNoLengthGoes() {
        recorder.track.value = Track("p1", "工程", 0, points(1), 0.0, recording = true)
        tracks.finish()
        assertNull(recorder.track.value)
        assertEquals(false to false, saving.picking to saving.naming)

        val track = Track("p1", "工程", 0, points(3), 0.0, recording = true)
        recorder.track.value = track
        tracks.finish()
        assertEquals(track.copy(recording = false), recorder.track.value)
        assertEquals(false to true, saving.picking to saving.naming) // no line layer: a new one
        saving.naming = false
        lines = listOf(layer("轨迹", "LINESTRING"))
        tracks.finish()
        assertEquals(true to false, saving.picking to saving.naming)

        // Its times and heights cannot be kept (the phone is full, say): what to do is asked, and nothing is lost.
        file = null
        asked.clear()
        tracks.save("轨迹", JsonObject(emptyMap()))
        assertEquals("轨迹" to track.points, saving.timeless?.first to recorder.track.value?.points)
        assertEquals(emptyList(), asked)
        assertEquals(track.points.map { it.time }, kept!!.parts.single().map { it.time })
        file = JsonObject(mapOf("file" to JsonPrimitive("ab")))
        // Not added: the track is still there. Added: gone.
        added = Outcome.Failed("unsaved", "no")
        tracks.save("轨迹", JsonObject(emptyMap()))
        assertEquals("先保存" to track.points, data.failure to recorder.track.value?.points)
        added = Outcome.Done(JsonObject(mapOf("fid" to JsonPrimitive(7))))
        tracks.save("轨迹", JsonObject(emptyMap()))
        assertNull(recorder.track.value)
        // Or it goes in without them.
        recorder.track.value = track
        file = null
        asked.clear()
        tracks.save("轨迹", JsonObject(emptyMap()), without = true)
        assertNull(recorder.track.value)
        assertEquals(null, asked.last { it.first == org.geocrew.core.edit.Editing.ADD }.second["attachments"])
        recorder.track.value = null
        file = JsonObject(mapOf("file" to JsonPrimitive("ab")))
        recorder.track.value = track
        tracks.save("轨迹", JsonObject(emptyMap()))
        assertEquals("ab", (asked.last { it.first == org.geocrew.core.edit.Editing.ADD }.second.getValue("attachments").jsonArray.single().jsonObject["file"] as JsonPrimitive).content)
    }

    @Test
    fun aPauseBeginsANewPart() {
        val points = points(4).mapIndexed { i, p -> p.copy(first = i == 2) }
        val parts = Track("p1", "工程", 0, points, 0.0, recording = false).recorded(null).parts
        assertEquals(listOf(2, 2), parts.map { it.size })
    }

    @Test
    fun aTrackGoesIntoTheLinesThatShowTrackLayersFirst() {
        val layers = Json.parseToJsonElement("""{"l": [{"name": "路线", "id": "id-路线"}, {"name": "轨迹", "id": "id-轨迹", "template": "track"}]}""").jsonObject.getValue("l").jsonArray
        val drawables = listOf(layer("野外点", "POINT"), layer("路线", "LINESTRING"), layer("旧轨迹", "LINESTRING", visible = false), layer("轨迹", "LINESTRING"), layer("断层", "MULTILINESTRING"), layer("地块", "POLYGON"))
        // One of multi-part lines takes no single one, as GDAL does not put it there.
        assertEquals(listOf("轨迹", "路线"), trackLines(layers.map { it.jsonObject }, drawables).map { it.name })
    }
}
