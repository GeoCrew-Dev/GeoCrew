package org.geocrew.android

import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.FileActions
import org.geocrew.core.files.Tables
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.ProjectFormat
import org.geocrew.storage.ImportActions
import org.geocrew.storage.OriginalActions
import org.geocrew.storage.RasterActions
import org.geocrew.storage.Workspace

/**
 * The built-in file manager (ADR 0011), one list in the MD3 way: the GeoCrew
 * folder first, and with all-files access the whole shared storage. A tap
 * opens a folder or offers what can be done with a file; a long press picks
 * it, and then taps pick more, for copying, moving, sharing, renaming,
 * deleting or seeing their details together. Copies and moves are pasted in
 * the folder the user goes to. The folder can be searched by name. Every
 * change goes through the file actions (ADR 0010); the open project's files
 * stay as they are.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(graph: AppGraph, onBack: () -> Unit, start: String? = null, onOpenProject: (String) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var path by rememberSaveable { mutableStateOf(start?.takeIf { File(it).isDirectory } ?: graph.root.path) }
    // The folders gone through, so back goes to the last one.
    var history by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var listing by remember { mutableStateOf<Listing?>(null) }
    var unreadable by remember { mutableStateOf(false) }
    var loads by remember { mutableIntStateOf(0) }
    var hidden by rememberSaveable { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    // What is picked, by path: a long press starts picking, and it ends when nothing is picked.
    var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
    // Searching this folder by name: what is typed; null when not searching.
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf<FileEntry?>(null) }
    var renaming by remember { mutableStateOf<FileEntry?>(null) }
    var deleting by remember { mutableStateOf<List<FileEntry>?>(null) }
    var details by remember { mutableStateOf<List<FileEntry>?>(null) }
    var making by remember { mutableStateOf(false) }
    var clip by remember { mutableStateOf<Clip?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    // The project open now, if any: rasters can be added to it.
    var project by remember { mutableStateOf<String?>(null) }
    // With none open, a project picked to add a file to: opened for it, and closed again once the file is in.
    var borrowed by remember { mutableStateOf<String?>(null) }
    // The file to add to a project while the user picks which.
    var pickingFor by remember { mutableStateOf<FileEntry?>(null) }
    // Whether that file is to be changed where it is; and one the user is told so of before it is, with the project.
    var inPlace by remember { mutableStateOf(false) }
    var tying by remember { mutableStateOf<Pair<FileEntry, String>?>(null) }
    // The file to add to a new project while the user names it, and the names that are taken.
    var newFor by remember { mutableStateOf<Pair<FileEntry, List<String>>?>(null) }
    LaunchedEffect(Unit) {
        project = ((graph.invoke(Workspace.CURRENT) as? Outcome.Done)?.output?.jsonObject?.get("name") as? JsonPrimitive)?.contentOrNull
    }
    val snackbar = remember { SnackbarHostState() }
    // The zip being made or taken out, or the file being imported, by which action, and which of how many files or features it is at.
    var packing by remember { mutableStateOf<Pair<LongWork, String>?>(null) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val texts = FileTexts(
        taken = stringResource(R.string.files_name_taken),
        busy = stringResource(R.string.files_busy),
        protected = stringResource(R.string.files_protected),
        inside = stringResource(R.string.files_inside),
        gone = stringResource(R.string.files_gone),
        failed = failures(),
        notRaster = stringResource(R.string.raster_not_raster),
        notVector = stringResource(R.string.import_not_vector),
        onlyLinks = stringResource(R.string.import_only_links),
        noCrs = stringResource(R.string.raster_no_crs),
        unreadable = stringResource(R.string.files_cannot_read),
        tooLarge = stringResource(R.string.files_unzip_too_large),
        packing = stringResource(R.string.files_packing),
        changed = stringResource(R.string.files_changed),
        tables = tableFailures(),
    )
    val addedText = stringResource(R.string.files_added_to)
    val importedText = stringResource(R.string.files_imported_to)
    val tiedText = stringResource(R.string.original_tied)
    val swappedText = stringResource(R.string.original_swapped)
    val openText = stringResource(R.string.files_open)
    // A file of several layers, while the user picks which to import: its path and its layers as file.probe gives them.
    var importing by remember { mutableStateOf<Pair<String, List<JsonObject>>?>(null) }
    // A file with layers that do not say their CRS, while the user says it ([PlaceDialog]).
    var placing by remember { mutableStateOf<Placing?>(null) }
    val copiedText = stringResource(R.string.files_copied)
    val movedText = stringResource(R.string.files_moved)
    val zippedText = stringResource(R.string.files_zipped)
    val unzippedText = stringResource(R.string.files_unzipped)
    val skippedText = { n: Int -> context.resources.getQuantityString(R.plurals.files_unzip_skipped, n, n) }
    val shareText = stringResource(R.string.share)
    val openWithText = stringResource(R.string.files_open_with)

    val storage = remember { Environment.getExternalStorageDirectory() }
    val places = remember(graph.hasAllFilesAccess) {
        buildList {
            add(Place(R.string.files_geocrew, graph.root))
            if (graph.hasAllFilesAccess) {
                File(storage, Environment.DIRECTORY_DOWNLOADS).takeIf { it.isDirectory }?.let { add(Place(R.string.files_downloads, it)) }
                File(storage, "Download/WeiXin").takeIf { it.isDirectory }?.let { add(Place(R.string.files_wechat, it)) }
                add(Place(R.string.files_storage, storage))
            }
        }
    }

    // Into another folder: what was picked or searched for here does not go along.
    fun go(to: String) {
        if (to == path) return
        history = history + path
        path = to
        picked = emptySet()
        query = null
    }

    // What is new in the folder since it was last read (made, renamed, zipped, unzipped): the list goes to it, which it
    // would otherwise keep above its first row on the screen, with nothing to be seen of it.
    val list = rememberLazyListState()
    var fresh by remember { mutableStateOf<String?>(null) }
    var readOf by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(path, loads, hidden) {
        when (val listed = graph.invoke(FileActions.LIST, buildJsonObject { put("path", path); put("hidden", hidden) })) {
            is Outcome.Done -> {
                val read = listingOf(listed.output.jsonObject)
                val before = listing?.entries.orEmpty().map { it.path }.toSet()
                fresh = if (readOf == "$path $hidden") read.entries.firstOrNull { it.path !in before }?.path else null
                readOf = "$path $hidden"
                listing = read
                unreadable = false
                // What has gone (renamed, moved, deleted) is no longer picked.
                picked = picked intersect read.entries.map { it.path }.toSet()
            }
            else -> {
                listing = null
                unreadable = true
                picked = emptySet()
            }
        }
    }

    // Runs [action] once for each of [runs], then reads the folder again. The first refusal is said; the rest still run.
    fun actOn(action: String, runs: List<JsonObject>, then: () -> Unit = {}) = scope.launch {
        var refused: Outcome? = null
        var done = 0
        for (params in runs) {
            when (val outcome = graph.invoke(action, params)) {
                is Outcome.Done -> done++
                else -> if (refused == null) refused = outcome
            }
        }
        loads++
        refused?.let { failure = texts.of(it) }
        if (done > 0) then()
    }

    fun act(action: String, params: JsonObject, then: () -> Unit = {}) = actOn(action, listOf(params), then)

    // Runs [action] with a dialog that says how far it is and can stop it; null when the user did.
    suspend fun stoppable(action: String, params: JsonObject): Outcome? {
        progress = null
        val work = LongWork { at, of -> progress = at to of }
        packing = work to action
        return try {
            withContext(LongWork.current.asContextElement(work)) { graph.invoke(action, params) }
        } catch (_: LongWork.Stopped) {
            null
        } finally {
            packing = null
        }
    }

    // Zips [entries] into one zip beside them, or unzips [entries]' one zip into a folder beside it, then says what came of it.
    // Stopped, nothing of it is left and nothing is said.
    fun pack(action: String, params: JsonObject, said: String) = scope.launch {
        if (packing != null) return@launch
        val outcome = stoppable(action, params)
        loads++
        if (outcome == null) return@launch
        if (outcome !is Outcome.Done) {
            failure = texts.of(outcome)
            return@launch
        }
        val made = (outcome.output?.jsonObject?.get("path") as? JsonPrimitive)?.contentOrNull ?: return@launch
        // Entries of an unzipped file whose names would lead out of its folder: said, not taken out.
        val skipped = (outcome.output?.jsonObject?.get("skipped") as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
        snackbar.currentSnackbarData?.dismiss()
        val text = said.format(File(made).name)
        snackbar.tell(if (skipped > 0) text + "\n" + skippedText(skipped) else text)
    }

    fun zip(entries: List<FileEntry>) = pack(FileActions.ZIP, buildJsonObject { putJsonArray("paths") { entries.forEach { add(it.path) } } }, zippedText)

    // Leaving with a project still opened here for a file (its layers being picked), it closes as well.
    DisposableEffect(Unit) {
        onDispose { if (borrowed != null) graph.closeLater() }
    }

    // A project opened here only to add a file to closes again.
    suspend fun giveBack() {
        if (borrowed != null) {
            graph.invoke(Workspace.CLOSE)
            borrowed = null
        }
    }

    // The end of adding to [into]: done is said (offering to open a project opened only for it), a failure shown.
    suspend fun finish(into: String, outcome: Outcome, said: String) {
        val opened = borrowed == into
        giveBack()
        loads++
        if (outcome !is Outcome.Done) {
            failure = texts.of(outcome)
            return
        }
        snackbar.currentSnackbarData?.dismiss()
        // The photos and files that came with a GeoPackage's features. From a KMZ: the photos that came with the points and those that could not, and its links to other KMLs not followed.
        fun count(key: String) = ((outcome.output as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
        val more = listOf(
            R.plurals.import_rows to count(ImportActions.ROWS),
            R.plurals.import_unnamed to count(ImportActions.UNNAMED),
            R.plurals.import_off_map to count(ImportActions.OFF_MAP),
            R.plurals.import_rough to count(ImportActions.ROUGH),
            R.plurals.import_beijing_torn to count(ImportActions.BEIJING_TORN),
            R.plurals.import_beijing_metres to count(ImportActions.BEIJING_METRES),
            R.plurals.import_rough_raster to count(RasterActions.ROUGH),
            R.plurals.import_photos to count("photos"),
            R.plurals.import_attached to count("attached"),
            R.plurals.import_attached_left_out to count("attached_left_out"),
            R.plurals.import_photos_left_out to count("photos_left_out"),
            R.plurals.import_links_on_web to count("links_on_web"),
            R.plurals.import_links_left_out to count("links_left_out"),
        )
            .filter { it.second > 0 }.map { (text, n) -> context.resources.getQuantityString(text, n, n) }
        if (snackbar.tell((listOf(said.format(into)) + more).joinToString("\n"), openText.takeIf { opened }) == SnackbarResult.ActionPerformed) onOpenProject(into)
    }

    // Imports the file at [path] into [into], open now: its layers [layers], or all, those in [places] with what the user said of
    // them. Stopped by the user, nothing of it is left and nothing is said.
    suspend fun importFile(path: String, into: String, layers: List<String>? = null, places: Map<String, JsonObject> = emptyMap()) {
        val params = buildJsonObject {
            put("path", path)
            layers?.let { names -> putJsonArray("layers") { names.forEach { add(it) } } }
            if (places.isNotEmpty()) put("places", JsonObject(places))
        }
        val outcome = stoppable(ImportActions.IMPORT, params) ?: return giveBack()
        finish(into, outcome, importedText)
    }

    // Ties the layers of the file at [path] to it in [into], open now: what is changed in them is written there (ADR 0005). [srs] is
    // what the user said of one that does not say its CRS, asked for when it turns out so.
    suspend fun editInPlace(path: String, into: String, srs: String? = null) {
        val outcome = stoppable(OriginalActions.OPEN, buildJsonObject { put("path", path); srs?.let { put("srs", it) } }) ?: return giveBack()
        if (srs == null && (outcome as? Outcome.Failed)?.code == ImportActions.NO_CRS) {
            val looked = graph.invoke(ImportActions.LOOK, buildJsonObject { put("path", path) })
            val (groups, near) = (looked as? Outcome.Done)?.let { unplacedOf(it.output.jsonObject) } ?: (emptyList<Unplaced>() to null)
            if (groups.size == 1) {
                placing = Placing(path, into, null, groups, near, inPlace = true)
                return
            }
        }
        finish(into, outcome, tiedText.format(File(path).name).replace("%", "%%"))
    }

    // Imports [layers] of [read] (all, when null), having asked where those lie that do not say it: once for those that look alike.
    suspend fun placeAndImport(path: String, into: String, read: List<JsonObject>, layers: List<String>? = null) {
        fun nameOf(l: JsonObject) = (l["name"] as? JsonPrimitive)?.contentOrNull
        val unsaid = read.filterNot(ImportActions::placed).mapNotNull(::nameOf).filter { layers == null || it in layers }
        val looked = if (unsaid.isEmpty()) null else graph.invoke(ImportActions.LOOK, buildJsonObject { put("path", path); putJsonArray("layers") { unsaid.forEach { add(it) } } })
        val (groups, near) = (looked as? Outcome.Done)?.let { unplacedOf(it.output.jsonObject) } ?: (emptyList<Unplaced>() to null)
        if (groups.isEmpty()) importFile(path, into, layers) else placing = Placing(path, into, layers, groups, near)
    }

    // Adds [entry] to project [into], open now: a raster goes under its layers, staying where it is; vector data (a zip
    // of it too) is imported as layers of its own (ADR 0002), read in the probe's own process and picked from when several.
    suspend fun addFile(entry: FileEntry, into: String) {
        if (entry.kind == "raster") return finish(into, graph.invoke(RasterActions.ADD, buildJsonObject { put("path", entry.path) }), addedText)
        // Excel, CSV and DBF come in as tables, sheets picked from when there are several; a CSV with shapes in it as any other file does.
        if (Tables.reads(entry.name)) {
            val looked = graph.invoke(ImportActions.TABLES, buildJsonObject { put("path", entry.path) })
            if (looked !is Outcome.Done) return finish(into, looked, importedText)
            val tables = (looked.output.jsonObject["tables"] as? JsonArray).orEmpty().map { it.jsonObject }
            if (tables.size == 1) return importFile(entry.path, into)
            if (tables.isNotEmpty()) {
                importing = entry.path to tables
                return
            }
        }
        val read = graph.invoke(FileActions.PROBE, buildJsonObject { put("path", entry.path) })
        val layers = ((read as? Outcome.Done)?.output?.jsonObject?.get("layers") as? JsonArray)?.map { it.jsonObject }
            // A table without geometry, like QGIS's styles in a GeoPackage, is no layer to pick.
            ?.let { all -> all.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull != "None" }.ifEmpty { all } }
        when {
            read !is Outcome.Done -> {
                giveBack()
                failure = texts.unreadable
            }
            layers != null && layers.size > 1 -> importing = entry.path to layers
            else -> placeAndImport(entry.path, into, layers.orEmpty())
        }
    }

    // Adds [entry] to project [name], none being open, once [open] has opened it.
    fun addTo(name: String, entry: FileEntry, open: suspend () -> Outcome) = scope.launch {
        when (val opened = open()) {
            is Outcome.Done -> {
                borrowed = name
                if (inPlace) tying = entry to name else addFile(entry, name)
            }
            else -> failure = texts.of(opened)
        }
    }

    // What came from elsewhere (files another app sent), said once; the folder is read again to show them.
    LaunchedEffect(graph.notice) {
        val notice = graph.notice ?: return@LaunchedEffect
        graph.notice = null
        loads++
        if (notice.isNotEmpty()) {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.tell(notice)
        }
    }

    fun pick(entry: FileEntry) {
        picked = if (entry.path in picked) picked - entry.path else picked + entry.path
    }

    // Back first puts down what is picked, then ends the search, then goes to the last folder still there.
    BackHandler(enabled = history.isNotEmpty()) {
        val back = history.dropLastWhile { !File(it).isDirectory }
        path = back.lastOrNull() ?: graph.root.path
        history = back.dropLast(1)
        picked = emptySet()
    }
    BackHandler(enabled = query != null) { query = null }
    BackHandler(enabled = picked.isNotEmpty()) { picked = emptySet() }

    val sort = graph.settings.fileSort
    val sorted = listing?.entries.orEmpty().let { entries ->
        when (sort) {
            FileSort.NAME -> entries
            FileSort.TIME -> entries.sortedWith(compareBy<FileEntry> { !it.folder }.thenByDescending { it.modified })
            FileSort.SIZE -> entries.sortedWith(compareBy<FileEntry> { !it.folder }.thenByDescending { it.size ?: it.items?.toLong() ?: 0L })
        }
    }
    val shown = query?.trim()?.takeIf { it.isNotEmpty() }?.let { q -> sorted.filter { it.name.contains(q, ignoreCase = true) } } ?: sorted
    LaunchedEffect(fresh) {
        val at = shown.indexOfFirst { it.path == fresh }
        if (at < 0) return@LaunchedEffect
        // Once the list has been laid out with it.
        withFrameNanos {}
        if (list.layoutInfo.visibleItemsInfo.none { it.key == fresh }) list.animateScrollToItem(at)
    }
    // Only what is shown counts as picked: a search that hides a picked file leaves it alone.
    val pickedEntries = shown.filter { it.path in picked }

    Scaffold(
        topBar = {
            when {
                picked.isNotEmpty() -> TopAppBar(
                    title = { Text(pluralStringResource(R.plurals.files_picked, pickedEntries.size, pickedEntries.size)) },
                    navigationIcon = { IconButton(onClick = { picked = emptySet() }) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) } },
                    actions = {
                        val all = shown.map { it.path }.toSet()
                        IconButton(onClick = { picked = if (picked.containsAll(all)) emptySet() else all }) {
                            Icon(Icons.Rounded.SelectAll, stringResource(R.string.files_pick_all))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                )
                query != null -> TopAppBar(
                    title = { SearchField(query.orEmpty(), onChange = { query = it }) },
                    navigationIcon = { IconButton(onClick = { query = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                    actions = {
                        if (!query.isNullOrEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, stringResource(R.string.files_clear)) }
                    },
                )
                else -> TopAppBar(
                    title = { Text(stringResource(R.string.files)) },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                    actions = {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Search, stringResource(R.string.files_search)) }
                        Box {
                            IconButton(onClick = { sorting = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, stringResource(R.string.files_sort)) }
                            DropdownMenu(expanded = sorting, onDismissRequest = { sorting = false }) {
                                for ((s, label) in listOf(FileSort.NAME to R.string.files_sort_name, FileSort.TIME to R.string.files_sort_time, FileSort.SIZE to R.string.files_sort_size)) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(label)) },
                                        leadingIcon = { RadioButton(selected = sort == s, onClick = null) },
                                        onClick = {
                                            sorting = false
                                            graph.settings.sortFilesBy(s)
                                        },
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.files_hidden)) },
                                    leadingIcon = { Checkbox(checked = hidden, onCheckedChange = null) },
                                    onClick = {
                                        sorting = false
                                        hidden = !hidden
                                    },
                                )
                            }
                        }
                        HelpButton(Help.FILES)
                    },
                )
            }
        },
        floatingActionButton = {
            if (picked.isEmpty()) {
                FloatingActionButton(onClick = { making = true }) { Icon(Icons.Rounded.CreateNewFolder, stringResource(R.string.files_new_folder)) }
            }
        },
        bottomBar = {
            val c = clip
            when {
                picked.isNotEmpty() -> PickBar(
                    count = pickedEntries.size,
                    folders = pickedEntries.any { it.folder },
                    onCopy = {
                        clip = Clip(pickedEntries, move = false)
                        picked = emptySet()
                    },
                    onMove = {
                        clip = Clip(pickedEntries, move = true)
                        picked = emptySet()
                    },
                    onShare = { shareAll(context, pickedEntries.map { File(it.path) }, shareText) },
                    onRename = { pickedEntries.singleOrNull()?.let { renaming = it } },
                    onZip = {
                        zip(pickedEntries)
                        picked = emptySet()
                    },
                    onDetails = { details = pickedEntries },
                    onDelete = { deleting = pickedEntries },
                )
                c != null -> ClipBar(
                    clip = c,
                    // Not into itself, nor (for a move) all into the folder they are in.
                    canPaste = c.entries.none { path == it.path || path.startsWith(it.path + "/") } &&
                        !(c.move && c.entries.all { File(it.path).parent == path }),
                    onCancel = { clip = null },
                    onPaste = {
                        val to = path
                        actOn(if (c.move) FileActions.MOVE else FileActions.COPY, c.entries.map { e -> buildJsonObject { put("path", e.path); put("to", to) } }) {
                            clip = null
                            scope.launch {
                                snackbar.currentSnackbarData?.dismiss()
                                snackbar.showSnackbar((if (c.move) movedText else copiedText).format(File(to).name))
                            }
                        }
                    },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (places.size > 1 && query == null) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (place in places) {
                        // The place the folder is in: the deepest one holding it.
                        val here = places.filter { path == it.folder.path || path.startsWith(it.folder.path + "/") }.maxByOrNull { it.folder.path.length } == place
                        FilterChip(selected = here, onClick = { go(place.folder.path) }, label = { Text(stringResource(place.label)) })
                    }
                }
            }
            Crumbs(
                path = path,
                top = if (graph.hasAllFilesAccess) storage.path else graph.root.path,
                topLabel = stringResource(if (graph.hasAllFilesAccess) R.string.files_storage else R.string.files_geocrew),
                onGo = ::go,
            )
            HorizontalDivider()
            when {
                unreadable -> Empty(Icons.Rounded.FolderOpen, stringResource(R.string.files_unreadable))
                listing != null && sorted.isEmpty() -> Empty(Icons.Rounded.FolderOpen, stringResource(R.string.files_empty))
                listing != null && shown.isEmpty() -> Empty(Icons.Rounded.SearchOff, stringResource(R.string.files_not_found))
                else -> LazyColumn(Modifier.fillMaxSize(), state = list) {
                    items(shown, key = { it.path }) { entry ->
                        val isPicked = entry.path in picked
                        ListItem(
                            headlineContent = { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text(detailOf(context, entry)) },
                            leadingContent = { if (isPicked) PickedIcon() else KindIcon(entry.kind) },
                            trailingContent = if (picked.isEmpty()) {
                                { IconButton(onClick = { chosen = entry }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.files_more)) } }
                            } else {
                                null
                            },
                            colors = ListItemDefaults.colors(containerColor = if (isPicked) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent),
                            modifier = Modifier.combinedClickable(
                                onClick = {
                                    when {
                                        picked.isNotEmpty() -> pick(entry)
                                        entry.folder -> go(entry.path)
                                        else -> chosen = entry
                                    }
                                },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    pick(entry)
                                },
                            ),
                        )
                    }
                    // Clear of the button for a new folder.
                    item { Spacer(Modifier.height(88.dp)) }
                }
            }
        }
    }

    packing?.let { (work, action) ->
        val title = when (action) {
            FileActions.ZIP -> R.string.files_zipping
            ImportActions.IMPORT, OriginalActions.OPEN -> R.string.files_importing
            else -> R.string.files_unzipping
        }
        PackingDialog(stringResource(title), work, progress)
    }
    chosen?.let { entry ->
        FileSheet(
            entry = entry,
            onDismiss = { chosen = null },
            onOpen = {
                chosen = null
                if (entry.folder) go(entry.path) else openWith(context, File(entry.path), openWithText)
            },
            onPick = {
                chosen = null
                picked = setOf(entry.path)
            },
            onShare = {
                chosen = null
                shareAll(context, listOf(File(entry.path)), shareText)
            },
            onCopy = {
                chosen = null
                clip = Clip(listOf(entry), move = false)
            },
            onMove = {
                chosen = null
                clip = Clip(listOf(entry), move = true)
            },
            onRename = {
                chosen = null
                renaming = entry
            },
            onDetails = {
                chosen = null
                details = listOf(entry)
            },
            // Into the open project; with none open (the file manager opened at home), into one picked first.
            addLabel = when {
                // A table or a GeoJSON named .json counts as a document by its name, yet may import; reading it first
                // tells. A folder named so does not.
                entry.folder -> null
                entry.kind != "raster" && entry.kind != "vector" && entry.kind != "archive" &&
                    entry.name.substringAfterLast('.').lowercase() != "json" && !Tables.reads(entry.name) -> null
                project != null -> stringResource(if (entry.kind == "raster") R.string.files_add_to else R.string.files_import_to, project.orEmpty())
                else -> stringResource(if (entry.kind == "raster") R.string.files_add_to_project else R.string.files_import_to_project)
            },
            onAdd = {
                chosen = null
                val into = project
                inPlace = false
                if (into != null) scope.launch { addFile(entry, into) } else pickingFor = entry
            },
            onEdit = if (entry.folder || !changedInPlace(entry.name)) null else ({
                chosen = null
                val into = project
                inPlace = true
                if (into != null) tying = entry to into else pickingFor = entry
            }),
            onDelete = {
                chosen = null
                deleting = listOf(entry)
            },
            onZip = {
                chosen = null
                zip(listOf(entry))
            },
            onUnzip = {
                chosen = null
                pack(FileActions.UNZIP, buildJsonObject { put("path", entry.path) }, unzippedText)
            },
        )
    }
    renaming?.let { entry ->
        NameDialog(
            title = stringResource(R.string.files_rename),
            initial = entry.name,
            taken = listing?.entries.orEmpty().map { it.name }.filter { !it.equals(entry.name, ignoreCase = true) },
            confirm = stringResource(R.string.files_rename),
            // The name without its extension is selected, ready to type over.
            selectBase = !entry.folder,
            onDismiss = { renaming = null },
            onDone = { name ->
                renaming = null
                picked = emptySet()
                if (name != entry.name) act(FileActions.RENAME, buildJsonObject { put("path", entry.path); put("name", name) })
            },
        )
    }
    if (making) {
        val base = stringResource(R.string.files_new_folder)
        val names = listing?.entries.orEmpty().map { it.name }
        NameDialog(
            title = stringResource(R.string.files_new_folder),
            initial = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { n -> names.none { it.equals(n, ignoreCase = true) } },
            taken = names,
            confirm = stringResource(R.string.files_create),
            selectBase = false,
            onDismiss = { making = false },
            onDone = { name ->
                making = false
                act(FileActions.MAKE_FOLDER, buildJsonObject { put("path", path); put("name", name) })
            },
        )
    }
    deleting?.let { entries ->
        val one = entries.singleOrNull()
        AppDialog(
            onDismissRequest = { deleting = null },
            title = {
                Text(if (one != null) stringResource(R.string.files_delete_title, one.name) else pluralStringResource(R.plurals.files_delete_many, entries.size, entries.size))
            },
            // A folder says how much goes with it.
            text = if (one != null && (one.items ?: 0) > 0) ({ Text(pluralStringResource(R.plurals.files_delete_items, one.items ?: 0, one.items ?: 0)) }) else null,
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    picked = emptySet()
                    val gone = entries.map { it.path }.toSet()
                    actOn(FileActions.DELETE, gone.map { p -> buildJsonObject { put("path", p) } }) {
                        // What was deleted is no longer on its way anywhere.
                        clip = clip?.let { c -> c.copy(entries = c.entries.filter { it.path !in gone }).takeIf { it.entries.isNotEmpty() } }
                    }
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    importing?.let { (path, layers) ->
        val into = project ?: borrowed.orEmpty()
        ImportDialog(
            layers = layers,
            onDismiss = {
                importing = null
                scope.launch { giveBack() }
            },
            onImport = { names ->
                importing = null
                scope.launch { placeAndImport(path, into, layers, names) }
            },
        )
    }
    placing?.let { p ->
        PlaceDialog(
            graph, File(p.path).name, p.groups[p.places.size], p.places.size + 1 to p.groups.size, p.near,
            onPick = { srs, swapped ->
                val said = p.copy(places = p.places + (srs to swapped))
                if (said.places.size < p.groups.size) {
                    placing = said
                } else {
                    placing = null
                    scope.launch {
                        if (!p.inPlace) {
                            importFile(p.path, p.into, p.layers, said.byLayer())
                        } else if (swapped) {
                            giveBack()
                            failure = swappedText
                        } else {
                            editInPlace(p.path, p.into, srs)
                        }
                    }
                }
            },
            onDismiss = {
                placing = null
                scope.launch { giveBack() }
            },
        )
    }
    tying?.let { (entry, into) ->
        EditInPlaceDialog(
            entry.name, into,
            onDismiss = {
                tying = null
                scope.launch { giveBack() }
            },
            onOpen = {
                tying = null
                scope.launch { editInPlace(entry.path, into) }
            },
        )
    }
    pickingFor?.let { entry ->
        ProjectPickDialog(
            graph,
            title = stringResource(R.string.choose_project),
            onDismiss = { pickingFor = null },
            onNew = { taken ->
                pickingFor = null
                newFor = entry to taken
            },
        ) { name ->
            pickingFor = null
            addTo(name, entry) { graph.open(name) }
        }
    }
    newFor?.let { (entry, taken) ->
        NewProjectDialog(
            existing = taken,
            initial = ProjectFormat.nameFor(File(entry.name).nameWithoutExtension, taken),
            onDismiss = { newFor = null },
            onCreate = { name ->
                newFor = null
                addTo(name, entry) { graph.create(name) }
            },
        )
    }
    details?.let { entries ->
        DetailsDialog(
            entries,
            info = { p -> (graph.invoke(FileActions.INFO, buildJsonObject { put("path", p) }) as? Outcome.Done)?.output?.jsonObject },
            probe = { p -> (graph.invoke(FileActions.PROBE, buildJsonObject { put("path", p) }) as? Outcome.Done)?.output?.jsonObject },
        ) { details = null }
    }
    failure?.let { message ->
        AppDialog(
            onDismissRequest = { failure = null },
            confirmButton = { TextButton(onClick = { failure = null }) { Text(stringResource(R.string.ok)) } },
            text = { Text(message) },
        )
    }
}

/** How the file manager lists a folder: by name, newest first, or largest first; folders always come first. */
enum class FileSort { NAME, TIME, SIZE }
