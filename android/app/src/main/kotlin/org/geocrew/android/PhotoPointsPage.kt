package org.geocrew.android

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.tracks.PhotoPlace
import org.geocrew.core.project.tracks.PhotoTracks
import org.geocrew.core.project.tracks.TrackGpx

/**
 * A batch of photos made points ([PhotoPoints]): picks the photos, the layer
 * and, for those without a position of their own, the tracks to look them up
 * in; every photo says where it goes or why it goes nowhere. [onMap] shows the
 * points on the map first, [onSave] puts those of the photos ticked in.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PhotoPointsPage(
    graph: AppGraph,
    state: PhotoPoints,
    layers: List<MapLayer>,
    track: Track?,
    nameOf: (layer: String, fid: Long) -> String?,
    // The first number the points get in a layer; null when its points have no names.
    firstOf: (layer: String) -> String?,
    // Whether there are layers for points that do not show, and so are not listed.
    hidden: Boolean,
    onNewLayer: () -> Unit,
    onMap: () -> Unit,
    onSave: (List<PhotoFate>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dropping by remember { mutableStateOf(false) }
    var looking by remember { mutableStateOf(false) }
    val texts = syncTexts()
    val missing = stringResource(R.string.attachment_missing)

    fun add(uris: List<Uri>) = scope.launch {
        looking = true
        val had = state.photos.map { it.id }.toSet()
        val new = withContext(Dispatchers.IO) { uris.distinct().filter { it.toString() !in had }.map { photoFile(context, it) } }
        state.photos += new
        looking = false
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) add(it) }
    val pickTrack = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val name = withContext(Dispatchers.IO) { photoFile(context, uri).name }
            val read = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(uri)?.use { TrackGpx.read(it) } }.getOrNull() }.orEmpty()
            val source = TrackSource(UUID.randomUUID().toString(), name, read = read)
            state.tracks = state.tracks.orEmpty() + source
            state.using += source.id
        }
    }
    fun close() {
        if (state.kept != null) return
        if (state.photos.isEmpty()) onDismiss() else dropping = true
    }

    // What the photos say, a few at a time as they are read; again for the rest after the page was made anew.
    LaunchedEffect(state.photos) {
        for (some in state.photos.filter { it.id !in state.read }.chunked(10)) {
            val read = withContext(Dispatchers.IO) { some.map { it.id to photoInfo(context, it) } }
            state.read.putAll(read)
        }
    }
    LaunchedEffect(Unit) { if (state.tracks == null) state.tracks = projectTracks(context, graph, track, nameOf) }
    LaunchedEffect(state.using, state.tracks) {
        for (source in state.tracks.orEmpty().filter { it.id in state.using && it.id !in state.lines }) {
            state.lines[source.id] = readTracks(source) { fetchAttachment(graph, texts, missing, it) }
        }
    }
    // Those the layer has already stay out, unless ticked again.
    LaunchedEffect(state.layer, state.photos) {
        val there = state.layer?.let { attachedAlready(graph, it, state.photos) }.orEmpty()
        state.left = state.left - (state.there - there) + (there - state.there)
        state.there = there
    }

    val line = remember(state.using, state.lines.toMap()) { state.line() }
    val fates = state.fates(line)
    val going = fates.filter { it.goes }
    val lost = fates.any { it.info != null && !it.info.placed }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false)) {
        BarsOverSurface()
        Scaffold(
            modifier = Modifier.imePadding(),
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.photos_title)) },
                    navigationIcon = { IconButton(onClick = ::close) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) } },
                    actions = { HelpButton(Help.PHOTOS) },
                )
            },
            bottomBar = {
                if (state.photos.isNotEmpty()) Surface(tonalElevation = 3.dp) {
                    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        val kept = state.kept
                        if (kept != null) {
                            Text(stringResource(R.string.photos_keeping, kept, going.size))
                            LinearProgressIndicator(progress = { kept.toFloat() / going.size.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                        } else {
                            if (state.layer == null) Text(stringResource(R.string.photos_pick_layer_first), style = MaterialTheme.typography.bodySmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(onClick = onMap, enabled = going.isNotEmpty() && state.behind != null) { Text(stringResource(R.string.photos_on_map)) }
                                Button(onClick = { onSave(going) }, enabled = going.isNotEmpty() && state.layer != null && state.behind != null) {
                                    Text(pluralStringResource(R.plurals.photos_save, going.size, going.size))
                                }
                            }
                        }
                    }
                }
            },
        ) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.photos.isEmpty()) Text(stringResource(R.string.photos_about), Modifier.padding(top = 8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            val stood = graph.photoPicker
                            Button(onClick = { if (stood != null) add(stood()) else pick.launch(arrayOf("image/*")) }, enabled = !looking && state.kept == null) {
                                Icon(Icons.Rounded.PhotoCamera, null, Modifier.padding(end = 8.dp))
                                Text(stringResource(if (state.photos.isEmpty()) R.string.photos_pick else R.string.photos_pick_more))
                            }
                            if (looking || state.photos.any { it.id !in state.read }) CircularProgressIndicator(Modifier.size(24.dp))
                        }
                        if (state.photos.isNotEmpty()) Text(summaryText(fates, going.size), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (state.photos.isEmpty()) return@LazyColumn
                item { LayerRows(layers, hidden, state, onNewLayer) }
                item {
                    val first = state.layer?.let(firstOf)
                    if (first != null) Column {
                        Text(stringResource(R.string.photos_names), style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(state.numbered, onClick = { state.numbered = true }, label = { Text(stringResource(R.string.photos_names_on, first)) })
                            FilterChip(!state.numbered, onClick = { state.numbered = false }, label = { Text(stringResource(R.string.photos_names_file)) })
                        }
                    }
                }
                if (lost) {
                    item { TrackRows(state, line, onPick = { pickTrack.launch(arrayOf("*/*")) }) }
                    if (state.using.isNotEmpty()) item { ClockRows(state, line, fates) }
                }
                item { Text(stringResource(R.string.photos_list), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall) }
                items(fates, key = { it.photo.id }) { fate -> PhotoRow(fate, state, mayRead = graph.hasAllFilesAccess) }
            }
        }
        if (dropping) {
            AppDialog(
                onDismissRequest = { dropping = false },
                title = { Text(stringResource(R.string.photos_drop_title)) },
                text = { Text(stringResource(R.string.photos_drop_body)) },
                confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.photos_drop)) } },
                dismissButton = { TextButton(onClick = { dropping = false }) { Text(stringResource(R.string.photos_stay)) } },
            )
        }
    }
}

