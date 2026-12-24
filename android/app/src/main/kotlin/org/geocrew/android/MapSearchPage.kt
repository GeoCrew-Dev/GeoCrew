package org.geocrew.android

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.places.PlaceFiles
import org.geocrew.core.project.places.PlaceTyped
import org.geocrew.storage.Workspace

/**
 * One box for finding a place on the map: coordinates, the project's bookmarks
 * and features, and the names in the user's own files ([PlaceNames]). Before
 * anything is typed it lists those files, gone through now if they were not.
 * [layers] are the layers' names and the field that labels each; [unread] those too big to be read, which are not searched.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchPage(
    graph: AppGraph,
    project: String,
    state: SearchState,
    layers: List<Pair<String, String?>>,
    collections: Map<String, JsonObject>,
    unread: Set<String>,
    near: Pair<Double, Double>?,
    onPlace: (FoundPlace) -> Unit,
    onBookmark: (MapBookmark) -> Unit,
    onFeature: (layer: String, fid: Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val names = graph.placeNames
    var sources by remember { mutableStateOf<List<PlaceSource>?>(null) }
    var going by remember { mutableStateOf<Pair<File, Int>?>(null) }
    var looks by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(looks) {
        sources = names.sources { file, n -> scope.launch { going = file to n } }
        going = null
    }
    val copyText = stringResource(R.string.place_files_not_copied)
    val uselessText = stringResource(R.string.place_files_useless)
    fun take(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val (got, useless) = withContext(Dispatchers.IO) { receive(context, uris, names.folder).let { it to names.sort(it.files) } }
            problem = listOfNotNull(copyText.takeIf { got.failed > 0 }, uselessText.format(useless.joinToString("、")).takeIf { useless.isNotEmpty() }).joinToString("\n").ifEmpty { null }
            looks++
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { take(it) }

    var bookmarks by remember { mutableStateOf<List<MapBookmark>>(emptyList()) }
    LaunchedEffect(Unit) {
        (graph.invoke(Workspace.BOOKMARKS, JsonObject(emptyMap())) as? Outcome.Done)?.let { bookmarks = listedBookmarks(it.output.jsonObject) }
    }
    val text = state.text.trim()
    val typed = remember(text) { PlaceTyped.read(text) }
    val marks = remember(text, bookmarks) { if (text.isEmpty()) emptyList() else bookmarks.filter { b -> b.name.contains(text, ignoreCase = true) || names.pinyin.of(b.name).any { it.startsWith(text.lowercase()) } } }
    var features by remember { mutableStateOf<Pair<List<FeatureHit>, Int>>(emptyList<FeatureHit>() to 0) }
    var places by remember { mutableStateOf<List<FoundPlace>>(emptyList()) }
    // What the lists are of: until they are of what is typed, nothing is said to be missing.
    var searched by remember { mutableStateOf("") }
    LaunchedEffect(text, collections, sources) {
        if (text.isEmpty()) {
            features = emptyList<FeatureHit>() to 0
            places = emptyList()
            searched = ""
            return@LaunchedEffect
        }
        delay(200) // typing on: search once it pauses
        val inProject = withContext(Dispatchers.Default) { featuresCalled(text, layers, collections, names.pinyin, MOST_FEATURES) }
        val params = buildJsonObject {
            put("text", text)
            near?.let { (x, y) -> putJsonArray("near") { add(x); add(y) } }
            put("most", MOST_PLACES)
        }
        val byName = (graph.invoke(PlaceActions.FIND, params) as? Outcome.Done)?.output?.jsonObject?.let { listedPlaces(it, project) }.orEmpty()
        features = inProject
        places = byName
        searched = text
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BarsOverSurface()
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.place_search)) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) } },
                    actions = { HelpButton(Help.SEARCH) },
                )
            },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
                OutlinedTextField(
                    value = state.text,
                    onValueChange = { state.text = it },
                    placeholder = { Text(stringResource(R.string.place_search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = if (state.text.isNotEmpty()) ({ IconButton(onClick = { state.text = "" }) { Icon(Icons.Rounded.Close, stringResource(R.string.measure_clear)) } }) else null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(focus),
                )
                val working = going
                if (working != null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
                    Text(stringResource(R.string.place_files_going, working.first.name, working.second), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    if (text.isEmpty()) {
                        item(key = "about") { Text(stringResource(R.string.place_files_about, PlaceNames.FOLDER), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
                        item(key = "add") {
                            FilledTonalButton(
                                onClick = { graph.placePicker?.let { take(it()) } ?: pick.launch(arrayOf("*/*")) }, enabled = working == null, modifier = Modifier.padding(horizontal = 16.dp),
                            ) {
                                Icon(Icons.Rounded.Add, null, Modifier.padding(end = 8.dp))
                                Text(stringResource(R.string.place_files_add))
                            }
                        }
                        problem?.let { item(key = "problem") { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) } }
                        items(sources.orEmpty(), key = { it.file.path }) { SourceRow(it) }
                        return@LazyColumn
                    }
                    section(R.string.place_coordinates, typed.map { (x, y) -> FoundRow(Icons.Rounded.MyLocation, String.format(Locale.ROOT, "%.6f, %.6f", y, x), { null }) { onPlace(FoundPlace(project, "", "", x, y)) } })
                    section(R.string.tool_bookmarks, marks.map { b -> FoundRow(Icons.Rounded.Bookmark, b.name, { null }) { onBookmark(b) } })
                    section(
                        R.string.place_in_project,
                        features.first.map { f -> FoundRow(Icons.Rounded.Layers, f.name ?: f.value ?: "${f.fid}", { listOfNotNull(f.layer, f.field?.let { "$it: ${f.value}" }).joinToString(" · ") }) { onFeature(f.layer, f.fid) } },
                        more = features.second - features.first.size,
                    )
                    section(R.string.place_names, places.map { p -> FoundRow(Icons.Rounded.Place, p.name, { aboutText(p, near) }) { onPlace(p) } })
                    if (unread.isNotEmpty()) item(key = "unread") {
                        Text(stringResource(R.string.place_unread, unread.joinToString("、")), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (searched == text && typed.isEmpty() && marks.isEmpty() && features.first.isEmpty() && places.isEmpty()) {
                        item(key = "none") {
                            Text(
                                stringResource(if (PlaceTyped.plane(text)) R.string.place_none_plane else if (sources.orEmpty().none { it.count != null }) R.string.place_none_no_files else R.string.place_none),
                                Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

// A line of what was found, and what a tap on it does.
private class FoundRow(val icon: ImageVector, val title: String, val about: @Composable () -> String?, val onPick: () -> Unit)

@Composable
private fun aboutText(place: FoundPlace, near: Pair<Double, Double>?): String {
    val (label, kind) = kindText(place.kind)
    return listOfNotNull(label?.let { stringResource(it) } ?: kind, away(near, place.longitude, place.latitude)?.let { stringResource(R.string.place_away, distanceText(it)) }).joinToString(" · ")
}

private fun LazyListScope.section(title: Int, rows: List<FoundRow>, more: Int = 0) {
    if (rows.isEmpty()) return
    item(key = "title $title") {
        Text(
            stringResource(title), Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        )
    }
    items(rows.size, key = { "$title $it" }) { i ->
        val row = rows[i]
        val about = row.about()
        ListItem(
            headlineContent = { Text(row.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            supportingContent = about?.takeIf { it.isNotEmpty() }?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
            leadingContent = { Icon(row.icon, null) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.clickable(onClick = row.onPick),
        )
    }
    if (more > 0) item(key = "more $title") { Text(pluralStringResource(R.plurals.place_more, more, more), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun SourceRow(source: PlaceSource) {
    val said = when (source.wrong) {
        null -> pluralStringResource(R.plurals.place_file_names, source.count ?: 0, source.count ?: 0)
        PlaceFiles.Wrong.NO_NAME -> stringResource(R.string.place_file_no_name)
        PlaceFiles.Wrong.NO_PLACE -> stringResource(R.string.place_file_no_place)
        PlaceFiles.Wrong.NOTHING -> stringResource(R.string.place_file_nothing)
    }
    ListItem(
        headlineContent = { Text(source.file.name) },
        supportingContent = { Text(said, color = if (source.wrong == null) Color.Unspecified else MaterialTheme.colorScheme.error) },
        leadingContent = { Icon(Icons.Rounded.Description, null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

/** The place found and marked on the map: what it is, the way there ([onWay]) and taking the mark away ([onClose]). */
@Composable
internal fun FoundPanel(place: FoundPlace, modifier: Modifier = Modifier, onWay: () -> Unit, onSearch: () -> Unit, onClose: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large, shadowElevation = 3.dp, modifier = modifier.widthIn(max = 560.dp),
        color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        PanelRow(
            modifier = Modifier.padding(4.dp),
            icon = { Icon(Icons.Rounded.Place, null, Modifier.padding(12.dp)) },
            words = {
                val at = String.format(Locale.ROOT, "%.6f, %.6f", place.latitude, place.longitude)
                val (label, kind) = kindText(place.kind)
                Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.Center) {
                    Text(place.name.ifEmpty { at }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val about = listOfNotNull(label?.let { stringResource(it) } ?: kind, at.takeIf { place.name.isNotEmpty() }).joinToString(" · ")
                    if (about.isNotEmpty()) Text(about, style = MaterialTheme.typography.bodySmall)
                }
            },
            buttons = {
                IconButton(onClick = onSearch) { Icon(Icons.Rounded.Search, stringResource(R.string.place_search)) }
                IconButton(onClick = onWay) { Icon(Icons.Rounded.Navigation, stringResource(R.string.place_way)) }
            },
            close = { IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, stringResource(R.string.place_mark_off)) } },
        )
    }
}

private const val MOST_FEATURES = 20
private const val MOST_PLACES = 50
