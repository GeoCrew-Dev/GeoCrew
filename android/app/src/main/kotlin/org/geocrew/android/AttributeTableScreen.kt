package org.geocrew.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FindReplace
import androidx.compose.material.icons.rounded.Functions
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.ViewColumn
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.ZoomInMap
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.text.Normalizer
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.TableLines
import org.geocrew.core.project.TableLook
import org.geocrew.core.project.TableSort
import org.geocrew.core.project.TableTotal
import org.geocrew.core.project.sample.FirstStep
import org.geocrew.core.project.tableText
import org.geocrew.storage.ChildActions
import org.geocrew.storage.FormActions
import org.geocrew.storage.NO_SHAPES
import org.geocrew.storage.TableActions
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

/** Rows picked to move to layer [to], or to [copy] there: the values its fields do not take ([lost]), whether it is being edited, and how many records under them stay ([staying], ADR 0026). */
private data class RowsMove(val to: String, val fids: List<Long>, val lost: List<String>, val toEditing: Boolean, val copy: Boolean, val staying: Int)

// The fid column's header, the name GeoPackage gives it.
private const val FID = "fid"

// The type of the column that says whose a record is, which is no field of the layer.
private const val OWNER = "owner"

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

/** The rows of a table as they are shown: which of [rows] in what order and groups, under the heads of [fields], how wide each column is for what is in it ([natural]), and what their numbers come to. */
private class Arranged(val rows: List<TableRow>, val fields: List<FormField>, val natural: List<Dp>, val table: TableLines, val group: String?, val totals: GridTotals?, val groupTotals: List<GridTotals>, val order: Any) {
    val fids: List<Long> = table.rows.map { rows[it].fid }

    /** What the groups have in common: as many as rows when no two are alike, so worked out once. */
    val groupTexts: Set<String> = table.groups.mapTo(HashSet()) { it.text }
}

/**
 * [rows] that hold [query], in the order [look] has, those in [first] before
 * the others; a hundred thousand of them take a while, so off the screen's
 * thread: [check] is called now and then and may throw to stop.
 */
private fun arranged(rows: List<TableRow>, fields: List<FormField>, natural: List<Dp>, look: TableLook, query: String, first: Set<Long>, check: () -> Unit): Arranged {
    val names = fields.map(FormField::name)
    val numbers = fields.indices.filter { fields[it].type in NUMBER_TYPES }.toSet()
    val held = if (query.isBlank()) IntArray(rows.size) { it } else rows.indices.filter { if (it and 0xFFF == 0) check(); matches(rows[it].cells, query, names, numbers) }.toIntArray()
    val columns = HashMap<String, TableLines.Companion.Column>()
    fun column(name: String) = names.indexOf(name).takeIf { it >= 0 }?.let { i ->
        columns.getOrPut(name) { TableLines.Companion.Column(if (fields[i].type == "datetime") ({ r -> rows[r].moments[i] }) else null) { r -> rows[r].cells[i] } }
    }
    val group = look.group?.takeIf { it in names }
    val sorted = TableLines.of(held, look.sorts.mapNotNull { s -> column(s.column)?.let { it to s.ascending } }, group?.let(::column), check = check)
    val table = if (first.isEmpty() || group != null) sorted else sorted.rows.partition { rows[it].fid in first }.let { (a, b) -> TableLines((a + b).toIntArray()) }
    fun totals(from: Int, to: Int): GridTotals = fields.mapIndexed { i, f ->
        if (i !in numbers || i == 0 || !TableTotal.adds(f.name)) null else TableTotal.of((from until to).asSequence().map { rows[table.rows[it]].values[i] }.asIterable(), check)
    }
    return Arranged(
        rows, fields, natural, table, group,
        if (look.totals) totals(0, table.rows.size) else null,
        if (look.totals) table.groups.map { totals(it.from, it.to) } else emptyList(),
        look.sorts to group,
    )
}

/** How many characters are put on the clipboard at most: Android hands them over in one piece of a megabyte, and stops an app that gives it more. */
private const val MOST_COPIED = 200_000

