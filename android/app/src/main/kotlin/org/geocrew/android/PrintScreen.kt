package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.MapSheet
import org.geocrew.core.project.PrintLayout
import org.geocrew.core.project.SheetSize
import org.geocrew.storage.Crs
import org.geocrew.storage.NO_SHAPES
import org.geocrew.storage.Workspace

/** Why a map is not printed, by [MapPrintActions]' codes, and what to do about it; null for a code that is none of them. */
@Composable
internal fun printProblem(code: String?, count: Long = 0): String? = when (code) {
    MapPrintActions.TOO_WIDE -> stringResource(R.string.pdf_too_wide)
    MapPrintActions.TOO_MANY -> stringResource(R.string.print_too_many, count, PrintLayout.MOST)
    MapPrintActions.NO_SCALE -> stringResource(R.string.print_no_scale)
    MapPrintActions.NO_FEATURES -> stringResource(R.string.print_no_features)
    MapPrintActions.OUTSIDE -> stringResource(R.string.pdf_outside)
    MapPrintActions.BAD_CRS -> stringResource(R.string.print_bad_crs)
    MapPrintActions.EMPTY -> stringResource(R.string.pdf_empty)
    MapPrintActions.WITHHELD -> stringResource(R.string.pdf_all_withheld)
    MapPrintActions.NOT_WRITTEN -> stringResource(R.string.pdf_failed)
    else -> null
}

