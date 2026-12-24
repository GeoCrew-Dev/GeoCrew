package org.geocrew.android

import android.Manifest
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.project.Templates
import org.maplibre.android.geometry.LatLng

/** Saving a finished track: which layer it goes into ([picking]) or a new track layer ([naming]), then its form in [layer]. */
internal class TrackSaving {
    var picking by mutableStateOf(false)
    var naming by mutableStateOf(false)
    var layer by mutableStateOf<String?>(null)

    /** A track of another project, in the way of a new one: what to do about it is asked. */
    var elsewhere by mutableStateOf<Track?>(null)

    /** The layer and values of a track whose times and heights could not be kept: whether to go without them is asked. */
    var timeless by mutableStateOf<Pair<String, JsonObject>?>(null)

    /** Whether to throw the track away is asked. */
    var discarding by mutableStateOf(false)
}

/** What recording a track says: it cannot start, it has no points to keep, another project's is being recorded. */
internal class MapTrackTexts(val failed: String, val empty: String, val notKept: String)

/**
 * The GPS track on the map of [project]: starting, going on, ending and
 * saving it. [own] is the one that goes into this project, [lines] the layers
 * it can go into. [mayRecord] tells whether the phone can record now, and asks
 * or says why when not; [askNotifications] asks for the notification a
 * recording shows, false when there is no need; [askUnrestricted] asks once to
 * run in the background unrestricted. [keepFile] puts the times and heights of a
 * track's points, as a file, into the project, and gives it as an attachment
 * for the track's line; null when it cannot.
 */
internal class MapTracks(
    private val recorder: TrackRecording,
    private val project: String,
    private val data: MapProject,
    private val edits: MapEdits,
    private val saving: TrackSaving,
    private val scope: CoroutineScope,
    private val snackbar: SnackbarHostState,
    private val own: Track?,
    private val lines: List<MapLayer>,
    private val texts: MapTrackTexts,
    private val mayRecord: () -> Boolean,
    private val askNotifications: () -> Boolean,
    private val askUnrestricted: () -> Unit,
    private val keepFile: suspend (Track) -> JsonObject?,
) {
    private fun start() {
        val id = data.id ?: return
        if (mayRecord() && !recorder.start(id, project)) data.failure = texts.failed
    }

    fun resume() {
        if (mayRecord() && !recorder.resume()) data.failure = texts.failed
    }

    /**
     * The track starts; then, the first time and unless it was answered on the permission screen, the phone asks
     * whether the app may run in the background unrestricted, for long recordings with the screen off.
     */
    fun begin() {
        start()
        if (recorder.track.value?.recording == true) askUnrestricted()
    }

    /** One track at a time: one of another project's stays until the user says what becomes of it. */
    fun request() {
        val other = recorder.track.value
        when {
            other != null && other.projectId != data.id -> saving.elsewhere = other
            other != null -> Unit
            askNotifications() -> Unit
            else -> begin()
        }
    }

    /** The track of another project comes into this one, whose map then asks which layer it goes into ([mapTracks]). */
    fun takeOver() {
        val id = data.id ?: return
        if (!recorder.handOver(id, project)) data.failure = texts.notKept
    }

    /** Ends the recording and asks where the track goes; until it is saved it stays, paused. */
    fun finish() {
        val t = own ?: return
        recorder.pause()
        if (t.points.size < 2) {
            recorder.discard()
            scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(texts.empty) }
            return
        }
        if (lines.isEmpty()) saving.naming = true else saving.picking = true
    }

    /**
     * The track as a line of [layer], like one drawn, with its times and heights in a file kept with it, unless it is to go
     * [without] them; when these cannot be kept, what to do is asked. Once the line is in, the recording is gone, and not before.
     */
    fun save(layer: String, values: JsonObject, without: Boolean = false) {
        val t = own ?: return
        scope.launch {
            val file = if (without) null else keepFile(t)
            if (file == null && !without) {
                saving.timeless = layer to values
                return@launch
            }
            edits.addShape(Drawing(layer, area = false, vertices = t.points.map { LatLng(it.latitude, it.longitude) }), values, listOfNotNull(file)) { recorder.discard() }
        }
    }

    /** A step of the track asked for as an action: as its buttons do it; null when done, else why not. */
    fun step(step: TrackStep): String? {
        val now = recorder.track.value
        val own = now?.takeIf { it.projectId == data.id }
        return when {
            data.id == null -> MapActions.NO_MAP
            now != null && own == null -> MapActions.TRACK_ELSEWHERE
            // One paused goes on; one being recorded is what was asked for.
            step == TrackStep.START -> {
                if (own == null) request() else if (!own.recording) resume()
                null
            }
            own == null -> MapActions.NO_TRACK
            step == TrackStep.PAUSE -> null.also { recorder.pause() }
            step == TrackStep.RESUME -> null.also { resume() }
            else -> null.also { finish() }
        }
    }
}

/** The line layers of [drawables] a track can go into, the track layers of [layers] first. */
internal fun trackLines(layers: List<JsonObject>, drawables: List<MapLayer>): List<MapLayer> {
    val trackIds = layers.filter { it.text("template") == Templates.TRACK.id }.mapNotNull { it.text("id") }.toSet()
    return drawables.filter { it.visible && sameKind(it.geometry, "LINESTRING") }.sortedBy { it.id !in trackIds }
}

/**
 * [MapTracks] for the map as it shows now, asking the phone for what a
 * recording needs. [free]: the map is not in the middle of something else, so
 * the notification's "end" can ask where the track goes.
 */
