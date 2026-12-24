package org.geocrew.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.text.Collator
import java.text.Normalizer
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.sample.FirstStep
import org.geocrew.core.project.Numbers
import org.geocrew.storage.NO_SHAPES
import org.geocrew.storage.Workspace

/**
 * A feature as a row of the table: its fid; its values as shown ([cells]) and as
 * a form keeps them ([values]), one per column; the moments its dates and
 * times say (null elsewhere); and its values as the layer has them, for moving it.
 */
private data class TableRow(
    val fid: Long,
    val cells: List<String>,
    val values: List<String>,
    val moments: List<Instant?>,
    val properties: JsonObject = JsonObject(emptyMap()),
)

/** Rows picked to move to layer [to], or to [copy] there: the values its fields do not take ([lost]), and whether it is being edited. */
private data class RowsMove(val to: String, val fids: List<Long>, val lost: List<String>, val toEditing: Boolean, val copy: Boolean)

// The fid column's header, the name GeoPackage gives it.
private const val FID = "fid"

/**
 * Whether a row's [cells] hold [query] (trimmed): in any column, whatever the
 * case, full-width letters and digits as their plain forms. A blank query holds
 * every row. A query that starts with the name of one of [columns] (the
 * headers, in the cells' order) and a sign looks in that column alone:
 * 岩性:灰岩 for a cell that holds the text, 岩性=灰岩 for one that is it (in
 * the columns of [numbers], their places, the same number), and 深度>10, <, >=
 * or <= for a number compared with another; full-width signs work too. Cells
 * that are no number never pass a comparison. A name that is no column's is
 * searched for as text; a condition with no value yet, as while it is typed,
 * holds every row. Parts set apart by semicolons (half or full width) must all
 * hold: 岩性:灰岩；深度>10.
 */
internal fun matches(cells: List<String>, query: String, columns: List<String> = emptyList(), numbers: Set<Int> = emptySet()): Boolean =
    folded(query).split(';').all { holds(cells, it.trim(), columns, numbers) }

// Whether a row's [cells] hold one part of a folded query, [q] (see matches).
private fun holds(cells: List<String>, q: String, columns: List<String>, numbers: Set<Int>): Boolean {
    if (q.isEmpty()) return true
    condition(q, columns)?.let { (column, sign, value) ->
        if (value.isEmpty()) return true
        val cell = folded(cells.getOrNull(column) ?: return false).trim()
        val a = Numbers.double(cell)
        val b = Numbers.double(value)
        return when (sign) {
            ":" -> cell.contains(value)
            // Text as text: 点号=7 is not 007.
            "=" -> if (column in numbers && a != null && b != null) a == b else cell == value
            else -> a != null && b != null && when (sign) {
                ">" -> a > b
                "<" -> a < b
                ">=" -> a >= b
                else -> a <= b
            }
        }
    }
    return cells.any { folded(it).contains(q) }
}

// A condition on one column in a folded query: the column's place, the sign and the value; null when the query is not one.
private fun condition(q: String, columns: List<String>): Triple<Int, String, String>? {
    val m = CONDITION.matchEntire(q) ?: return null
    val column = columns.indexOfFirst { folded(it).trim() == m.groupValues[1].trim() }
    if (column < 0) return null
    return Triple(column, SIGNS[m.groupValues[2]] ?: m.groupValues[2], m.groupValues[3].trim())
}

// What a Chinese keyboard gives for the signs.
private val SIGNS = mapOf("》" to ">", "《" to "<", "》=" to ">=", "《=" to "<=", "≥" to ">=", "≤" to "<=")

// A name, then the first sign: >= and <= before > and <. The name holds none of the signs.
private val CONDITION = Regex("""([^:=<>《》≤≥]+?)\s*([<>《》]=|[:=<>《》≤≥])(.*)""")

