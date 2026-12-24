package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Templates
import org.geocrew.storage.ReportActions
import org.geocrew.storage.Workspace

/** Which days a notebook is of. */
internal enum class NotebookDays(val label: Int) { ALL(R.string.geo_book_all_days), TODAY(R.string.geo_book_today), PICKED(R.string.geo_book_pick_days) }

/** What is chosen for a notebook, as report.notebook takes it. */
internal fun notebookParams(
    layers: List<String>, days: NotebookDays, from: LocalDate?, to: LocalDate?, today: LocalDate, dateField: String, routeField: String, fields: List<String>?, across: Int, maps: Boolean,
    coordinates: String, format: String, title: String, language: String,
): JsonObject = buildJsonObject {
    putJsonArray("layers") { layers.forEach { add(it) } }
    val (first, last) = when (days) { NotebookDays.ALL -> null to null; NotebookDays.TODAY -> today to today; NotebookDays.PICKED -> from to to }
    first?.let { put("from", it.toString()) }
    last?.let { put("to", it.toString()) }
    if (dateField.isNotEmpty()) put("date_field", dateField)
    if (routeField.isNotEmpty()) put("route_field", routeField)
    fields?.let { all -> putJsonArray("fields") { all.forEach { add(it) } } }
    put("across", across)
    put("maps", maps)
    put("coordinates", coordinates)
    put("format", format)
    if (title.isNotBlank()) put("title", title.trim())
    put("language", language)
}