/**
 * The map of [project] on paper (ADR 0006): what the screen showed as this
 * page was opened, on one sheet or several, or a sheet for each feature of a
 * layer; how it is laid out, which can be kept as a template; and into a file.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PrintScreen(graph: AppGraph, project: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by rememberSaveable { mutableStateOf(project) }
    // The layout as it is written down, and what is typed for the scale, which may be no scale yet.
    var written by rememberSaveable { mutableStateOf(PrintLayout().json().toString()) }
    val layout = remember(written) { PrintLayout.of(Json.parseToJsonElement(written).jsonObject) }
    var scale by rememberSaveable { mutableStateOf("") }
    fun change(now: PrintLayout) {
        written = now.json().toString()
    }
    // West, south, east, north and the zoom: what the map showed as the page was opened this time; kept, for the page may be made anew.
    val given = remember { graph.printing?.takeIf { it.project == project }?.also { graph.printing = null }?.let { p -> listOf(p.corners.minOf { it.first }, p.corners.minOf { it.second }, p.corners.maxOf { it.first }, p.corners.maxOf { it.second }, p.zoom ?: 0.0).joinToString(" ") } }
    var ground by rememberSaveable { mutableStateOf(given) }
    LaunchedEffect(given) { if (given != null) ground = given }
    val place = remember(ground) { ground?.split(' ')?.map(String::toDouble)?.let { PrintPlace(project, MapPrintActions.cornersOf(it), it[4].takeIf { z -> z > 0 }) } }
    var layers by remember { mutableStateOf<List<String>>(emptyList()) }
    var plan by remember { mutableStateOf<MapPrint.Plan?>(null) }
    var wrong by remember { mutableStateOf<Unprinted?>(null) }
    var work by remember { mutableStateOf<LongWork?>(null) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var made by remember { mutableStateOf<JsonObject?>(null) }
    var failed by remember { mutableStateOf<Outcome?>(null) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var dropping by rememberSaveable { mutableStateOf(false) }
    var template by rememberSaveable { mutableStateOf("") }
    val templates = graph.printTemplates.all

    LaunchedEffect(project) {
        val about = (graph.open(project) as? Outcome.Done)?.output as? JsonObject
        layers = about?.let(::listedLayers).orEmpty().filter { it.geometry != NO_SHAPES }.map { it.name }
        // The app was closed on this page: then all there is, not a screen nobody remembers.
        if (ground == null) ground = about?.let { wholeOf(graph, it, null) }?.let { it + 0.0 }?.joinToString(" ")
    }
    val typed = scale.trim().toIntOrNull()
    val badScale = scale.isNotBlank() && (typed == null || typed !in LEAST..MapSheet.SMALLEST)
    val noLayer = layout.split == PrintLayout.Split.FEATURES && layout.layer !in layers
    // Not anew for what does not change where the sheets lie.
    val laid = layout.copy(number = "", unit = "", author = "", checker = "", rasters = true, locator = null, picture = false, dots = 300)
    LaunchedEffect(place, laid, layers) {
        plan = null
        wrong = null
        if (place == null || noLayer) return@LaunchedEffect
        // Not for each figure typed.
        delay(300)
        try {
            plan = withContext(Dispatchers.IO) { MapPrint(context, { id, params -> graph.invoke(id, params) }).plan(place, layout) }
        } catch (e: Unprinted) {
            wrong = e
        }
    }
    val ready = plan != null && !badScale && work == null

    fun print() = scope.launch {
        val at = place ?: return@launch
        progress = null
        val run = LongWork { i, of -> progress = i to of }
        work = run
        val params = JsonObject(
            layout.json() + buildJsonObject {
                put("title", title.trim())
                putJsonArray("view") { ground!!.split(' ').take(4).forEach { add(it.toDouble()) } }
                at.zoom?.let { put("zoom", it) }
            },
        )
        try {
            val outcome = withContext(LongWork.current.asContextElement(run)) { graph.invoke(MapPrintActions.PRINT, params) }
            if (outcome is Outcome.Done) made = outcome.output.jsonObject else failed = outcome
        } catch (_: LongWork.Stopped) {
            // Nothing is left of it, and nothing to say.
        } finally {
            work = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tool_pdf)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    HelpButton(Help.PDF)
                    IconButton(onClick = ::print, enabled = ready && graph.exportable(project)) { Icon(Icons.Rounded.SaveAlt, stringResource(R.string.pdf_make)) }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // What it comes to, or what is in the way, first: seen with the keyboard up too.
            val now = plan
            when {
                noLayer -> Problem(stringResource(R.string.print_no_layer))
                badScale -> Unit
                wrong != null -> Problem(printProblem(wrong!!.code, wrong!!.count).orEmpty())
                now == null -> CircularProgressIndicator()
                else -> Column {
                    Text(pluralStringResource(R.plurals.print_comes_to, now.leaves.size, now.leaves.size, layout.size.name, ratioText(now.leaves.first().sheet.scale)), style = MaterialTheme.typography.titleMedium)
                    now.fits?.let { fits ->
                        Text(if (now.leaves.first().sheet.scale < fits) stringResource(R.string.pdf_middle, ratioText(fits)) else stringResource(R.string.pdf_whole), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.pdf_title)) }, singleLine = true)
            if (templates.isNotEmpty()) PickList(stringResource(R.string.print_template), templates.keys.toList(), template.takeIf { it in templates }.orEmpty(), required = false, empty = "", none = stringResource(R.string.print_template_none)) { name ->
                template = name
                templates[name]?.let { t ->
                    // Of a layer this project does not have, none is picked.
                    change(t.copy(layer = t.layer?.takeIf { it in layers }))
                    scale = t.scale?.toString().orEmpty()
                }
            }

            Choices(stringResource(R.string.print_what), listOf(PrintLayout.Split.ONE to stringResource(R.string.print_one), PrintLayout.Split.GRID to stringResource(R.string.print_grid), PrintLayout.Split.FEATURES to stringResource(R.string.print_each)), layout.split) { change(layout.copy(split = it)) }
            if (layout.split == PrintLayout.Split.FEATURES) PickList(stringResource(R.string.print_each_layer), layers, layout.layer?.takeIf { it in layers }.orEmpty(), required = true, empty = stringResource(R.string.tool_no_layer)) { change(layout.copy(layer = it)) }
            OutlinedTextField(
                scale,
                { t ->
                    scale = t.filter(Char::isDigit).take(8)
                    change(layout.copy(scale = scale.toIntOrNull()?.takeIf { it in LEAST..MapSheet.SMALLEST }))
                },
                Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.print_scale)) }, singleLine = true, isError = badScale,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                supportingText = {
                    if (badScale) Text(stringResource(R.string.print_scale_wrong, LEAST, MapSheet.SMALLEST))
                    else if (scale.isBlank() && layout.split != PrintLayout.Split.GRID) now?.let { Text(stringResource(R.string.print_scale_auto, ratioText(it.leaves.first().sheet.scale))) }
                },
            )
            Choices(stringResource(R.string.print_paper), SheetSize.entries.map { it to it.name }, layout.size) { change(layout.copy(size = it)) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((way, label) in listOf(null to R.string.print_way_auto, false to R.string.print_portrait, true to R.string.print_landscape)) FilterChip(selected = layout.landscape == way, onClick = { change(layout.copy(landscape = way)) }, label = { Text(stringResource(label)) })
            }
            Column {
                CrsField(graph, layout.srs ?: now?.srs.orEmpty(), { change(layout.copy(srs = it)) }, label = stringResource(R.string.print_crs), near = place?.corners?.let { c -> (c[0].first + c[1].first) / 2 to (c[0].second + c[2].second) / 2 })
                if (layout.srs != null) TextButton(onClick = { change(layout.copy(srs = null)) }) { Text(stringResource(R.string.print_crs_auto)) }
            }
            Toggle(stringResource(R.string.print_rasters), stringResource(R.string.print_rasters_about), layout.rasters) { change(layout.copy(rasters = it)) }
            Toggle(stringResource(R.string.print_block), stringResource(R.string.print_block_about), layout.block) { change(layout.copy(block = it)) }
            if (layout.block) {
                Cell(R.string.print_block_number, layout.number) { change(layout.copy(number = it)) }
                Cell(R.string.print_block_unit, layout.unit) { change(layout.copy(unit = it)) }
                Cell(R.string.print_block_author, layout.author) { change(layout.copy(author = it)) }
                Cell(R.string.print_block_checker, layout.checker) { change(layout.copy(checker = it)) }
            }
            Choices(
                stringResource(R.string.print_locator),
                listOf(
                    null to stringResource(R.string.print_locator_none), PrintLayout.Corner.TOP_LEFT to stringResource(R.string.print_top_left), PrintLayout.Corner.TOP_RIGHT to stringResource(R.string.print_top_right),
                    PrintLayout.Corner.BOTTOM_LEFT to stringResource(R.string.print_bottom_left), PrintLayout.Corner.BOTTOM_RIGHT to stringResource(R.string.print_bottom_right),
                ),
                layout.locator,
            ) { change(layout.copy(locator = it)) }
            Choices(stringResource(R.string.print_format), listOf(false to "PDF", true to stringResource(R.string.print_png)), layout.picture) { change(layout.copy(picture = it)) }
            if (layout.picture) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (d in listOf(150, 300, 600)) FilterChip(selected = layout.dots == d, onClick = { change(layout.copy(dots = d)) }, label = { Text(stringResource(R.string.print_dots, d)) })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { naming = true }, enabled = !badScale) { Text(stringResource(R.string.print_template_save)) }
                if (template in templates) TextButton(onClick = { dropping = true }) { Text(stringResource(R.string.print_template_remove)) }
            }
            Text(stringResource(R.string.pdf_about), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (naming) TemplateDialog(template, templates.keys, onDismiss = { naming = false }) { name ->
        naming = false
        scope.launch {
            val kept = graph.invoke(MapPrintActions.SAVE, JsonObject(layout.json() + ("name" to JsonPrimitive(name))))
            if (kept is Outcome.Done) template = name else failed = kept
        }
    }
    if (dropping) AppDialog(
        onDismissRequest = { dropping = false },
        title = { Text(stringResource(R.string.print_template_remove_title, template)) },
        confirmButton = {
            TextButton(onClick = {
                dropping = false
                scope.launch {
                    graph.invoke(MapPrintActions.REMOVE, buildJsonObject { put("name", template) })
                    template = ""
                }
            }) { Text(stringResource(R.string.delete)) }
        },
        dismissButton = { TextButton(onClick = { dropping = false }) { Text(stringResource(R.string.cancel)) } },
    )
    work?.let { PackingDialog(stringResource(R.string.pdf_making), it, progress) }
    made?.let { o ->
        val share = stringResource(R.string.share_title)
        val file = File((o["path"] as? JsonPrimitive)?.contentOrNull.orEmpty())
        val without = (o["without"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val empty = (o["empty"] as? JsonPrimitive)?.intOrNull ?: 0
        val more = listOfNotNull(
            if (empty > 0) pluralStringResource(R.plurals.print_empty, empty, empty) else null,
            without.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.pdf_without, it.joinToString(stringResource(R.string.list_separator))) },
            stringResource(R.string.pdf_withheld).takeIf { (o["withheld"] as? JsonPrimitive)?.contentOrNull == "true" },
        )
        ExportedDialog((listOf(exportedText(file.path, null)) + more).joinToString("\n\n"), onShare = { made = null; share(context, file, share) }, onDismiss = { made = null })
    }
    failed?.let { o ->
        val texts = FailureTexts(unsaved = stringResource(R.string.geo_section_unsaved), failed = failures(), start = stringResource(R.string.start_failed))
        MessageDialog(printProblem((o as? Outcome.Failed)?.code) ?: texts.of(o)) { failed = null }
    }
}

private const val LEAST = 10

/** Where the layers of [about] that show lie, or those of them called [names]: west, south, east, north in degrees, with some ground round them; null when nothing of them does. */
internal suspend fun wholeOf(graph: AppGraph, about: JsonObject, names: Set<String>?): List<Double>? {
    val corners = ArrayList<Pair<Double, Double>>()
    for (layer in (about["layers"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }) {
        fun word(key: String) = (layer[key] as? JsonPrimitive)?.contentOrNull
        val name = word("name") ?: continue
        val srs = word("srs") ?: continue
        if (word("visible") == "false" || (names != null && name !in names)) continue
        val info = (graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", name); put("extent", true) }) as? Outcome.Done)?.output as? JsonObject
        val box = (info?.get("extent") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size == 4 } ?: continue
        for (x in listOf(box[0], box[2])) for (y in listOf(box[1], box[3])) convertPosition(graph, Position(x, y, srs), Crs.LONGITUDE_LATITUDE)?.let { corners += it.x to it.y }
    }
    if (corners.isEmpty()) return null
    // A twentieth more all round, and some ground round a single point.
    val wide = maxOf(0.001, (corners.maxOf { it.first } - corners.minOf { it.first }) * 0.05)
    val high = maxOf(0.001, (corners.maxOf { it.second } - corners.minOf { it.second }) * 0.05)
    return listOf(
        (corners.minOf { it.first } - wide).coerceAtLeast(-180.0), (corners.minOf { it.second } - high).coerceAtLeast(-90.0),
        (corners.maxOf { it.first } + wide).coerceAtMost(180.0), (corners.maxOf { it.second } + high).coerceAtMost(90.0),
    )
}

@Composable
private fun Problem(text: String) = Text(text, color = MaterialTheme.colorScheme.error)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(name: String, options: List<Pair<T, String>>, picked: T, onPick: (T) -> Unit) {
    Column {
        Text(name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((value, label) in options) FilterChip(selected = value == picked, onClick = { onPick(value) }, label = { Text(label) })
        }
    }
}

@Composable
internal fun Toggle(name: String, about: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            Text(about, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, onCheckedChange = null)
    }
}

// What is typed is kept as it is while it is typed: written down, it is trimmed.
@Composable
private fun Cell(label: Int, value: String, onChange: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(value) }
    // Another template was picked.
    LaunchedEffect(value) { if (text.trim() != value) text = value }
    OutlinedTextField(text, { text = it.take(100); onChange(text.trim()) }, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, singleLine = true)
}

@Composable
private fun TemplateDialog(first: String, there: Set<String>, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(first) }
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.print_template_save)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(60) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.print_template_name)) }, singleLine = true)
                Text(stringResource(if (name.trim() in there) R.string.print_template_replaces else R.string.print_template_about), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim()) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