/**
 * A layer's features as a table, one column per field, as edited (layer.features,
 * ADR 0010). A tap on a header sorts by it, a long press opens what else is done with its column, and how the table is laid out is
 * kept with the project (layer.table); a tap on a row shows the feature on the map.
 * The search in the top bar keeps the rows that hold what is typed. With values
 * being changed, a tap on a cell changes its value as the feature's form does
 * (feature.values, ADR 0005), and the project's undo and redo are at hand.
 * A long press on a row starts picking rows, to delete them (feature.delete) or
 * move or copy them to another layer of the same kind (feature.move, feature.copy), each in one step of undo.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttributeTableScreen(graph: AppGraph, project: String, layer: String, onBack: () -> Unit, onFeature: (Long) -> Unit, onTable: (String) -> Unit, onZoom: (String) -> Unit) {
    var fields by remember { mutableStateOf<List<FormField>>(emptyList()) }
    var rows by remember { mutableStateOf<List<TableRow>?>(null) }
    // How wide each column is for what is in it.
    var natural by remember { mutableStateOf<List<Dp>>(emptyList()) }
    var look by remember { mutableStateOf(TableLook()) }
    // Whether that was read: a table that could not be read the first time is laid out as it was left once it can.
    var laid by remember { mutableStateOf(false) }
    // The groups closed, by what they have in common.
    var closed by remember { mutableStateOf<Set<String>>(emptySet()) }
    var columnsOpen by rememberSaveable { mutableStateOf(false) }
    // Finding and replacing: the column it was opened from, none for the user to choose, and the rows picked.
    var replacing by remember { mutableStateOf<Pair<String, List<Long>>?>(null) }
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
    val clipboard = LocalClipboardManager.current
    // After rows were deleted or moved here, undo and redo stay at hand.
    var acted by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val copiedText = stringResource(R.string.files_copied)
    val yes = stringResource(R.string.yes)
    val no = stringResource(R.string.no)
    val tooBig = stringResource(R.string.layer_too_big)
    val ownerGone = stringResource(R.string.records_gone)
    val tooMuch = stringResource(R.string.table_copy_too_much)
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
        val read = shownFields(collection)
        // Laid out as it was left. While it is open here nothing else changes that.
        if (!laid) look = TableLook.of(((graph.invoke(TableActions.LOOK, buildJsonObject { put("layer", layer) }) as? Outcome.Done)?.output as? JsonObject)?.get("look"))
        laid = true
        // The fid first, as QGIS shows it: a layer without fields still lists its features.
        // A table of records says beside each whose it is, in a column called as the layer they are under.
        val owners = ((graph.invoke(ChildActions.OWNERS, buildJsonObject { put("layer", layer) }) as? Outcome.Done)?.output as? JsonObject)?.let(::recordOwners)
        val ownerHead = owners?.let { (of, _) -> FormField(generateSequence(1) { it + 1 }.map { if (it == 1) of else "$of $it" }.first { n -> n != FID && read.none { it.name == n } }, OWNER) }
        val heads = listOfNotNull(FormField(FID, "integer64"), ownerHead) + read
        val (made, wide) = withContext(Dispatchers.Default) {
            val made = collection["features"]?.jsonArray.orEmpty().mapNotNull { f ->
                val feature = f.jsonObject
                val fid = (feature["id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                val properties = feature["properties"] as? JsonObject
                val raw = read.map { fieldText(properties?.get(it.name)) }
                // The owner's place: nothing where the layer holds no records.
                val whose = if (owners == null) emptyList() else listOf(owners.second[fid]?.let { it.feature ?: ownerGone }.orEmpty())
                TableRow(
                    fid,
                    listOf(fid.toString()) + whose + read.mapIndexed { i, f -> cell(raw[i], f.type, yes, no, locale) },
                    listOf(fid.toString()) + whose + raw,
                    listOf<Instant?>(null) + whose.map { null } + read.mapIndexed { i, f -> if (f.type == "datetime") instantOf(raw[i]) else null },
                    properties ?: JsonObject(emptyMap()),
                )
            }
            made to heads.mapIndexed { i, f -> columnWidth(f.name, made.asSequence().map { it.cells[i] }) }
        }
        natural = wide
        fields = heads
        rows = made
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

    // A row with nothing in it but what the layer fills in, for the rest to be written here.
    fun addRow() = scope.launch {
        if (!layerEditing) layerEditing = act(Editing.START, buildJsonObject { put("layer", layer) })
        val given = ((graph.invoke(FormActions.DEFAULTS, buildJsonObject { put("layer", layer) }) as? Outcome.Done)?.output as? JsonObject)?.get("values")
        if (layerEditing && act(Editing.ADD, buildJsonObject { put("layer", layer); given?.let { put("properties", it) } })) changing = true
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
        // The records under them go too: their tables are edited with it.
        val under = if (layerEditing) recordsUnder(graph, layer, fids).keys else emptySet()
        for (table in under) {
            val started = graph.invoke(Editing.START, buildJsonObject { put("layer", table) })
            if (started is Outcome.Done || (started as? Outcome.Failed)?.code == "editing") continue
            problem = texts.of(started)
            return@launch
        }
        if (layerEditing && act(if (under.isEmpty()) Editing.DELETE else ChildActions.DELETE, buildJsonObject { put("layer", layer); putJsonArray("fids") { fids.forEach { add(JsonPrimitive(it)) } } })) {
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
        val own = fields.map { it.name }.toSet()
        val lost = rows.orEmpty().filter { it.fid in fids }
            .flatMap { row -> row.properties.filter { (name, value) -> value !is JsonNull && name in own && takes[name]?.accepts(value) != true }.keys }
            .distinct()
        val m = RowsMove(to, fids, lost, (collection["editing"] as? JsonPrimitive)?.booleanOrNull == true, copy, if (copy) 0 else recordsUnder(graph, layer, fids).values.sum())
        if (lost.isEmpty() && m.staying == 0) move(m) else dropping = m
    }

    // How the table is laid out, here at once and kept with the project.
    fun lay(to: TableLook) {
        if (to.group != look.group) closed = emptySet()
        // The rows that came picked from the map stand first only until the user says otherwise.
        if (to.sorts != look.sorts || to.group != look.group) first = emptySet()
        look = to
        scope.launch { graph.invoke(TableActions.LOOK, buildJsonObject { put("layer", layer); put("look", to.json()) }) }
    }

    // The project's undo or redo, as on the map.
    fun step(action: String) = scope.launch {
        act(action, buildJsonObject { put("scope", Workspace.PROJECT_SCOPE) })
        loads++
    }

    BackHandler(enabled = query != null) { query = null }
    BackHandler(enabled = changing && query == null) { changing = false }
    BackHandler(enabled = picked.isNotEmpty()) { picked = emptySet() }
    // What is shown stays until the rows are in their new order.
    val now by produceState<Arranged?>(null, rows, natural, look.sorts, look.group, look.totals, query, first) {
        val all = rows ?: return@produceState
        value = withContext(Dispatchers.Default) { arranged(all, fields, natural, look, query.orEmpty(), first) { ensureActive() } }
    }
    val shown = now?.fids.orEmpty()
    // Only rows shown count as picked: a search that hides a picked row leaves it alone.
    val pickedRows = remember(now, picked) { if (picked.isEmpty()) emptyList() else shown.filter { it in picked } }

    // Puts rows [fids] on the clipboard as they are shown, the columns' names first; of a team's online project only what may leave it (protocol v1 4.9).
    fun copyText(fids: List<Long>?) = scope.launch {
        val from = now ?: return@launch
        val columns = look.places(from.fields.map(FormField::name))
        val (text, count, left) = withContext(Dispatchers.Default) {
            val kept = graph.notTaken(project, layer)
            val wanted = fids?.toSet()
            val taken = from.table.rows.map { from.rows[it] }.filter { wanted == null || it.fid in wanted }.partition { kept != null && it.fid !in kept }
            val out = StringBuilder()
            val lines = tableText(sequenceOf(columns.map { from.fields[it].name }) + taken.first.asSequence().map { r -> columns.map { r.cells[it] } })
            for (line in lines) {
                if (out.length + line.length > MOST_COPIED) return@withContext Triple(null, 0, 0)
                if (out.isNotEmpty()) out.append('\n')
                out.append(line)
            }
            Triple(out.toString(), taken.first.size, taken.second.size)
        }
        if (text == null) {
            problem = tooMuch
            return@launch
        }
        if (count > 0) clipboard.setText(AnnotatedString(text))
        val said = listOfNotNull(
            context.resources.getQuantityString(R.plurals.table_copied, count, count).takeIf { count > 0 },
            context.resources.getQuantityString(R.plurals.table_copy_left, left, left).takeIf { left > 0 },
        )
        picked = emptySet()
        if (left > 0) problem = said.joinToString("\n") else snackbar.showSnackbar(said.joinToString())
    }

    // What is done with a column, from its head.
    fun menuOf(c: GridColumn): List<MoreItem?> {
        val sorted = look.sorts.firstOrNull { it.column == c.name }
        // Its own width, not with what the last column of a narrow table gets besides.
        val wide = look.widths[c.name] ?: now?.natural?.getOrNull(c.place)?.value?.toInt() ?: c.width.value.toInt()
        fun wider(by: Int) = lay(look.copy(widths = look.widths + (c.name to (wide + by).coerceIn(TableLook.WIDTHS))))
        return listOfNotNull(
            MoreItem(R.string.sorted_up, Icons.Rounded.ArrowUpward, checked = sorted?.ascending == true) { lay(look.copy(sorts = listOf(TableSort(c.name)))) },
            MoreItem(R.string.sorted_down, Icons.Rounded.ArrowDownward, checked = sorted?.ascending == false) { lay(look.copy(sorts = listOf(TableSort(c.name, false)))) },
            MoreItem(R.string.table_sort_then, Icons.AutoMirrored.Rounded.Sort) { lay(look.then(c.name)) }.takeIf { sorted == null && look.sorts.isNotEmpty() },
            MoreItem(if (look.group == c.name) R.string.table_ungroup else R.string.table_group, Icons.Rounded.AccountTree) { lay(look.copy(group = if (look.group == c.name) null else c.name)) },
        ) + null + listOf(
            MoreItem(R.string.table_pin, Icons.Rounded.PushPin, checked = c.pinned) { lay(look.copy(pinned = if (c.pinned) look.pinned - c.name else look.pinned + c.name)) },
            MoreItem(R.string.table_hide, Icons.Rounded.VisibilityOff, enabled = look.places(fields.map(FormField::name)).size > 1) { lay(look.copy(hidden = look.hidden + c.name)) },
            MoreItem(R.string.table_wider, Icons.Rounded.ZoomOutMap, enabled = wide < TableLook.WIDTHS.last) { wider(48) },
            MoreItem(R.string.table_narrower, Icons.Rounded.ZoomInMap, enabled = wide > TableLook.WIDTHS.first) { wider(-48) },
        ) + if (fields.firstOrNull { it.name == c.name }?.let(::replaceable) == true && c.place > 0) listOf(null, MoreItem(R.string.table_replace, Icons.Rounded.FindReplace) { replacing = c.name to emptyList() }) else emptyList()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            if (picked.isNotEmpty()) {
                TopAppBar(
                    title = { Text(pluralStringResource(R.plurals.files_picked, pickedRows.size, pickedRows.size)) },
                    navigationIcon = { IconButton(onClick = { picked = emptySet() }) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) } },
                    actions = {
                        val all = shown.toSet()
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
                                MoreItem(R.string.table_copy_text, Icons.Rounded.ContentPaste, enabled = pickedRows.isNotEmpty() && graph.exportable(project)) { copyText(pickedRows) },
                                MoreItem(R.string.table_replace, Icons.Rounded.FindReplace, enabled = pickedRows.isNotEmpty()) { replacing = "" to pickedRows },
                                MoreItem(R.string.calculate, Icons.Rounded.Calculate, enabled = pickedRows.isNotEmpty()) { calculating = pickedRows },
                                MoreItem(R.string.extract_picked, Icons.Rounded.LibraryAdd, enabled = pickedRows.isNotEmpty()) { extracting = pickedRows },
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
                            IconButton(onClick = { changing = !changing }) {
                                if (changing) {
                                    Icon(Icons.Rounded.Check, stringResource(R.string.table_change_done))
                                } else {
                                    Icon(Icons.Rounded.Edit, stringResource(R.string.table_change_values))
                                }
                            }
                            if (!changing) MoreMenu(
                                listOf(
                                    MoreItem(R.string.table_replace, Icons.Rounded.FindReplace) { replacing = "" to emptyList() },
                                    MoreItem(R.string.calculate, Icons.Rounded.Calculate) { calculating = emptyList() },
                                    MoreItem(R.string.table_copy_text, Icons.Rounded.ContentPaste, enabled = shown.isNotEmpty() && graph.exportable(project)) { copyText(null) },
                                    null,
                                    MoreItem(R.string.table_columns, Icons.Rounded.ViewColumn) { columnsOpen = true },
                                    MoreItem(R.string.table_totals, Icons.Rounded.Functions, checked = look.totals) { lay(look.copy(totals = !look.totals)) },
                                ) + if (now?.group == null) emptyList() else listOf(
                                    now!!.groupTexts.let { all ->
                                        if (closed.containsAll(all)) MoreItem(R.string.table_open_all, Icons.Rounded.UnfoldMore) { closed = emptySet() } else MoreItem(R.string.table_close_all, Icons.Rounded.UnfoldLess) { closed = all }
                                    },
                                    MoreItem(R.string.table_ungroup, Icons.Rounded.AccountTree) { lay(look.copy(group = null)) },
                                ),
                            )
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
            val table = now
            when {
                failure != null -> Message(failure!!)
                rows == null || table == null -> Unit
                rows!!.isEmpty() -> Message(stringResource(R.string.no_features))
                shown.isEmpty() -> Message(stringResource(R.string.table_no_matches))
                else -> TableGrid(
                    columns = { page -> gridColumns(table.fields.map(FormField::name), table.natural, look, page) },
                    table = table.table,
                    order = table.order,
                    lines = remember(table, closed) { table.table.lines(closed, table.totals != null) },
                    cells = { table.rows[it].cells },
                    fid = { table.rows[it].fid },
                    picked = picked,
                    grouped = table.group,
                    closed = closed,
                    totals = table.totals,
                    groupTotals = table.groupTotals,
                    onGroup = { closed = if (it in closed) closed - it else closed + it },
                    onSort = { lay(look.tapped(it.name)) },
                    onWidth = { c, width -> lay(look.copy(widths = look.widths + (c.name to width))) },
                    menu = ::menuOf,
                    // Not the fid, which is GeoPackage's, nor values a form does not set either.
                    cellTap = if (changing) ({ row, i -> if (i > 0 && settable(table.fields[i].type)) ({ changed = table.rows[row].fid to i }) else null }) else null,
                    onRow = { row ->
                        val fid = table.rows[row].fid
                        if (picked.isEmpty()) onFeature(fid) else picked = if (fid in picked) picked - fid else picked + fid
                    },
                    onHold = { picked = picked + table.rows[it].fid },
                )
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
        val under by produceState<Int?>(null, fids) { value = recordsUnder(graph, layer, fids).values.sum() }
        AppDialog(
            onDismissRequest = { deleting = null },
            title = { Text(pluralStringResource(R.plurals.table_delete_title, fids.size, fids.size)) },
            text = { Text(listOfNotNull(under?.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.records_go_too, it, it) }, stringResource(R.string.feature_delete_body)).joinToString("\n")) },
            confirmButton = {
                TextButton(enabled = under != null, onClick = {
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
            title = { Text(stringResource(if (m.copy) R.string.copy_drops_title else if (m.lost.isEmpty()) R.string.records_stay_title else R.string.move_drops_title)) },
            text = { MoveDropsText(m.to, m.lost, m.staying) },
            confirmButton = {
                TextButton(onClick = {
                    dropping = null
                    move(m)
                }) { Text(stringResource(if (m.copy) R.string.copy_anyway else R.string.move_anyway)) }
            },
            dismissButton = { TextButton(onClick = { dropping = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    // The layer's own fields, without the columns made for the table.
    val own = fields.filter { it.type != OWNER }.drop(1)
    if (columnsOpen) TableColumnsDialog(fields.map(FormField::name), look, onLook = ::lay, onDismiss = { columnsOpen = false })
    replacing?.let { (field, fids) ->
        ReplaceDialog(
            graph, layer, own, field, filtered = filter != null, shown = shown.takeIf { !query.isNullOrBlank() }, picked = fids,
            onChanged = {
                acted = true
                loads++
            },
            onDismiss = { replacing = null },
        )
    }
    calculating?.let { fids ->
        CalculateDialog(
            graph, layer, own, filtered = filter != null, picked = fids,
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

// Wide enough for a column's longest text and the header's sort arrow, within limits; wide characters such as Chinese count double.
private fun columnWidth(name: String, cells: Sequence<String>): Dp {
    val longest = (sequenceOf(name) + cells).maxOf { t -> t.sumOf { c -> if (c.code > 0x2E80) 2 else 1 } }
    return (longest * 8 + 52).coerceIn(88, 260).dp
}