/** The field notebook of [project] to make (ADR 0027): which layers, days and fields, how large the photos, Word or PDF; then where it went, to share. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NotebookScreen(graph: AppGraph, project: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The project's layers with their fields.
    var layers by remember { mutableStateOf<List<Pair<String, List<FormField>>>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var picked by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var days by rememberSaveable { mutableStateOf(NotebookDays.ALL) }
    var from by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    var to by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    var dateField by rememberSaveable { mutableStateOf("") }
    var routeField by rememberSaveable { mutableStateOf("") }
    // The fields taken out: a field added to a layer later is written unless it is taken out too.
    var without by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var across by rememberSaveable { mutableIntStateOf(2) }
    var maps by rememberSaveable { mutableStateOf(true) }
    var coordinates by rememberSaveable { mutableStateOf("degrees") }
    var format by rememberSaveable { mutableStateOf("pdf") }
    var title by rememberSaveable { mutableStateOf("") }
    var pickingFrom by remember { mutableStateOf(false) }
    var pickingTo by remember { mutableStateOf(false) }
    var work by remember { mutableStateOf<LongWork?>(null) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var made by remember { mutableStateOf<JsonObject?>(null) }
    // The filters that are on, by layer: what they leave out is not in the notebook.
    var filters by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val noDates = stringResource(R.string.geo_book_no_dates)
    val nothing = stringResource(R.string.geo_book_nothing)
    val texts = FailureTexts(unsaved = stringResource(R.string.geo_book_unsaved), failed = failures(), start = stringResource(R.string.start_failed))

    LaunchedEffect(project) {
        val opened = graph.open(project)
        if (opened !is Outcome.Done) {
            failure = texts.of(opened)
            layers = emptyList()
            return@LaunchedEffect
        }
        val listed = listedLayers(opened.output.jsonObject)
        filters = listed.mapNotNull { l -> l.filter?.let { l.name to it } }.toMap()
        val found = listed.map { l ->
            val info = (graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", l.name) }) as? Outcome.Done)?.output as? JsonObject
            l.name to formFields(info)
        }
        layers = found
        picked = picked.filter { p -> found.any { it.first == p } }.ifEmpty { listOfNotNull(found.singleOrNull()?.first) }
    }

    val mine = layers.orEmpty().filter { it.first in picked }
    val fields = mine.flatMap { it.second }.distinctBy { it.name }
    val dates = fields.filter { it.type == "date" || it.type == "datetime" }.map { it.name }
    // Layers with several dates: by which one a record goes has to be said, and one name may not be in all of them.
    val unsure = mine.filter { (_, f) -> f.count { it.type == "date" || it.type == "datetime" } > 1 && f.none { it.name == dateField } && Templates.TRACK.column(Templates.STARTED, f.map { it.name }) == null }.map { it.first }
    // The name stands at the head of each record, whatever is chosen here.
    val names = mine.mapNotNull { (_, f) -> Templates.all.firstNotNullOfOrNull { t -> t.column(Templates.NAME, f.map { it.name }) } }.toSet()
    val written = fields.map { it.name }.filter { it !in names && it != routeField && it != dateField }
    val rightDays = days != NotebookDays.PICKED || ((from != null || to != null) && !(from != null && to != null && from!! > to!!))
    val exportable = graph.exportable(project)

    fun make() = scope.launch {
        progress = null
        val run = LongWork { at, of -> progress = at to of }
        work = run
        val kept = without.filter { it in written }
        val params = notebookParams(
            layers.orEmpty().map { it.first }.filter { it in picked }, days, from, to, LocalDate.now(), dateField.takeIf { it in dates }.orEmpty(), routeField.takeIf { r -> fields.any { it.name == r } }.orEmpty(),
            if (kept.isEmpty()) null else written - kept.toSet(), across, maps, coordinates, format, title, AppLanguage.speaking(context),
        )
        try {
            val outcome = withContext(LongWork.current.asContextElement(run)) { graph.invoke(ReportActions.NOTEBOOK, params) }
            if (outcome is Outcome.Done) {
                made = outcome.output.jsonObject
            } else {
                failure = when ((outcome as? Outcome.Failed)?.code) {
                    ReportActions.NO_DATES -> noDates
                    Workspace.NOTHING_TO_EXPORT -> nothing
                    else -> texts.of(outcome)
                }
            }
        } catch (_: LongWork.Stopped) {
            // Nothing is left of it, and nothing to say.
        } finally {
            work = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.geo_book)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    HelpButton(Help.NOTEBOOK)
                    // At the top, where the keyboard never lies over it.
                    Button(onClick = { make() }, enabled = picked.isNotEmpty() && rightDays && (unsure.isEmpty() || dateField.isNotEmpty()) && exportable && work == null, modifier = Modifier.padding(end = 12.dp)) { Text(stringResource(R.string.geo_book_make)) }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (!exportable) Text(stringResource(R.string.failure_online_project), color = MaterialTheme.colorScheme.error)
                if (layers?.isEmpty() == true && failure == null) Text(stringResource(R.string.tool_no_layer))
                Choices(stringResource(R.string.geo_book_layers), layers.orEmpty().map { (n, _) -> Triple(n, n in picked) { picked = if (n in picked) picked - n else picked + n } })
                if (picked.isEmpty() && !layers.isNullOrEmpty()) Text(stringResource(R.string.geo_book_pick_layers), style = MaterialTheme.typography.bodySmall)
                FilterNotes(picked.mapNotNull { n -> filters[n]?.let { n to it } })

                Column {
                    Choices(stringResource(R.string.geo_book_days), NotebookDays.entries.map { d -> Triple(stringResource(d.label), days == d) { days = d } })
                    if (days == NotebookDays.PICKED) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AssistChip(onClick = { pickingFrom = true }, label = { Text(stringResource(R.string.geo_book_from, from?.toString() ?: stringResource(R.string.geo_book_any_day))) })
                            AssistChip(onClick = { pickingTo = true }, label = { Text(stringResource(R.string.geo_book_to, to?.toString() ?: stringResource(R.string.geo_book_any_day))) })
                        }
                        if (from != null && to != null && from!! > to!!) Text(stringResource(R.string.geo_book_wrong_days), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (dates.isNotEmpty()) {
                    PickList(stringResource(R.string.geo_book_date_field), dates, dateField.takeIf { it in dates }.orEmpty(), required = false, empty = "", none = stringResource(R.string.geo_book_date_auto)) { dateField = it }
                    if (unsure.isNotEmpty()) {
                        val which = unsure.joinToString(stringResource(R.string.list_separator))
                        Text(
                            stringResource(if (dateField.isEmpty()) R.string.geo_book_which_date else R.string.geo_book_other_date, which), style = MaterialTheme.typography.bodySmall,
                            color = if (dateField.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (picked.isNotEmpty()) {
                    Text(stringResource(R.string.geo_book_by_photos), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (fields.isNotEmpty()) {
                    PickList(stringResource(R.string.geo_book_route_field), fields.map { it.name }, routeField.takeIf { r -> fields.any { it.name == r } }.orEmpty(), required = false, empty = "", none = stringResource(R.string.geo_book_no_route)) { routeField = it }
                }
                if (written.isNotEmpty()) {
                    Choices(stringResource(R.string.geo_book_fields), written.map { f -> Triple(f, f !in without) { without = if (f in without) without - f else without + f } })
                }
                Choices(
                    stringResource(R.string.geo_book_photos),
                    listOf(1 to R.string.geo_book_photos_large, 2 to R.string.geo_book_photos_middle, 3 to R.string.geo_book_photos_small, 0 to R.string.geo_book_photos_none).map { (n, label) -> Triple(stringResource(label), across == n) { across = n } },
                )
                Choices(
                    stringResource(R.string.geo_book_coordinates),
                    listOf("degrees" to R.string.geo_book_degrees, "dms" to R.string.geo_book_dms, "metres" to R.string.geo_book_metres).map { (kind, label) -> Triple(stringResource(label), coordinates == kind) { coordinates = kind } },
                )
                Row(Modifier.fillMaxWidth().toggleable(maps, role = Role.Switch) { maps = it }, verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.geo_book_maps), Modifier.weight(1f))
                    Switch(maps, onCheckedChange = null)
                }
                Choices(
                    stringResource(R.string.geo_book_format),
                    listOf("pdf" to R.string.geo_book_pdf, "docx" to R.string.geo_book_docx).map { (kind, label) -> Triple(stringResource(label), format == kind) { format = kind } },
                )
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.pdf_title)) }, placeholder = { Text(stringResource(R.string.geo_book_title)) }, singleLine = true)
            }
        }
    }

    if (pickingFrom) DateDialog(from ?: to, onDismiss = { pickingFrom = false }) { from = it; pickingFrom = false }
    if (pickingTo) DateDialog(to ?: from, onDismiss = { pickingTo = false }) { to = it; pickingTo = false }
    work?.let { PackingDialog(stringResource(R.string.geo_book_making), it, progress) }
    made?.let { m ->
        fun number(key: String) = (m[key] as? JsonPrimitive)?.intOrNull ?: 0
        val file = File(m.getValue("path").jsonPrimitive.content)
        val share = stringResource(R.string.share_title)
        val said = listOfNotNull(
            exportedText(file.path, null), pluralStringResource(R.plurals.geo_book_records, number("records"), number("records")),
            number("photos_missing").takeIf { it > 0 }?.let { pluralStringResource(R.plurals.geo_book_missing, it, it) },
            number("undated").takeIf { it > 0 }?.let { pluralStringResource(R.plurals.geo_book_undated, it, it) },
            number("filtered_out").takeIf { it > 0 }?.let { pluralStringResource(R.plurals.geo_filtered_out, it, it) },
            number("not_kept").takeIf { it > 0 }?.let { pluralStringResource(R.plurals.geo_book_not_kept, it, it) },
        )
        ExportedDialog(said.joinToString("\n\n"), onShare = { made = null; share(context, file, share) }, onDismiss = { made = null })
    }
    failure?.let { MessageDialog(it) { failure = null } }
}

/** Says of each layer with a filter on ([filters], its name and the condition) that only what the filter shows goes in. */
@Composable
internal fun FilterNotes(filters: List<Pair<String, String>>) {
    for ((layer, filter) in filters) Text(stringResource(R.string.geo_filter_on, layer, filterSummary(filter)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}