// Text as compared in a search: full-width forms as plain ones (NFKC), lower case.
private fun folded(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()

/** A column sorted by, ascending or not. */
private data class Sorting(val column: Int, val ascending: Boolean)

/**
 * A layer's features as a table, one column per field, as edited (layer.features,
 * ADR 0010). A tap on a header sorts by it; a tap on a row shows the feature on the map.
 * The search in the top bar keeps the rows that hold what is typed. With values
 * being changed, a tap on a cell changes its value as the feature's form does
 * (feature.values, ADR 0005), and the project's undo and redo are at hand.
 * A long press on a row starts picking rows, to delete them (feature.delete) or
 * move or copy them to another layer of the same kind (feature.move, feature.copy), each in one step of undo.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun AttributeTableScreen(graph: AppGraph, project: String, layer: String, onBack: () -> Unit, onFeature: (Long) -> Unit, onTable: (String) -> Unit, onZoom: (String) -> Unit, onChart: (ChartKind, Set<Long>) -> Unit) {
    var fields by remember { mutableStateOf<List<FormField>>(emptyList()) }
    var rows by remember { mutableStateOf<List<TableRow>?>(null) }
    var sorting by remember { mutableStateOf<Sorting?>(null) }
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    val locale = LocalConfiguration.current.locales[0]
    var failure by remember { mutableStateOf<String?>(null) }
    var loads by remember { mutableIntStateOf(0) }
    // While values are being changed, a tap on a cell changes its value instead of showing the feature.
    var changing by rememberSaveable { mutableStateOf(false) }
    // The cell whose value is being changed: its row's fid and its column.
    var changed by remember { mutableStateOf<Pair<Long, Int>?>(null) }
    var layerEditing by remember { mutableStateOf(false) }
    // The layer's filter, when it shows only what that lets through, and whether it could not be used.
    var filter by remember { mutableStateOf<String?>(null) }
    var filterBroken by remember { mutableStateOf(false) }
    // How many features the layer has, those the filter hides among them.
    var total by remember { mutableIntStateOf(0) }
    var history by remember { mutableStateOf(false to false) }
    // A change that failed, said over the table.
    var problem by remember { mutableStateOf<String?>(null) }
    // The rows picked by a long press, by fid; the other layers a feature can move to (same kind, shown on the map).
    var picked by remember { mutableStateOf<Set<Long>>(emptySet()) }
    // Those that came picked from the map stand at the top, until the table is sorted.
    var first by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var others by remember { mutableStateOf<List<MapLayer>>(emptyList()) }
    var deleting by remember { mutableStateOf<List<Long>?>(null) }
    var moving by remember { mutableStateOf<List<Long>?>(null) }
    // Whether they are to stay here as well, copied.
    var copying by remember { mutableStateOf(false) }
    var dropping by remember { mutableStateOf<RowsMove?>(null) }
    // Rows picked to export, the layer's kind of geometry for the formats, and the file written.
    var exportingRows by remember { mutableStateOf<List<Long>?>(null) }
    // Rows picked to set a field of, none for all or those the filter shows.
    var calculating by remember { mutableStateOf<List<Long>?>(null) }
    // Rows picked to save as a layer of their own.
    var extracting by remember { mutableStateOf<List<Long>?>(null) }
    var geometry by remember { mutableStateOf<String?>(null) }
    var exported by remember { mutableStateOf<java.io.File?>(null) }
    var lostInGbk by remember { mutableStateOf<Pair<Int, List<String>>?>(null) }
    var leftOut by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    // After rows were deleted or moved here, undo and redo stay at hand.
    var acted by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val copiedText = stringResource(R.string.files_copied)
    val yes = stringResource(R.string.yes)
    val no = stringResource(R.string.no)
    val tooBig = stringResource(R.string.layer_too_big)
    val texts = FailureTexts(
        unsaved = stringResource(R.string.failure_unsaved),
        failed = failures(),
        start = stringResource(R.string.start_failed),
    )

    LaunchedEffect(project) { if (project == graph.firstSteps.project) graph.firstSteps.tick(FirstStep.TABLE) }
    LaunchedEffect(project, layer, loads) {
        failure = null
        val opened = graph.open(project)
        val listed = if (opened is Outcome.Done) graph.invoke(Workspace.FEATURES, buildJsonObject { put("layer", layer); put("filtered", true) }) else opened
        if (listed !is Outcome.Done) {
            failure = if ((listed as? Outcome.Failed)?.code == Workspace.TOO_BIG) tooBig else texts.of(listed)
            rows = emptyList()
            return@LaunchedEffect
        }
        val layers = drawLayers((opened as Outcome.Done).output.jsonObject["layers"]?.jsonArray.orEmpty().map { it.jsonObject }) { 0 }
        val mine = layers.firstOrNull { it.name == layer }
        others = layers.filter { it.visible && it.name != layer && sameKind(it.geometry, mine?.geometry) }
        geometry = mine?.geometry
        val collection = listed.output.jsonObject
        layerEditing = (collection["editing"] as? JsonPrimitive)?.booleanOrNull == true
        filter = (collection["filter"] as? JsonPrimitive)?.contentOrNull
        filterBroken = collection["filter_broken"] == JsonPrimitive(true)
        total = countIn(collection)
        history = graph.registry.canUndo(Workspace.PROJECT_SCOPE) to graph.registry.canRedo(Workspace.PROJECT_SCOPE)
        val read = formFields(collection)
        // The fid first, as QGIS shows it: a layer without fields still lists its features.
        fields = listOf(FormField(FID, "integer64")) + read
        rows = collection["features"]?.jsonArray.orEmpty().mapNotNull { f ->
            val feature = f.jsonObject
            val fid = (feature["id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            val properties = feature["properties"] as? JsonObject
            val raw = read.map { fieldText(properties?.get(it.name)) }
            TableRow(
                fid,
                listOf(fid.toString()) + read.mapIndexed { i, f -> cell(raw[i], f.type, yes, no, locale) },
                listOf(fid.toString()) + raw,
                listOf<Instant?>(null) + read.mapIndexed { i, f -> if (f.type == "datetime") instantOf(raw[i]) else null },
                properties ?: JsonObject(emptyMap()),
            )
        }
        graph.picked?.takeIf { it.project == project && it.layer == layer }?.let { from ->
            val here = rows.orEmpty().map { it.fid }.toSet()
            picked = from.fids.filter { it in here }.toSet()
            first = picked
        }
        graph.picked = null
    }

    // Runs a change; a failure is said over the table.
    suspend fun act(action: String, params: JsonObject): Boolean {
        val outcome = graph.invoke(action, params)
        if (outcome !is Outcome.Done) problem = texts.of(outcome)
        return outcome is Outcome.Done
    }

    // A row with nothing in it, to be filled in here.
    fun addRow() = scope.launch {
        if (!layerEditing) layerEditing = act(Editing.START, buildJsonObject { put("layer", layer) })
        if (layerEditing && act(Editing.ADD, buildJsonObject { put("layer", layer) })) changing = true
        loads++
    }

    // A value changes as in the feature's form: the layer starts being edited first, the QGIS way. Then the table reads it again.
    fun change(fid: Long, field: FormField, text: String) = scope.launch {
        // Noted at once, so a second change before the table is read again does not start it twice.
        if (!layerEditing) layerEditing = act(Editing.START, buildJsonObject { put("layer", layer) })
        if (layerEditing) {
            val values = buildJsonObject { put(field.name, fieldValue(field.type, text)) }
            act(Editing.VALUES, buildJsonObject { put("layer", layer); put("fid", fid); put("values", values) })
        }
        loads++
    }

    // The rows picked go in one step; the layer starts being edited first, as for a value.
    fun delete(fids: List<Long>) = scope.launch {
        if (!layerEditing) layerEditing = act(Editing.START, buildJsonObject { put("layer", layer) })
        if (layerEditing && act(Editing.DELETE, buildJsonObject { put("layer", layer); putJsonArray("fids") { fids.forEach { add(JsonPrimitive(it)) } } })) {
            picked = emptySet()
            acted = true
        }
        loads++
    }

    fun move(m: RowsMove) = scope.launch {
        if (!layerEditing) layerEditing = act(Editing.START, buildJsonObject { put("layer", layer) })
        val ready = layerEditing && (m.toEditing || act(Editing.START, buildJsonObject { put("layer", m.to) }))
        val params = buildJsonObject { put("layer", layer); putJsonArray("fids") { m.fids.forEach { add(JsonPrimitive(it)) } }; put("to", m.to) }
        if (ready && act(if (m.copy) Editing.COPY else Editing.MOVE, params)) {
            picked = emptySet()
            acted = true
            // Nothing in this table shows that they were copied.
            if (m.copy) launch { snackbar.showSnackbar(copiedText.format(m.to)) }
        }
        loads++
    }

    // A move or a copy that would drop values asks first, as on the map; one that keeps them all goes ahead.
    fun requestMove(fids: List<Long>, to: String, copy: Boolean) = scope.launch {
        val listed = graph.invoke(Workspace.FEATURES, buildJsonObject { put("layer", to) })
        if (listed !is Outcome.Done) {
            problem = texts.of(listed)
            return@launch
        }
        val collection = listed.output.jsonObject
        val takes = formFields(collection).associate { it.name to it.field() }
        val lost = rows.orEmpty().filter { it.fid in fids }
            .flatMap { row -> row.properties.filter { (name, value) -> value !is JsonNull && takes[name]?.accepts(value) != true }.keys }
            .distinct()
        val m = RowsMove(to, fids, lost, (collection["editing"] as? JsonPrimitive)?.booleanOrNull == true, copy)
        if (lost.isEmpty()) move(m) else dropping = m
    }

    // The project's undo or redo, as on the map.
    fun step(action: String) = scope.launch {
        act(action, buildJsonObject { put("scope", Workspace.PROJECT_SCOPE) })
        loads++
    }

    BackHandler(enabled = query != null) { query = null }
    BackHandler(enabled = changing && query == null) { changing = false }
    BackHandler(enabled = picked.isNotEmpty()) { picked = emptySet() }
    val shown = remember(rows, fields, sorting, query, first) {
        val names = fields.map(FormField::name)
        val numbers = fields.indices.filter { fields[it].type in NUMBER_TYPES }.toSet()
        val kept = sorted(rows.orEmpty(), sorting).filter { matches(it.cells, query.orEmpty(), names, numbers) }
        if (first.isEmpty() || sorting != null) kept else kept.sortedBy { it.fid !in first }
    }
    // Only rows shown count as picked: a search that hides a picked row leaves it alone.
    val pickedRows = shown.filter { it.fid in picked }.map { it.fid }
    val widths = remember(fields, rows) { fields.mapIndexed { i, f -> columnWidth(listOf(f.name) + rows.orEmpty().map { it.cells[i] }) } }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            if (picked.isNotEmpty()) {
                TopAppBar(
                    title = { Text(pluralStringResource(R.plurals.files_picked, pickedRows.size, pickedRows.size)) },
                    navigationIcon = { IconButton(onClick = { picked = emptySet() }) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) } },
                    actions = {
                        val all = shown.map { it.fid }.toSet()
                        IconButton(onClick = { picked = if (picked.containsAll(all)) emptySet() else all }) {
                            Icon(Icons.Rounded.SelectAll, stringResource(R.string.files_pick_all))
                        }
                        IconButton(onClick = { copying = false; moving = pickedRows }, enabled = pickedRows.isNotEmpty()) {
                            Icon(Icons.Rounded.Layers, stringResource(R.string.move_to_layer))
                        }
                        IconButton(onClick = { deleting = pickedRows }, enabled = pickedRows.isNotEmpty()) {
                            Icon(Icons.Rounded.Delete, stringResource(R.string.delete))
                        }
                        // One button for those that put them elsewhere as well: with a fifth, a narrow phone has no room to say how many are picked.
                        MoreMenu(
                            listOf(
                                MoreItem(R.string.copy_to_layer, Icons.Rounded.ContentCopy, enabled = pickedRows.isNotEmpty()) { copying = true; moving = pickedRows },
                                MoreItem(R.string.calculate, Icons.Rounded.Calculate, enabled = pickedRows.isNotEmpty()) { calculating = pickedRows },
                                MoreItem(R.string.extract_picked, Icons.Rounded.LibraryAdd, enabled = pickedRows.isNotEmpty()) { extracting = pickedRows },
                                null,
                                MoreItem(R.string.geo_draw_stereonet, ChartKind.STEREONET.icon, enabled = pickedRows.isNotEmpty()) { onChart(ChartKind.STEREONET, pickedRows.toSet()) },
                                MoreItem(R.string.geo_draw_rose, ChartKind.ROSE.icon, enabled = pickedRows.isNotEmpty()) { onChart(ChartKind.ROSE, pickedRows.toSet()) },
                                MoreItem(R.string.geo_draw_stats, ChartKind.STATS.icon, enabled = pickedRows.isNotEmpty()) { onChart(ChartKind.STATS, pickedRows.toSet()) },
                                MoreItem(R.string.geo_draw_column, ChartKind.COLUMN.icon, enabled = pickedRows.isNotEmpty()) { onChart(ChartKind.COLUMN, pickedRows.toSet()) },
                                null,
                                MoreItem(R.string.layer_export, Icons.Rounded.SaveAlt, enabled = pickedRows.isNotEmpty() && graph.exportable(project)) { exportingRows = pickedRows },
                            ),
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                )
            } else if (query != null) {
                TopAppBar(
                    title = { SearchField(query.orEmpty(), onChange = { query = it }, hint = stringResource(R.string.table_search_hint)) },
                    navigationIcon = { IconButton(onClick = { query = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                    actions = {
                        if (!query.isNullOrEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, stringResource(R.string.files_clear)) }
                        // Still says values are being changed, and stops it.
                        if (changing) IconButton(onClick = { changing = false }) { Icon(Icons.Rounded.Check, stringResource(R.string.table_change_done)) }
                    },
                )
            } else {
                TopAppBar(
                    title = { Text(layer, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                    actions = {
                        // A table's rows are added here: there is no place on the map to add one at.
                        if (geometry == NO_SHAPES && rows != null && query == null) IconButton(onClick = { addRow() }) { Icon(Icons.Rounded.Add, stringResource(R.string.table_add_row)) }
                        if (changing || acted) {
                            IconButton(onClick = { step(ActionRegistry.UNDO) }, enabled = history.first) {
                                Icon(Icons.AutoMirrored.Rounded.Undo, stringResource(R.string.map_undo))
                            }
                            IconButton(onClick = { step(ActionRegistry.REDO) }, enabled = history.second) {
                                Icon(Icons.AutoMirrored.Rounded.Redo, stringResource(R.string.map_redo))
                            }
                        }
                        if (!rows.isNullOrEmpty()) {
                            IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Search, stringResource(R.string.files_search)) }
                            // Not beside the undo buttons as well: a narrow phone has no room for the layer's name then.
                            if (!changing && !acted) IconButton(onClick = { calculating = emptyList() }) { Icon(Icons.Rounded.Calculate, stringResource(R.string.calculate)) }
                            IconButton(onClick = { changing = !changing }) {
                                if (changing) {
                                    Icon(Icons.Rounded.Check, stringResource(R.string.table_change_done))
                                } else {
                                    Icon(Icons.Rounded.Edit, stringResource(R.string.table_change_values))
                                }
                            }
                            if (!changing && acted) MoreMenu(listOf(MoreItem(R.string.calculate, Icons.Rounded.Calculate) { calculating = emptyList() }))
                        }
                        if (!changing) HelpButton(Help.TABLE)
                    },
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (rows != null && failure == null) {
                Text(
                    listOfNotNull(
                        countText(geometry, total, rows.orEmpty().size.takeIf { filter != null && !filterBroken }),
                        filter?.let { if (filterBroken) stringResource(R.string.layer_filter_broken) else stringResource(R.string.layer_filter_shown, filterSummary(it)) },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (filterBroken) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // A table narrower than the screen gives its last column the rest.
                val spare = maxWidth - widths.fold(0.dp) { a, b -> a + b }
                val widths = if (spare > 0.dp && widths.isNotEmpty()) widths.dropLast(1) + (widths.last() + spare) else widths
                when {
                    failure != null -> Message(failure!!)
                    rows == null -> Unit
                    rows!!.isEmpty() -> Message(stringResource(R.string.no_features))
                    shown.isEmpty() -> Message(stringResource(R.string.table_no_matches))
                    else -> Column(Modifier.fillMaxHeight().horizontalScroll(rememberScrollState())) {
                        LazyColumn(Modifier.width(widths.fold(0.dp) { a, b -> a + b })) {
                            stickyHeader {
                                Row(Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                                    fields.forEachIndexed { i, f ->
                                        Row(
                                            Modifier.width(widths[i]).clickable {
                                                sorting = when {
                                                    sorting?.column != i -> Sorting(i, true)
                                                    sorting!!.ascending -> Sorting(i, false)
                                                    else -> null
                                                }
                                            }.padding(horizontal = 12.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                f.name,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            sorting?.takeIf { it.column == i }?.let {
                                                Icon(
                                                    if (it.ascending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                                                    stringResource(if (it.ascending) R.string.sorted_up else R.string.sorted_down),
                                                    modifier = Modifier.padding(start = 4.dp).size(16.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            items(shown, key = { it.fid }) { row ->
                                val rowModifier = when {
                                    changing -> Modifier
                                    else -> Modifier.combinedClickable(
                                        onLongClick = { picked = picked + row.fid },
                                        onClick = {
                                            if (picked.isEmpty()) {
                                                onFeature(row.fid)
                                            } else {
                                                picked = if (row.fid in picked) picked - row.fid else picked + row.fid
                                            }
                                        },
                                    ).then(if (row.fid in picked) Modifier.background(MaterialTheme.colorScheme.secondaryContainer).semantics { selected = true } else Modifier)
                                }
                                Row(rowModifier) {
                                    row.cells.forEachIndexed { i, value ->
                                        // Not the fid, which is GeoPackage's, nor values a form does not set either.
                                        val tappable = changing && i > 0 && settable(fields[i].type)
                                        Text(
                                            value,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.width(widths[i])
                                                .then(if (tappable) Modifier.clickable { changed = row.fid to i } else Modifier)
                                                .padding(horizontal = 12.dp, vertical = 14.dp),
                                        )
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }
        }
    }
    changed?.let { (fid, i) ->
        val field = fields.getOrNull(i)
        val row = rows?.firstOrNull { it.fid == fid }
        if (field != null && row != null) {
            ValueDialog(field, row.values[i], onDismiss = { changed = null }) { text ->
                changed = null
                change(fid, field, text)
            }
        }
    }
    deleting?.let { fids ->
        AppDialog(
            onDismissRequest = { deleting = null },
            title = { Text(pluralStringResource(R.plurals.table_delete_title, fids.size, fids.size)) },
            text = { Text(stringResource(R.string.feature_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    delete(fids)
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    moving?.let { fids ->
        var picked by remember { mutableStateOf("") }
        val to = others.pickedBy(picked) { it.name }
        AppDialog(
            onDismissRequest = { moving = null },
            title = { Text(stringResource(if (copying) R.string.copy_to_layer else R.string.move_to_layer)) },
            text = {
                PickList(stringResource(if (copying) R.string.copy_title else R.string.move_title), others.map { it.name }, picked, required = true, empty = stringResource(R.string.table_move_none)) { picked = it }
            },
            confirmButton = {
                TextButton(enabled = to != null, onClick = {
                    moving = null
                    if (to != null) requestMove(fids, to.name, copying)
                }) { Text(stringResource(if (copying) R.string.files_copy else R.string.files_move)) }
            },
            dismissButton = { TextButton(onClick = { moving = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    dropping?.let { m ->
        AppDialog(
            onDismissRequest = { dropping = null },
            title = { Text(stringResource(if (m.copy) R.string.copy_drops_title else R.string.move_drops_title)) },
            text = { Text(stringResource(R.string.move_drops_body, m.to, m.lost.joinToString("、"))) },
            confirmButton = {
                TextButton(onClick = {
                    dropping = null
                    move(m)
                }) { Text(stringResource(if (m.copy) R.string.copy_anyway else R.string.move_anyway)) }
            },
            dismissButton = { TextButton(onClick = { dropping = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    calculating?.let { fids ->
        CalculateDialog(
            graph, layer, fields.drop(1), filtered = filter != null, picked = fids,
            onChanged = {
                acted = true
                loads++
            },
            onDismiss = { calculating = null },
        )
    }
    extracting?.let { fids ->
        ExtractDialog(
            graph, layer, fids = fids,
            onRan = {
                picked = emptySet()
                loads++
            },
            onDismiss = { extracting = null },
            onTable = onTable,
            onZoom = onZoom,
        )
    }
    exportingRows?.let { fids ->
        // The rows picked, alone, in a format chosen from the list (ADR 0004).
        ExportSheet(
            title = pluralStringResource(R.plurals.export_picked_title, fids.size, fids.size),
            geometry = geometry,
            wholeProject = false,
            onPick = { format, _ ->
                exportingRows = null
                scope.launch {
                    val params = buildJsonObject {
                        put("format", format.id)
                        put("layer", layer)
                        put("language", AppLanguage.speaking(context))
                        putJsonArray("fids") { fids.forEach { add(it) } }
                    }
                    val done = graph.invoke(Workspace.EXPORT, params)
                    if (done is Outcome.Done) {
                        lostInGbk = unencodableOf(done.output.jsonObject)
                        leftOut = leftOutOf(context, done.output.jsonObject)
                        exported = java.io.File(done.output.jsonObject.getValue("path").jsonPrimitive.content)
                    } else {
                        problem = texts.of(done)
                    }
                }
            },
            onDismiss = { exportingRows = null },
        )
    }
    exported?.let { file ->
        val title = stringResource(R.string.share_title)
        AppDialog(
            onDismissRequest = { exported = null },
            icon = { Icon(Icons.Rounded.SaveAlt, null) },
            text = { Text(listOfNotNull(exportedText(file.path, lostInGbk), leftOut).joinToString("\n\n")) },
            confirmButton = {
                TextButton(onClick = {
                    exported = null
                    share(context, file, title)
                }) { Text(stringResource(R.string.share)) }
            },
            dismissButton = { TextButton(onClick = { exported = null }) { Text(stringResource(R.string.ok)) } },
        )
    }
    problem?.let { message ->
        AppDialog(
            onDismissRequest = { problem = null },
            confirmButton = { TextButton(onClick = { problem = null }) { Text(stringResource(R.string.ok)) } },
            text = { Text(message) },
        )
    }
}

/** Changes one value, [field]'s, from [initial] as a form keeps it; it saves a change with nothing wrong in it. */
@Composable
private fun ValueDialog(field: FormField, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember(field, initial) { mutableStateOf(initial) }
    var picking by remember { mutableStateOf(false) }
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.table_change_value)) },
        text = { FieldInput(field, text, onChange = { text = it }, onPick = { picking = true }) },
        confirmButton = {
            TextButton(onClick = { onSave(text) }, enabled = text != initial && valueProblem(field, text) == null) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
    if (picking) {
        FieldPicker(field, text, onDismiss = { picking = false }) {
            text = it
            picking = false
        }
    }
}

