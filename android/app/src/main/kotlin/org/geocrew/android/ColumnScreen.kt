package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Polyline
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.geology.ColumnBed
import org.geocrew.core.geology.ColumnFigure
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.IntervalFields
import org.geocrew.core.geology.IntervalProblem
import org.geocrew.core.geology.Intervals
import org.geocrew.core.geology.Sections
import org.geocrew.core.geology.Values
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Templates
import org.geocrew.storage.AnalysisActions
import org.geocrew.storage.ColumnActions
import org.geocrew.storage.SectionTexts
import org.geocrew.storage.Workspace

/** What is odd about a borehole's bed, in words; null for what is said once for all of them. */
@Composable
internal fun problemText(p: IntervalProblem): String? {
    val name = p.name.ifEmpty { "?" }
    val metres = Sections.metres(p.value)
    return when (p.kind) {
        IntervalProblem.Kind.NO_DEPTH -> stringResource(R.string.geo_col_no_depth, name)
        IntervalProblem.Kind.OPEN -> stringResource(R.string.geo_col_open, name)
        IntervalProblem.Kind.UPSIDE_DOWN -> stringResource(R.string.geo_col_upside_down, name)
        IntervalProblem.Kind.OVERLAP -> stringResource(R.string.geo_col_overlap, name, metres)
        IntervalProblem.Kind.GAP -> stringResource(R.string.geo_col_gap, name, metres)
        IntervalProblem.Kind.NO_PATTERN -> null
    }
}

/** The table of depths a page of columns is of: its rows, whatever the layer's filter, and its fields' names, those that can hold numbers apart. */
private class DepthTable(val layer: String, val rows: List<JsonObject>, val names: List<String>, val numbers: List<String>)

