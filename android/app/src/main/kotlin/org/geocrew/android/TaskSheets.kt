package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.AddTask
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.project.Shapes
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.sources.GeoJsonSource

// Tasks on the map (protocol v1 14): the flags of those still to do, the card a tap on one opens, the word that a new
// one came, and picking the place of one to give.

/** Whether this tool of the measuring kind picks the place of a task: its points are where it is. */
internal val MeasureMode.picksTask: Boolean get() = this == MeasureMode.TASK_POINT || this == MeasureMode.TASK_LINE || this == MeasureMode.TASK_AREA

/** The points a place of [mode] needs before it is one. */
internal fun pointsNeeded(mode: MeasureMode): Int = when (mode) {
    MeasureMode.TASK_LINE -> 2
    MeasureMode.TASK_AREA -> 3
    else -> 1
}

/** The place picked with [mode] as GeoJSON in longitude and latitude; null while it has too few points. */
internal fun pickedPlace(mode: MeasureMode, points: List<LatLng>): JsonObject? {
    if (points.size < pointsNeeded(mode)) return null
    fun position(p: LatLng) = buildJsonArray { add(JsonPrimitive(round7(p.longitude))); add(JsonPrimitive(round7(p.latitude))) }
    return buildJsonObject {
        when (mode) {
            MeasureMode.TASK_LINE -> { put("type", "LineString"); put("coordinates", JsonArray(points.map(::position))) }
            MeasureMode.TASK_AREA -> { put("type", "Polygon"); put("coordinates", JsonArray(listOf(JsonArray((points + points.first()).map(::position))))) }
            else -> { put("type", "Point"); put("coordinates", position(points.last())) }
        }
    }
}

/** What the measuring panel is while the place of a task is picked: a point, a line or an area, then on to the words. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskPlacePanel(mode: MeasureMode, points: List<LatLng>, onKind: (MeasureMode) -> Unit, onUndo: () -> Unit, onClose: () -> Unit, onNext: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 3.dp,
        modifier = Modifier.widthIn(max = 560.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 8.dp)) {
            Icon(Icons.Rounded.AddTask, null, modifier = Modifier.padding(top = 12.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.task_pick_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    IconButton(onClick = onUndo, enabled = points.isNotEmpty()) { Icon(Icons.AutoMirrored.Rounded.Backspace, stringResource(R.string.measure_undo)) }
                    IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) }
                }
                Text(
                    stringResource(
                        when (mode) {
                            MeasureMode.TASK_LINE -> R.string.task_pick_line
                            MeasureMode.TASK_AREA -> R.string.task_pick_area
                            else -> R.string.task_pick_point
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((kind, label) in listOf(MeasureMode.TASK_POINT to R.string.task_kind_point, MeasureMode.TASK_LINE to R.string.task_kind_line, MeasureMode.TASK_AREA to R.string.task_kind_area)) {
                        FilterChip(selected = mode == kind, onClick = { onKind(kind) }, label = { Text(stringResource(label)) })
                    }
                    Button(onClick = onNext, enabled = points.size >= pointsNeeded(mode)) { Text(stringResource(R.string.task_next)) }
                }
            }
        }
    }
}

/** The points kept when the kind of place picked changes to [to]: a point is the last tapped, a line or an area goes on from what there is. */
internal fun pointsFor(to: MeasureMode, points: List<LatLng>): List<LatLng> = if (to == MeasureMode.TASK_POINT) points.takeLast(1) else points

/**
 * The tasks on the map of [project] while it shows: read as the team's
 * realtime channel says they changed ([reminders], true to read them all
 * again), drawn, and told when a new one came. [here] is where the phone is;
 * [onGiven] runs once one given from here has gone.
 */
@Composable
internal fun TasksOnMap(
    graph: AppGraph,
    project: String,
    mapView: MapView,
    desk: TaskDesk,
    linked: Boolean,
    reminders: Channel<Boolean>,
    styleLoads: Int,
    pictures: StylePictures,
    here: Shapes.Xy?,
    snackbar: SnackbarHostState,
    onWay: (Guide) -> Unit,
    onTasks: () -> Unit,
    onGiven: () -> Unit,
) {
    val density = LocalDensity.current.density
    val context = LocalContext.current
    val now = rememberMinute()
    LaunchedEffect(linked) {
        if (!linked) return@LaunchedEffect
        // What the phone has at once, signal or not; the channel's hello brings the rest.
        desk.load(cached = true, quiet = true)
        for (again in reminders) if (again) desk.load(again = true, quiet = true) else desk.catchUp(quiet = true)
    }
    LaunchedEffect(styleLoads, desk.list, linked, now) {
        val style = mapView.awaitMap().style ?: return@LaunchedEffect
        style.getSourceAs<GeoJsonSource>(TASK_SOURCE)?.setGeoJson(taskGeoJson(if (linked) desk.tasks else emptyList(), now, pictures.on(style), density).toString())
    }

    val one = stringResource(R.string.task_news)
    val changed = stringResource(R.string.task_news_changed)
    val someone = stringResource(R.string.task_someone_left)
    val look = stringResource(R.string.task_look)
    LaunchedEffect(desk.news.map { it.text("id") to it.text("version") }) {
        val news = desk.news
        if (news.isEmpty()) return@LaunchedEffect
        val single = news.singleOrNull()
        val said = if (single != null) {
            (if (single.text("version") == "1") one else changed).format(single.text("by_name").orEmpty().ifEmpty { someone }, taskName(single, 40))
        } else {
            context.resources.getQuantityString(R.plurals.task_news_many, news.size, news.size)
        }
        val answer = snackbar.showSnackbar(said, actionLabel = look, withDismissAction = true, duration = SnackbarDuration.Long)
        // Told only once it was there to read: left before that, it is told the next time.
        desk.told()
        if (answer == SnackbarResult.ActionPerformed) if (single != null) desk.open = single.text("id") else onTasks()
    }

    val shown = desk.task(desk.open)
    if (shown != null) {
        LaunchedEffect(shown.text("id"), shown.text("version")) { desk.seen(shown) }
        AppDialog(
            onDismissRequest = { desk.open = null },
            title = { Text(stringResource(R.string.task_title)) },
            text = {
                TaskCardContent(
                    shown, desk,
                    TaskWays(
                        onGo = {
                            if (taskMine(it)?.text("step") in setOf("sent", "seen")) desk.report(it, "doing")
                            desk.open = null
                            wayToTask(project, it, here)?.let(onWay)
                        },
                        onShow = null,
                    ),
                    away = { metresTo(project, it, here) },
                    now = now,
                )
            },
            confirmButton = { TextButton(onClick = { desk.open = null }) { Text(stringResource(R.string.close)) } },
            dismissButton = { TextButton(onClick = { desk.open = null; onTasks() }) { Text(stringResource(R.string.task_title)) } },
        )
    }
    TaskDialogs(desk, handOut = !graph.isOnline(project), onGiven = onGiven)
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