@Composable
private fun Message(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// A value as the table shows it: empty for none, yes or no for a boolean, a date and time where the phone is.
private fun cell(text: String, type: String, yes: String, no: String, locale: Locale): String {
    if (text.isEmpty()) return ""
    return when (type) {
        "boolean" -> if (text == "true" || text == "1") yes else no
        else -> shownDateTime(type, text, locale)
    }
}

// Dates and times sort by their moments, numbers as numbers, the rest as text; empty cells go last either way.
private fun sorted(rows: List<TableRow>, sorting: Sorting?): List<TableRow> {
    sorting ?: return rows
    val i = sorting.column
    val (empty, filled) = rows.partition { it.cells[i].isEmpty() }
    val numeric = filled.all { it.cells[i].toDoubleOrNull() != null }
    val timed = filled.all { it.moments[i] != null }
    val collator = Collator.getInstance()
    val ordered = when {
        timed -> filled.sortedBy { it.moments[i] }
        numeric -> filled.sortedBy { it.cells[i].toDouble() }
        else -> filled.sortedWith { a, b -> collator.compare(a.cells[i], b.cells[i]) }
    }
    return (if (sorting.ascending) ordered else ordered.reversed()) + empty
}

// Wide enough for a column's longest text and the header's sort arrow, within limits; wide characters such as Chinese count double.
private fun columnWidth(texts: List<String>): Dp {
    val longest = texts.maxOfOrNull { t -> t.sumOf { c -> if (c.code > 0x2E80) 2 else 1 } } ?: 0
    return (longest * 8 + 52).coerceIn(88, 260).dp
}