// How many go where, and how many nowhere.
@Composable
private fun summaryText(fates: List<PhotoFate>, going: Int): String {
    val own = fates.count { it.place?.by == PhotoPlace.By.PHOTO }
    val found = fates.count { it.place?.by == PhotoPlace.By.TRACK }
    val nowhere = fates.count { it.place != null && it.place.spot == null }
    return listOfNotNull(
        pluralStringResource(R.plurals.photos_count, fates.size, fates.size),
        own.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.photos_count_own, it, it) },
        found.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.photos_count_track, it, it) },
        nowhere.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.photos_count_nowhere, it, it) },
        pluralStringResource(R.plurals.photos_count_going, going, going),
    ).joinToString(stringResource(R.string.photos_joined))
}

@Composable
private fun LayerRows(layers: List<MapLayer>, hidden: Boolean, state: PhotoPoints, onNew: () -> Unit) = Column {
    Text(stringResource(R.string.photos_layer), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
    if (layers.isEmpty() || hidden) Text(stringResource(if (hidden) R.string.photos_hidden_layers else R.string.photos_no_layer), style = MaterialTheme.typography.bodyMedium)
    for (layer in layers) {
        Row(
            Modifier.fillMaxWidth().selectable(state.layer == layer.name, enabled = state.kept == null, role = Role.RadioButton) { state.layer = layer.name }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RadioButton(state.layer == layer.name, onClick = null)
            LayerDot(layer.color, layer.shape)
            Text(layer.name, Modifier.weight(1f))
        }
    }
    OutlinedButton(onClick = onNew, enabled = state.kept == null) { Text(stringResource(R.string.photos_new_layer)) }
}

// The tracks to look the photos up in by their times.
@Composable
private fun TrackRows(state: PhotoPoints, line: PhotoTracks, onPick: () -> Unit) = Column {
    Text(stringResource(R.string.photos_tracks), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
    val all = state.tracks ?: return@Column CircularProgressIndicator(Modifier.size(24.dp))
    if (all.isEmpty()) Text(stringResource(R.string.photos_no_tracks), style = MaterialTheme.typography.bodyMedium)
    for (source in all) {
        val on = source.id in state.using
        Row(
            Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) { state.using = if (it) state.using + source.id else state.using - source.id }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Checkbox(on, onCheckedChange = null)
            Column(Modifier.weight(1f)) {
                Text(source.title)
                val read = state.lines[source.id]
                if (on && read == null) Text(stringResource(R.string.photos_track_reading), style = MaterialTheme.typography.bodySmall)
                if (on && read != null) {
                    val span = remember(read) { PhotoTracks(read).span }
                    if (span == null) {
                        Text(stringResource(R.string.photos_track_no_times), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    } else {
                        Text(photoClock(span.first) + " – " + photoClock(span.last), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    OutlinedButton(onClick = onPick) { Text(stringResource(R.string.photos_pick_gpx)) }
}

// How wrong the camera's clock was.
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClockRows(state: PhotoPoints, line: PhotoTracks, fates: List<PhotoFate>) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(stringResource(R.string.photos_clock), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.photos_clock_about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val infos = fates.mapNotNull { it.info }
    val now = state.behind
    // Off by whole hours, as a camera on another zone's time is: said, not done.
    val guess = remember(line, infos.size, now) { line.suggest(infos, now ?: 0) }
    if (guess != null) {
        val more = remember(line, infos.size, guess) { infos.count { !it.placed && line.place(it, guess).spot != null } }
        OutlinedButton(onClick = { state.setBehind(guess) }) {
            Text(stringResource(if (guess < 0) R.string.photos_guess_ahead else R.string.photos_guess_behind, hoursText(guess), pluralStringResource(R.plurals.photos_guess_finds, more, more)))
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!state.ahead, onClick = { state.ahead = false }, label = { Text(stringResource(R.string.photos_behind)) })
        FilterChip(state.ahead, onClick = { state.ahead = true }, label = { Text(stringResource(R.string.photos_ahead)) })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.widthIn(max = 480.dp)) {
        @Composable
        fun part(value: String, label: Int, onChange: (String) -> Unit) = OutlinedTextField(
            value, onChange, Modifier.weight(1f), label = { Text(stringResource(label), maxLines = 1) }, singleLine = true, isError = value.isNotBlank() && value.trim().toIntOrNull()?.let { it in 0..9999 } != true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        part(state.hours, R.string.photos_hours) { state.hours = it }
        part(state.minutes, R.string.photos_minutes) { state.minutes = it }
        part(state.seconds, R.string.photos_seconds) { state.seconds = it }
    }
    if (now == null) Text(stringResource(R.string.photos_clock_bad), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

// Eight hours, or five and a half.
@Composable
private fun hoursText(millis: Long): String {
    val minutes = (abs(millis) / 60_000).toInt()
    return when {
        minutes % 60 == 0 -> pluralStringResource(R.plurals.photos_some_hours, minutes / 60, minutes / 60)
        minutes < 60 -> stringResource(R.string.duration_minutes, minutes)
        else -> stringResource(R.string.duration_hours, minutes / 60, minutes % 60)
    }
}

@Composable
private fun PhotoRow(fate: PhotoFate, state: PhotoPoints, mayRead: Boolean) {
    val id = fate.photo.id
    val waiting = id !in state.read
    val can = fate.place?.spot != null
    Row(
        Modifier.fillMaxWidth().toggleable(fate.goes, enabled = can && state.kept == null, role = Role.Checkbox) { state.left = if (it) state.left - id else state.left + id }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(fate.goes, onCheckedChange = null, enabled = can)
        Thumb(fate.photo)
        Column(Modifier.weight(1f)) {
            Text(fate.photo.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            fate.info?.taken?.let { Text(photoClock(it, "yyyy-MM-dd HH:mm:ss"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            val place = fate.place
            when {
                waiting -> Text(stringResource(R.string.photos_reading), style = MaterialTheme.typography.bodySmall)
                place == null -> Trouble(stringResource(R.string.photos_unreadable))
                place.by == PhotoPlace.By.PHOTO -> Text(
                    place.spot?.accuracy?.let { stringResource(R.string.photos_own_place_off, accuracyText(it.toFloat())) } ?: stringResource(R.string.photos_own_place), style = MaterialTheme.typography.bodySmall,
                )
                place.by == PhotoPlace.By.TRACK -> Text(stringResource(R.string.photos_track_place), style = MaterialTheme.typography.bodySmall)
                place.why == PhotoPlace.Why.NO_TIME -> Trouble(stringResource(R.string.photos_no_time))
                place.why == PhotoPlace.Why.GAP -> Trouble(stringResource(R.string.photos_gap))
                place.why == PhotoPlace.Why.OUTSIDE -> Trouble(stringResource(if (place.away < 0) R.string.photos_before else R.string.photos_after, durationText(abs(place.away))))
                // Android may have taken the position out of what it handed over.
                fate.photo.file == null && !mayRead -> Trouble(stringResource(R.string.photos_no_place_hidden))
                else -> Trouble(stringResource(R.string.photos_no_place))
            }
            if (fate.there) Trouble(stringResource(R.string.photos_there))
        }
    }
}

@Composable
private fun Trouble(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)

@Composable
private fun Thumb(photo: PhotoFile) {
    val context = LocalContext.current
    val picture by produceState<ImageBitmap?>(null, photo.id) { value = withContext(Dispatchers.IO) { photoThumb(context, photo, THUMB_PIXELS)?.asImageBitmap() } }
    Box(Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        picture?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) } ?: Icon(Icons.Rounded.Image, null)
    }
}

/** The points shown on the map before they are saved: back to the page, or in with them. */
@Composable
internal fun PhotoPointsPanel(count: Int, kept: Int?, layer: String?, modifier: Modifier = Modifier, onBack: () -> Unit, onSave: () -> Unit) {
    BackHandler(onBack = { if (kept == null) onBack() })
    Surface(
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 3.dp, modifier = modifier.widthIn(max = 560.dp),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(if (kept == null) pluralStringResource(R.plurals.photos_shown, count, count) else stringResource(R.string.photos_keeping, kept, count))
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onBack, enabled = kept == null) { Text(stringResource(R.string.photos_back)) }
                if (layer != null) TextButton(onClick = onSave, enabled = kept == null) { Text(stringResource(R.string.photos_save_into, layer)) }
            }
        }
    }
}

private const val THUMB_PIXELS = 168
