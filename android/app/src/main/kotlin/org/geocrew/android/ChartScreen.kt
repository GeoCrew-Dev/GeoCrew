package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.TrackChanges
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.Values
import org.geocrew.storage.Crs
import org.geocrew.storage.Projects
import org.geocrew.storage.Workspace

/** The figures drawn from a layer's values (ADR 0027), each on a page of its own; [id] is what a page is kept by. */
enum class ChartKind(val id: String, val title: Int, val icon: ImageVector, val help: Help) {
    STEREONET("stereonet", R.string.geo_stereonet, Icons.Rounded.TrackChanges, Help.STEREONET),
    ROSE("rose", R.string.geo_rose, Icons.Rounded.DataUsage, Help.ROSE),
    STATS("stats", R.string.geo_stats, Icons.Rounded.BarChart, Help.STATISTICS),

    /** Has a page of its own ([ColumnScreen]): it is of one hole at a time, whatever the filter. */
    COLUMN("column", R.string.geo_column, Icons.Rounded.ViewAgenda, Help.COLUMN),

    /** Has a page of its own ([CutScreen]): it is of several layers and a DEM. */
    CUT("cut", R.string.geo_cut, Icons.Rounded.Landscape, Help.CUT),

    /** Has a page of its own ([KrigingScreen]): what it makes is a raster. */
    KRIGING("kriging", R.string.krige, Icons.Rounded.BlurOn, Help.KRIGING),
    ;

    companion object {
        fun of(id: String): ChartKind = entries.firstOrNull { it.id == id } ?: STEREONET
    }
}

/** The layer a figure is drawn from as layer.features gives it, in longitude and latitude: its fields, and those of its features the figure is of. */
internal class ChartLayer(val name: String, val geometry: String?, val collection: JsonObject, val features: List<JsonObject>) {
    val fields: List<FormField> = formFields(collection)

    /** The fields that can hold numbers: number fields, and text, where people type them too. */
    val numbers: List<String> = fields.filter { it.type in NUMBER_TYPES || it.type == "string" }.map { it.name }

    private val byId by lazy { features.associateBy { Values.id(it) } }

    /** What feature [fid] is called, by the field that names the layer's features; its number in the layer without. */
    fun nameOf(fid: Long): String = featureName(byId[fid]?.get("properties") as? JsonObject, collection, null) ?: "#$fid"
}

/** What a figure's page has to save: the pages to write, worked out when asked for; null while there is nothing. */
internal class ChartOutput {
    var pages by mutableStateOf<(() -> List<Figure>)?>(null)
}

/** A feature under the finger: what it is called and what the figure says of it. */
internal class Tapped(val fid: Long, val name: String, val detail: String)