@Composable
internal fun mapTracks(
    graph: AppGraph,
    project: String,
    data: MapProject,
    edits: MapEdits,
    saving: TrackSaving,
    scope: CoroutineScope,
    snackbar: SnackbarHostState,
    own: Track?,
    lines: List<MapLayer>,
    free: Boolean,
    askLocation: () -> Unit,
): MapTracks {
    val context = LocalContext.current
    val texts = MapTrackTexts(
        failed = stringResource(R.string.track_failed),
        empty = stringResource(R.string.track_empty),
        notKept = stringResource(R.string.track_not_kept),
    )
    val locationOffText = stringResource(R.string.location_off)

    // A track records with location granted (asked for first) and on.
    fun mayRecord(): Boolean {
        if (!mayLocate(context)) {
            askLocation()
            return false
        }
        if (context.getSystemService(LocationManager::class.java)?.isLocationEnabled != true) {
            data.failure = locationOffText
            return false
        }
        return true
    }

    fun make(askNotifications: () -> Boolean) = MapTracks(
        graph.tracks, project, data, edits, saving, scope, snackbar, own, lines, texts,
        mayRecord = ::mayRecord,
        askNotifications = askNotifications,
        askUnrestricted = {
            if (!unrestricted(context) && !graph.settings.batteryPrompted) {
                graph.settings.markBatteryPrompted()
                askUnrestricted(context)
            }
        },
        keepFile = { keepTrackFile(context, graph, it) },
    )

    // The notification that a track records is asked for once; the track records either way.
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { make { false }.begin() }
    val tracks = make {
        val asks = mayLocate(context) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (asks) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        asks
    }

    // The notification's "end": once the map shows the track's project, and is not in the middle of something else,
    // it asks where the track goes.
    val finishing by graph.tracks.finishing.collectAsStateWithLifecycle()
    LaunchedEffect(finishing, own != null, free) {
        if (finishing && own != null && free) {
            graph.tracks.finishTaken()
            tracks.finish()
        }
    }
    return tracks
}

/** What ending a track asks: the layer it goes into or a new one ([onCreate]), its form ([onSave]), or whether to throw it away ([onDiscard]). */
@Composable
internal fun TrackSheets(
    saving: TrackSaving,
    data: MapProject,
    // What the track's project is called now; null when it is gone.
    projectNow: suspend () -> String?,
    onTakeOver: () -> Unit,
    own: Track?,
    lines: List<MapLayer>,
    handOut: Boolean,
    onCreate: (name: String) -> Unit,
    onSave: (layer: String, values: JsonObject, without: Boolean) -> Unit,
    onDiscard: () -> Unit,
) {
    if (saving.picking) {
        LayerPicker(
            title = stringResource(R.string.track_save_title),
            layers = lines,
            showRemember = false,
            onPick = { layer, _ ->
                saving.picking = false
                saving.layer = layer.name
            },
            onNew = { _ ->
                saving.picking = false
                saving.naming = true
            },
            onDismiss = { saving.picking = false },
        )
    }
    if (saving.naming) {
        NewLayerDialog(
            existing = data.layers.mapNotNull { it.text("name") },
            suggested = stringResource(R.string.layer_default_track),
            onDismiss = { saving.naming = false },
            onCreate = { name, _, _ ->
                saving.naming = false
                onCreate(name)
            },
        )
    }
    saving.layer?.let { layer ->
        if (own != null) {
            val fields = formFields(data.collections[layer])
            val values = trackValues(data.layers.firstOrNull { it.text("name") == layer }, data.collections[layer], own)
            FeatureForm(
                handOut = handOut,
                title = stringResource(R.string.track_new_in, layer),
                fields = fields,
                properties = values,
                coordinates = null,
                isNew = true,
                onDismiss = { saving.layer = null },
                onSave = { entered, _, _ ->
                    saving.layer = null
                    // Its times are not entered in the form: they come with the track.
                    val times = values.filterKeys { k -> fields.firstOrNull { it.name == k }?.type == "datetime" }
                    onSave(layer, JsonObject(times + entered), false)
                },
                onDelete = null,
            )
        }
    }
    saving.elsewhere?.let { other ->
        val now by produceState<Pair<String?, Boolean>?>(null, other.projectId) { value = projectNow().let { it to (it == null) } }
        val (found, gone) = now ?: return@let
        val name = found ?: other.projectName
        AppDialog(
            onDismissRequest = { saving.elsewhere = null },
            title = { Text(stringResource(if (gone) R.string.track_of_gone_project else R.string.track_other_project, name)) },
            text = { Text(stringResource(if (gone) R.string.track_of_gone_project_body else R.string.track_other_project_body, distanceText(other.length))) },
            confirmButton = {
                TextButton(onClick = {
                    saving.elsewhere = null
                    onTakeOver()
                }) { Text(stringResource(R.string.track_take_over)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        saving.elsewhere = null
                        saving.discarding = true
                    }) { Text(stringResource(R.string.track_discard), color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { saving.elsewhere = null }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }
    saving.timeless?.let { (layer, values) ->
        AppDialog(
            onDismissRequest = { saving.timeless = null },
            title = { Text(stringResource(R.string.track_timeless)) },
            text = { Text(stringResource(R.string.track_timeless_body)) },
            confirmButton = {
                TextButton(onClick = {
                    saving.timeless = null
                    onSave(layer, values, false)
                }) { Text(stringResource(R.string.track_try_again)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        saving.timeless = null
                        onSave(layer, values, true)
                    }) { Text(stringResource(R.string.track_line_only)) }
                    TextButton(onClick = { saving.timeless = null }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }
    if (saving.discarding) {
        DiscardTrackDialog(
            onDiscard = {
                saving.discarding = false
                onDiscard()
            },
            onDismiss = { saving.discarding = false },
        )
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