/**
 * Columns of the boreholes, wells, pits and logged profiles of [project]
 * (ADR 0027), read from a layer whose rows go from one depth to another: of
 * [layer] when given, else of the one picked here. New beds are put in here
 * or on the map; what is odd about them leads to their rows ([onFeature]).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ColumnScreen(graph: AppGraph, project: String, layer: String, onBack: () -> Unit, onFeature: (layer: String, fid: Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zh = AppLanguage.speaking(context) != "en"
    var reads by remember { mutableIntStateOf(0) }
    var layers by remember { mutableStateOf<List<String>?>(null) }
    // Whether some layer is a table of depths by its fields' names; without one the page makes it.
    var known by remember { mutableStateOf(true) }
    var chosen by rememberSaveable { mutableStateOf(layer) }
    var table by remember { mutableStateOf<DepthTable?>(null) }
    // The fields used, in the order of [FIELD_LABELS]; "" for none.
    var used by rememberSaveable(chosen) { mutableStateOf<List<String>?>(null) }
    var hole by rememberSaveable(chosen) { mutableStateOf<String?>(null) }
    var scale by rememberSaveable { mutableStateOf<Int?>(null) }
    var adding by rememberSaveable { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var work by remember { mutableStateOf<LongWork?>(null) }
    var saved by remember { mutableStateOf<File?>(null) }
    // What a file just saved does not show: holes with nothing to draw, and holes with something odd.
    var short by remember { mutableStateOf<Pair<List<String>, List<String>>>(emptyList<String>() to emptyList()) }
    // From the layer's table: the hole of the first row picked there.
    val pickedFid = remember { graph.charted?.takeIf { it.project == project && it.layer == layer }?.fids?.firstOrNull() }
    val notKept = stringResource(R.string.geo_col_not_kept)
    val texts = FailureTexts(unsaved = stringResource(R.string.geo_section_unsaved), failed = failures(), start = stringResource(R.string.start_failed))

    LaunchedEffect(project, chosen, reads) {
        val opened = graph.open(project)
        if (opened !is Outcome.Done) {
            failure = texts.of(opened)
            return@LaunchedEffect
        }
        val fields = listedLayers(opened.output.jsonObject).associate { l ->
            l.name to formFields((graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", l.name) }) as? Outcome.Done)?.output as? JsonObject)
        }
        // Those that are tables of depths come first.
        val (yes, no) = fields.keys.partition { l -> IntervalFields.of(fields.getValue(l).map { it.name }) != null }
        layers = yes + no
        known = yes.isNotEmpty()
        if (chosen !in fields) {
            table = null
            chosen = yes.singleOrNull().orEmpty()
            return@LaunchedEffect
        }
        val given = graph.invoke(Workspace.FEATURES, buildJsonObject { put("layer", chosen) })
        if (given !is Outcome.Done) {
            table = null
            failure = texts.of(given)
            return@LaunchedEffect
        }
        val of = fields.getValue(chosen)
        val names = of.map { it.name }
        val kept = used
        if (kept == null || kept.any { it.isNotEmpty() && it !in names }) {
            // Depths whose names say nothing are left for the user to pick; the others are filled in as far as they are plain.
            val depths = IntervalFields.of(names)
            val plain = depths ?: names.firstOrNull()?.let { IntervalFields.of(names, it, null) }
            used = listOf(depths?.from, depths?.to, plain?.hole, plain?.name, plain?.rock, plain?.unit, plain?.text).map { it.orEmpty() }
        }
        table = DepthTable(chosen, withContext(Dispatchers.Default) { Values.features(given.output as? JsonObject) }, names, of.filter { it.type in NUMBER_TYPES || it.type == "string" }.map { it.name })
    }

    val from = table?.takeIf { it.layer == chosen }
    val fields = used?.takeIf { it[0].isNotEmpty() || it[1].isNotEmpty() }?.map { it.ifEmpty { null } }?.let { IntervalFields(it[0], it[1], it[2], it[3], it[4], it[5], it[6]) }
    val holes = remember(from, used) { if (from == null || fields == null) emptyMap() else Intervals.byHole(from.rows, fields) }
    val shown = hole?.takeIf { it in holes } ?: remember(holes) { pickedFid?.let { fid -> holes.entries.firstOrNull { (_, rows) -> rows.any { Values.id(it) == fid } }?.key } } ?: holes.keys.firstOrNull()
    val (beds, problems) = remember(holes, shown) { if (fields == null || shown == null) emptyList<ColumnBed>() to emptyList() else Intervals.of(shown, holes.getValue(shown), fields) }
    // How many pages of paper it takes: one that takes several is no picture.
    val onePage = beds.isNotEmpty() && ColumnFigure.scaleFor(beds).let { least -> (scale ?: least) >= least }

    fun write(all: Boolean, format: String) = scope.launch {
        val run = LongWork()
        work = run
        val params = buildJsonObject {
            put("layer", chosen)
            if (!all) put("hole", shown)
            used?.let { u -> FIELD_KEYS.forEachIndexed { i, key -> if (i > 1 || u[i].isNotEmpty()) put(key, u[i]) } }
            put("format", format)
            put("language", if (zh) "zh" else "en")
            scale?.let { put("scale", it) }
        }
        try {
            val outcome = withContext(LongWork.current.asContextElement(run)) { graph.invoke(ColumnActions.DRAW, params) }
            if (outcome is Outcome.Done) {
                fun holesIn(key: String) = (outcome.output.jsonObject[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.ifEmpty { NO_NUMBER } }
                short = holesIn("left_out") to holesIn("odd")
                saved = (outcome.output.jsonObject["path"] as? JsonPrimitive)?.contentOrNull?.let(::File)
            }
            else failure = if ((outcome as? Outcome.Failed)?.code == AnalysisActions.NOT_KEPT) notKept else texts.of(outcome)
        } catch (_: LongWork.Stopped) {
            // Nothing is left of it, and nothing to say.
        } finally {
            work = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.geo_column)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    HelpButton(Help.COLUMN)
                    // An online project's data does not leave the app (ADR 0018).
                    IconButton(onClick = { saving = true }, enabled = beds.isNotEmpty() && work == null && graph.exportable(project)) { Icon(Icons.Rounded.SaveAlt, stringResource(R.string.geo_section_save)) }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val source: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PickList(stringResource(R.string.analysis_param_layer), layers.orEmpty(), chosen, required = true, empty = stringResource(R.string.tool_no_layer)) { chosen = it }
                    if (fields?.hole != null && holes.isNotEmpty()) PickList(stringResource(R.string.geo_col_hole), holes.keys.map { it.ifEmpty { NO_NUMBER } }, shown?.ifEmpty { NO_NUMBER }.orEmpty(), required = true, empty = "") { hole = if (it == NO_NUMBER) "" else it }
                    if (from != null && fields != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { adding = BED }) { Text(stringResource(R.string.geo_col_add_bed)) }
                        if (fields.hole != null) OutlinedButton(onClick = { adding = HOLE }) { Text(stringResource(R.string.geo_col_add_hole)) }
                    }
                }
            }
            val pickers: @Composable () -> Unit = {
                val u = used
                if (from != null && u != null) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.geo_net_fields), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    FIELD_LABELS.forEachIndexed { i, label ->
                        PickList(stringResource(label), if (i < 2) from.numbers else from.names, u[i], required = false, empty = stringResource(R.string.geo_no_numbers), none = stringResource(R.string.geo_col_none)) { f -> used = u.toMutableList().also { it[i] = f } }
                    }
                }
            }
            if (from == null || fields == null || beds.isEmpty()) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (layers != null) source()
                    when {
                        failure == null && (layers == null || (chosen.isNotEmpty() && from == null)) -> CircularProgressIndicator()
                        layers == null -> Unit
                        from == null -> if (known) Text(stringResource(R.string.geo_col_pick), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        fields == null -> Text(stringResource(R.string.geo_col_which_depths), color = MaterialTheme.colorScheme.error)
                        from.rows.isEmpty() -> Text(stringResource(R.string.geo_col_empty))
                        else -> Problems(problems) { onFeature(from.layer, it) }
                    }
                    if (layers != null && !known) {
                        Text(stringResource(R.string.geo_col_no_layer))
                        Button(onClick = {
                            scope.launch {
                                val name = Templates.BORE_BED.name(if (zh) "zh" else "en")
                                val made = graph.invoke(Workspace.LAYER_CREATE, buildJsonObject { put("name", name); put("template", Templates.BORE_BED.id); put("language", if (zh) "zh" else "en") })
                                if (made is Outcome.Done) {
                                    chosen = name
                                    reads++
                                } else failure = texts.of(made)
                            }
                        }) { Text(stringResource(R.string.geo_col_make_layer)) }
                    }
                    pickers()
                }
            } else {
                Drawn(beds, scale, zh, source, onBed = { onFeature(from.layer, it) }, problems = { Problems(problems) { onFeature(from.layer, it) } }) {
                    Scales(stringResource(R.string.geo_section_scale), ColumnFigure.SCALES, scale, ColumnFigure.scaleFor(beds)) { scale = it }
                    pickers()
                }
            }
        }
    }

    if (adding != null && from != null && fields != null) {
        ColumnBedDialog(graph, from.layer, from.rows, fields, shown, adding == HOLE, onDismiss = { adding = null }) {
            adding = null
            hole = it
            reads++
        }
    }
    if (saving) {
        ModalBottomSheet(onDismissRequest = { saving = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val one = shown.orEmpty().ifEmpty { chosen }
                SheetItem(Icons.Rounded.PictureAsPdf, stringResource(R.string.geo_col_save_one, one, "PDF")) { saving = false; write(false, "pdf") }
                SheetItem(Icons.Rounded.Description, stringResource(R.string.geo_col_save_one, one, "Word")) { saving = false; write(false, "docx") }
                if (onePage) {
                    SheetItem(Icons.Rounded.Image, stringResource(R.string.geo_col_save_one, one, "PNG")) { saving = false; write(false, "png") }
                    SheetItem(Icons.Rounded.Polyline, stringResource(R.string.geo_col_save_one, one, "SVG")) { saving = false; write(false, "svg") }
                }
                if (holes.size > 1) {
                    SheetItem(Icons.Rounded.PictureAsPdf, pluralStringResource(R.plurals.geo_col_save_all, holes.size, holes.size, "PDF")) { saving = false; write(true, "pdf") }
                    SheetItem(Icons.Rounded.Description, pluralStringResource(R.plurals.geo_col_save_all, holes.size, holes.size, "Word")) { saving = false; write(true, "docx") }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
    work?.let { PackingDialog(stringResource(R.string.geo_sample_making), it, null) }
    saved?.let { file ->
        val share = stringResource(R.string.share_title)
        val comma = stringResource(R.string.list_separator)
        fun named(holes: List<String>) = holes.take(MOST_SAID).joinToString(comma) + if (holes.size > MOST_SAID) " …" else ""
        val more = listOfNotNull(
            short.first.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.geo_col_saved_without, named(it)) },
            short.second.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.geo_col_saved_odd, named(it)) },
        )
        ExportedDialog((listOf(exportedText(file.path, null)) + more).joinToString("\n\n"), onShare = { saved = null; share(context, file, share) }, onDismiss = { saved = null })
    }
    failure?.let { MessageDialog(it) { failure = null } }
}

private const val BED = "bed"
private const val HOLE = "hole"

// A row whose hole has no number is shown under this.
private const val NO_NUMBER = "–"

private val FIELD_KEYS = listOf("from", "to", "hole_field", "name_field", "rock", "unit", "text")
private val FIELD_LABELS = listOf(R.string.geo_col_from, R.string.geo_col_to, R.string.geo_col_hole, R.string.geo_col_bed, R.string.geo_col_rock, R.string.geo_col_unit, R.string.geo_col_text)

// More would push the options off the page; the first ones are put right first.
private const val MOST_SAID = 30

/** What is odd, each with a way to its row; rocks without a pattern in one line. */
@Composable
private fun Problems(problems: List<IntervalProblem>, onFix: (Long) -> Unit) {
    if (problems.isEmpty()) return
    val (blank, others) = problems.partition { it.kind == IntervalProblem.Kind.NO_PATTERN }
    Column {
        for (p in others.take(MOST_SAID)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val left = p.kind == IntervalProblem.Kind.NO_DEPTH || p.kind == IntervalProblem.Kind.OPEN || p.kind == IntervalProblem.Kind.UPSIDE_DOWN
                Text(problemText(p).orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = if (left) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                TextButton(onClick = { onFix(p.id) }) { Text(stringResource(R.string.geo_section_fix)) }
            }
        }
        if (others.size > MOST_SAID) Text(pluralStringResource(R.plurals.geo_col_more, others.size - MOST_SAID, others.size - MOST_SAID), style = MaterialTheme.typography.bodySmall)
        if (blank.isNotEmpty()) Text(stringResource(R.string.geo_col_no_pattern, blank.take(MOST_SAID).joinToString(stringResource(R.string.list_separator)) { it.name.ifEmpty { "?" } }), style = MaterialTheme.typography.bodySmall)
    }
}