/**
 * A figure of [kind] of a layer's features: of [layer] when given, else of
 * the one picked here, those its filter shows and with edits not saved; of
 * only those picked in its table when the page is opened from there. A tap
 * on a mark says what it is and [onFeature] shows it on the map; [onMarked]
 * shows several.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChartScreen(graph: AppGraph, project: String, kind: ChartKind, layer: String, onBack: () -> Unit, onFeature: (String, Long) -> Unit, onMarked: (String, Set<Long>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var chosen by rememberSaveable { mutableStateOf(layer) }
    var layers by remember { mutableStateOf<List<LayerInfo>?>(null) }
    var read by remember { mutableStateOf<ChartLayer?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    // Those picked in the layer's table, and whether the figure is of them alone.
    // Kept with the page: the app may be ended by the system meanwhile, and the figure must not quietly become the whole layer's.
    val pickedFids = rememberSaveable { graph.charted?.takeIf { it.project == project && it.layer == layer }?.fids?.take(MOST_KEPT)?.toLongArray() ?: LongArray(0) }
    val rows = remember { if (pickedFids.isEmpty()) null else graph.charted?.takeIf { it.project == project && it.layer == layer } ?: PickedRows(project, layer, pickedFids.toSet()) }
    var onlyPicked by rememberSaveable { mutableStateOf(rows != null) }
    val output = remember { ChartOutput() }
    var saving by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<File?>(null) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val titleText = stringResource(kind.title)
    val tooBig = stringResource(R.string.geo_too_big)
    val texts = FailureTexts(unsaved = stringResource(R.string.failure_unsaved), failed = failures(), start = stringResource(R.string.start_failed))

    LaunchedEffect(project, chosen, onlyPicked) {
        failure = null
        read = null
        output.pages = null
        val opened = graph.open(project)
        if (opened !is Outcome.Done) {
            failure = texts.of(opened)
            return@LaunchedEffect
        }
        val listed = listedLayers(opened.output.jsonObject)
        layers = listed
        // With one layer there is nothing to choose.
        if (chosen.isEmpty() || listed.none { it.name == chosen }) {
            chosen = listed.singleOrNull()?.name.orEmpty()
            if (chosen.isEmpty()) return@LaunchedEffect
        }
        val given = graph.invoke(Workspace.FEATURES, buildJsonObject { put("layer", chosen); put("filtered", true); put("srs", Crs.LONGITUDE_LATITUDE) })
        if (given !is Outcome.Done) {
            failure = if ((given as? Outcome.Failed)?.code == Workspace.TOO_BIG) tooBig else texts.of(given)
            return@LaunchedEffect
        }
        read = withContext(Dispatchers.Default) {
            val collection = given.output.jsonObject
            ChartLayer(chosen, listed.first { it.name == chosen }.geometry, collection, Values.features(collection, rows?.fids?.takeIf { onlyPicked && chosen == rows.layer }))
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(kind.title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    HelpButton(kind.help)
                    if (busy) CircularProgressIndicator(Modifier.padding(12.dp))
                    // An online project's data does not leave the app (ADR 0018).
                    IconButton(onClick = { saving = true }, enabled = output.pages != null && !busy && graph.exportable(project)) {
                        Icon(Icons.Rounded.SaveAlt, stringResource(R.string.geo_save))
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val source: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PickList(stringResource(R.string.analysis_param_layer), layers.orEmpty().map { it.name }, chosen, required = true, empty = stringResource(R.string.tool_no_layer)) { chosen = it }
                    if (rows != null && chosen == rows.layer) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = onlyPicked, onClick = { onlyPicked = true }, label = { Text(pluralStringResource(R.plurals.geo_only_picked, rows.fids.size, rows.fids.size)) })
                            FilterChip(selected = !onlyPicked, onClick = { onlyPicked = false }, label = { Text(stringResource(R.string.geo_all_rows)) })
                        }
                    }
                    read?.collection?.let { c ->
                        val broken = c["filter_broken"] == JsonPrimitive(true)
                        (c["filter"] as? JsonPrimitive)?.contentOrNull?.let {
                            Text(
                                if (broken) stringResource(R.string.layer_filter_broken) else stringResource(R.string.layer_filter_shown, filterSummary(it)),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (broken) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            val from = read
            if (from == null) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (layers != null) source()
                    when {
                        failure != null -> Text(failure!!, color = MaterialTheme.colorScheme.error)
                        layers == null || chosen.isNotEmpty() -> CircularProgressIndicator()
                        layers!!.isNotEmpty() -> Text(stringResource(R.string.geo_pick_layer), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                when (kind) {
                    ChartKind.STEREONET -> StereonetBody(from, output, source, onFeature = { onFeature(from.name, it) })
                    ChartKind.ROSE -> RoseBody(from, output, source, onMarked = { onMarked(from.name, it) })
                    ChartKind.STATS -> StatsBody(from, output, source, onFeature = { onFeature(from.name, it) }, onMarked = { onMarked(from.name, it) })
                    ChartKind.COLUMN, ChartKind.CUT, ChartKind.KRIGING -> Unit
                }
            }
        }
    }

    if (saving) {
        SaveFigureSheet(onDismiss = { saving = false }, onPick = { format ->
            saving = false
            val pages = output.pages ?: return@SaveFigureSheet
            busy = true
            scope.launch {
                val (file, wrong) = withContext(Dispatchers.Default) { runCatching { pages() }.getOrNull() }
                    ?.let { trySaving(it, format, File(graph.root, Projects.EXPORTS), "$chosen $titleText") } ?: (null to R.string.geo_save_failed)
                saved = file
                problem = wrong
                busy = false
            }
        })
    }
    saved?.let { file ->
        val title = stringResource(R.string.share_title)
        ExportedDialog(exportedText(file.path, null), onShare = { saved = null; share(context, file, title) }, onDismiss = { saved = null })
    }
    problem?.let { MessageDialog(stringResource(it)) { problem = null } }
}

/**
 * A figure's page: the [figure] with what is chosen above it ([source]) and
 * what it comes to under it, then its [options]. On a phone on its side the
 * figure stands on the left, the rest beside it.
 */
@Composable
internal fun ChartLayout(source: @Composable () -> Unit, ratio: Double, figure: @Composable ColumnScope.(Modifier) -> Unit, results: @Composable ColumnScope.() -> Unit, options: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // No taller than the page, so that all of it is seen at once.
        val most = minOf(600.dp, (maxHeight - 24.dp) * ratio.toFloat())
        if (maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) { figure(Modifier.widthIn(max = most)) }
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    source()
                    results()
                    options()
                }
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                source()
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) { figure(Modifier.widthIn(max = 600.dp)) }
                results()
                options()
            }
        }
    }
}

/** Choices of one kind under their [name], wrapping when they do not fit a line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Choices(name: String, chips: List<Triple<String, Boolean, () -> Unit>>) {
    Column {
        Text(name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, on, tap) in chips) FilterChip(selected = on, onClick = tap, label = { Text(label) })
        }
    }
}

/** The features under the finger, each with a button that shows it on the map; of many in one place the first few, and how many more. */
@Composable
internal fun TappedCard(tapped: List<Tapped>, onShow: (Long) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
            for (t in tapped.take(MOST_TAPPED)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.name, style = MaterialTheme.typography.titleSmall)
                        Text(t.detail, style = MaterialTheme.typography.bodyMedium)
                    }
                    TextButton(onClick = { onShow(t.fid) }) { Text(stringResource(R.string.geo_show_on_map)) }
                }
            }
            val more = tapped.size - MOST_TAPPED
            if (more > 0) Text(pluralStringResource(R.plurals.geo_more_here, more, more), style = MaterialTheme.typography.bodySmall)
        }
    }
}

// As many as fit without pushing the rest of the page away.
private const val MOST_TAPPED = 4

// As many picked rows as the page keeps for when the app is ended: more would not fit in what the system keeps of a page.
private const val MOST_KEPT = 20_000
