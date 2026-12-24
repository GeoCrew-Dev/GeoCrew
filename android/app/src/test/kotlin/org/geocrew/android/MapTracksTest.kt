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
    private var lines = emptyList<MapLayer>()

    private val edits = MapEdits(
        invoke = { action, params ->
            asked += action to params
            if (action == Workspace.FEATURES) Outcome.Done(JsonObject(emptyMap())) else added
        },
        history = { false to false },
        namesShown = { NamesShown.NONE },
        sharingPosition = { false },
        data, TeamState(), SelectedState(), scope, SnackbarHostState(),
        FailureTexts(unsaved = "先保存", failed = Failures(emptyMap(), plain = ""), start = ""),
        MapEditTexts("", "", "", "", "", "", "", "", ""),
    )

    // As the map makes it anew each time the track changes.
    private val tracks
        get() = MapTracks(
            recorder, "工程", data, edits, saving, scope, SnackbarHostState(),
            own = recorder.track.value?.takeIf { it.projectId == data.id }, lines,
            MapTrackTexts(failed = "录不了", empty = "没有点", other = "正在录 %s 的"),
            mayRecord = { may },
            askNotifications = { asksNotifications },
            askUnrestricted = { background++ },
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
        assertEquals("正在录 别的工程 的", data.failure)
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

        // Not added: the track is still there. Added: gone.
        added = Outcome.Failed("unsaved", "no")
        tracks.save("轨迹", JsonObject(emptyMap()))
        assertEquals("先保存" to track.points, data.failure to recorder.track.value?.points)
        added = Outcome.Done(JsonObject(mapOf("fid" to JsonPrimitive(7))))
        tracks.save("轨迹", JsonObject(emptyMap()))
        assertNull(recorder.track.value)
    }

    @Test
    fun aTrackGoesIntoTheLinesThatShowTrackLayersFirst() {
        val layers = Json.parseToJsonElement("""{"l": [{"name": "路线", "id": "id-路线"}, {"name": "轨迹", "id": "id-轨迹", "template": "track"}]}""").jsonObject.getValue("l").jsonArray
        val drawables = listOf(layer("野外点", "POINT"), layer("路线", "LINESTRING"), layer("旧轨迹", "LINESTRING", visible = false), layer("轨迹", "LINESTRING"), layer("断层", "MULTILINESTRING"), layer("地块", "POLYGON"))
        // One of multi-part lines takes no single one, as GDAL does not put it there.
        assertEquals(listOf("轨迹", "路线"), trackLines(layers.map { it.jsonObject }, drawables).map { it.name })
    }
}