// The column, a page at a time, with what was said of it and what can be chosen.
@Composable
private fun Drawn(beds: List<ColumnBed>, scale: Int?, zh: Boolean, source: @Composable () -> Unit, onBed: (Long) -> Unit, problems: @Composable () -> Unit, options: @Composable () -> Unit) {
    // Another hole, or another scale, begins at its first page.
    var page by rememberSaveable(scale, beds.first().id) { mutableIntStateOf(0) }
    var picked by remember(beds) { mutableStateOf<Int?>(null) }
    var pages by remember { mutableStateOf<List<Figure>>(emptyList()) }
    LaunchedEffect(beds, scale, zh) {
        val size = ColumnFigure.Size.SCREEN
        pages = withContext(Dispatchers.Default) { ColumnFigure.of(beds, scale ?: ColumnFigure.scaleFor(beds, size), "", SectionTexts.column(zh), textWidth(), size) }
        page = page.coerceIn(0, maxOf(0, pages.size - 1))
    }
    val figure = pages.getOrNull(page)
    val says = beds.joinToString("\n") { b -> "${Sections.metres(b.top)}–${Sections.metres(b.bottom)}  ${b.rock.orEmpty()}" }
    ChartLayout(
        source,
        ratio = figure?.let { it.width / it.height } ?: 1.0,
        figure = { modifier ->
            figure?.let { FigureView(it, says, emptySet(), {}, modifier, patch = picked, onPatch = { p -> picked = p }) }
            if (pages.size > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { page-- }, enabled = page > 0) { Text(stringResource(R.string.geo_page_before)) }
                Text("${page + 1} / ${pages.size}")
                TextButton(onClick = { page++ }, enabled = page < pages.size - 1) { Text(stringResource(R.string.geo_page_after)) }
            }
        },
        results = {
            picked?.let(beds::getOrNull)?.let { b ->
                val detail = listOfNotNull(b.rock, stringResource(R.string.geo_col_bed_lies, Sections.metres(b.top), Sections.metres(b.bottom), Sections.metres(b.thickness))).joinToString("  ")
                TappedCard(listOf(Tapped(b.id, stringResource(R.string.geo_section_bed_called, b.name), detail)), onBed)
            }
            problems()
        },
        options = { options() },
    )
}
