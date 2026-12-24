package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.files.manual.Help
import org.geocrew.core.geology.CutFigure
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.SectionFigure
import org.geocrew.core.geology.Sections
import org.geocrew.core.geology.Values
import org.geocrew.core.project.Attitudes
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Templates
import org.geocrew.storage.AnalysisActions
import org.geocrew.storage.CutActions
import org.geocrew.storage.CutMade
import org.geocrew.storage.CutNote
import org.geocrew.storage.CutNumbers
import org.geocrew.storage.CutTexts
import org.geocrew.storage.Workspace

/** What the project has for a section: its layers by kind with their fields, and its rasters of heights. */
private class CutSources(val lines: List<String>, val areas: List<String>, val points: List<String>, val fields: Map<String, List<FormField>>, val heights: List<String>)

/** What is picked on the page, by the parameters of the action that cuts; kept with the page. */
private const val LINE = "line"
private const val RASTER = "raster"
private const val UNITS = "units"
private const val UNIT_FIELD = "unit_field"
private const val ROCK_FIELD = "rock_field"
private const val FAULTS = "faults"
private const val FAULT_FIELD = "fault_field"
private const val FAULT_DIRECTION = "fault_direction"
private const val FAULT_DIP = "fault_dip"
private const val FAULT_STRIKE = "fault_strike"
private const val ATTITUDES = "attitudes"
private const val DIRECTION = "direction"
private const val DIP = "dip"
private const val STRIKE = "strike"
private val NAMED = listOf(LINE, RASTER, UNITS, UNIT_FIELD, ROCK_FIELD, FAULTS, FAULT_FIELD, FAULT_DIRECTION, FAULT_DIP, ATTITUDES, DIRECTION, DIP)

private val REACHES = listOf(50, 100, 200, 500, 1_000, 2_000, 5_000)

/**
 * A section cut across the map of [project] (ADR 0027): along a line drawn
 * there ([onDraw] goes and begins one in a layer), with the ground from a DEM
 * and the units, faults and attitudes of the layers picked. A unit tapped
 * leads to its area on the map ([onFeature]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CutScreen(graph: AppGraph, project: String, onBack: () -> Unit, onFeature: (layer: String, fid: Long) -> Unit, onDraw: (layer: String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zh = AppLanguage.speaking(context) != "en"
    var reads by remember { mutableIntStateOf(0) }
    var sources by remember { mutableStateOf<CutSources?>(null) }
    var picked by rememberSaveable { mutableStateOf(HashMap<String, String>()) }
    var fid by rememberSaveable { mutableStateOf<Long?>(null) }
    // The lines of the layer picked, by fid, each with a name of its own.
    var lines by remember { mutableStateOf<List<Pair<Long, String>>?>(null) }
    var reach by rememberSaveable { mutableStateOf<Int?>(null) }
    var high by rememberSaveable { mutableIntStateOf(1) }
    var scale by rememberSaveable { mutableStateOf<Int?>(null) }
    var made by remember { mutableStateOf<CutMade?>(null) }
    // Why there is no section, and whether saving the edits would give one.
    var stopped by remember { mutableStateOf<String?>(null) }
    var unsaved by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var work by remember { mutableStateOf<LongWork?>(null) }
    var saved by remember { mutableStateOf<File?>(null) }
    val texts = FailureTexts(unsaved = stringResource(R.string.geo_section_unsaved), failed = failures(), start = stringResource(R.string.start_failed))
    val words = ToolNames.FAILURES.mapValues { (code, id) -> if (code == AnalysisActions.TOO_WIDE) stringResource(id, picked[LINE].orEmpty()) else stringResource(id) } + mapOf(
        AnalysisActions.UNSAVED to stringResource(R.string.geo_cut_unsaved),
        AnalysisActions.NO_VALUES to stringResource(R.string.geo_cut_no_heights),
        AnalysisActions.NOT_KEPT to stringResource(R.string.geo_section_not_kept),
        CutActions.IN_PARTS to stringResource(R.string.geo_cut_in_parts),
        CutActions.TOO_LARGE to stringResource(R.string.geo_cut_too_large),
    )
    val newLayer = stringResource(R.string.geo_cut_new_layer)
    fun why(o: Outcome) = (o as? Outcome.Failed)?.let { words[it.code] } ?: texts.of(o)

    // With a layer other than before, the fields of it that were picked go with it.
    fun pick(key: String, value: String, vararg along: String) {
        picked = HashMap(picked).apply { if (put(key, value) != value) along.forEach(::remove) }
    }

    LaunchedEffect(project, reads) {
        val opened = graph.open(project)
        if (opened !is Outcome.Done) {
            failure = texts.of(opened)
            return@LaunchedEffect
        }
        val about = opened.output.jsonObject
        val layers = listedLayers(about)
        fun of(word: String) = layers.filter { word in it.geometry.orEmpty().uppercase() }.map { it.name }
        val fields = layers.associate { l -> l.name to formFields((graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", l.name) }) as? Outcome.Done)?.output as? JsonObject) }
        val found = CutSources(of("LINE"), of("POLYGON"), of("POINT"), fields, listedRasters(about).filter { it.single && !it.missing }.map { it.name })
        // Only what there is no choice in is picked for the user; what has gone since is dropped.
        val now = HashMap(picked)
        fun keep(key: String, options: List<String>, vararg along: String) {
            if (now[key].orEmpty() in options) return
            now.remove(key)
            along.forEach(now::remove)
        }
        keep(LINE, found.lines)
        keep(RASTER, found.heights)
        keep(UNITS, found.areas, UNIT_FIELD, ROCK_FIELD)
        keep(FAULTS, found.lines, FAULT_FIELD, FAULT_DIRECTION, FAULT_DIP)
        keep(ATTITUDES, found.points, DIRECTION, DIP)
        if (LINE !in now) (newLayer.takeIf { it in found.lines } ?: found.lines.singleOrNull())?.let { now[LINE] = it }
        if (RASTER !in now) found.heights.singleOrNull()?.let { now[RASTER] = it }
        picked = now
        sources = found
    }

    val from = sources
    val layer = picked[LINE].orEmpty()
    LaunchedEffect(from, layer) {
        lines = null
        if (from == null || layer.isEmpty()) return@LaunchedEffect
        val given = graph.invoke(Workspace.FEATURES, buildJsonObject { put("layer", layer); put("filtered", true) })
        if (given !is Outcome.Done) {
            failure = why(given)
            return@LaunchedEffect
        }
        val collection = given.output.jsonObject
        val named = Values.features(collection).filter { it["geometry"] is JsonObject }.mapNotNull { f -> Values.id(f)?.let { it to (featureName(f["properties"] as? JsonObject, collection, null) ?: "#$it") } }
        // Two of one name are told apart by their numbers.
        val twice = named.groupingBy { it.second }.eachCount()
        val all = named.map { (id, name) -> id to if (twice.getValue(name) > 1) "$name #$id" else name }
        // The newest is the one just drawn; its name is in the box.
        if (all.none { it.first == fid }) fid = all.maxByOrNull { it.first }?.first
        lines = all
    }

    val lack = when {
        picked[UNITS].orEmpty().isNotEmpty() && picked[UNIT_FIELD].orEmpty().isEmpty() -> R.string.geo_cut_need_unit_field
        picked[ATTITUDES].orEmpty().isNotEmpty() && (picked[DIRECTION].orEmpty().isEmpty() || picked[DIP].orEmpty().isEmpty()) -> R.string.geo_cut_need_attitude
        picked[FAULT_DIRECTION].orEmpty().isEmpty() != picked[FAULT_DIP].orEmpty().isEmpty() -> R.string.geo_cut_need_fault_attitude
        else -> null
    }
    val line = lines?.firstOrNull { it.first == fid }
    // What to cut, once enough is picked; the same for the page and for a file.
    val params = if (line == null || picked[RASTER].orEmpty().isEmpty() || lack != null) null else buildJsonObject {
        for (key in NAMED) picked[key]?.takeIf { it.isNotEmpty() }?.let { put(key, it) }
        put("fid", line.first)
        put(STRIKE, picked[STRIKE] == YES)
        put(FAULT_STRIKE, picked[FAULT_STRIKE] == YES)
        reach?.let { put("reach", it) }
    }
    LaunchedEffect(params, reads) {
        stopped = null
        unsaved = false
        if (params == null) {
            made = null
            return@LaunchedEffect
        }
        busy = true
        val outcome = graph.invoke(CutActions.CUT, JsonObject(params + ("whole" to JsonPrimitive(true))))
        val read = (outcome as? Outcome.Done)?.let { withContext(Dispatchers.Default) { CutNumbers.read(it.output.jsonObject) } }
        busy = false
        made = read?.takeIf { m -> m.section.ground.any { it.second != null } }
        if (made != null) return@LaunchedEffect
        stopped = if (read != null) words[AnalysisActions.NO_VALUES] else why(outcome)
        unsaved = (outcome as? Outcome.Failed)?.code == AnalysisActions.UNSAVED
    }

    fun write(format: String) = scope.launch {
        val run = LongWork()
        work = run
        val all = buildJsonObject {
            params?.forEach { (k, v) -> put(k, v) }
            put("name", line?.second)
            put("format", format)
            put("high", high)
            put("language", if (zh) "zh" else "en")
            scale?.let { put("scale", it) }
        }
        try {
            val outcome = withContext(LongWork.current.asContextElement(run)) { graph.invoke(CutActions.DRAW, all) }
            if (outcome is Outcome.Done) saved = (outcome.output.jsonObject["path"] as? JsonPrimitive)?.contentOrNull?.let(::File)
            // Edits of any layer stand in the way of a file, not only those of the layers picked.
            else failure = if ((outcome as? Outcome.Failed)?.code == AnalysisActions.UNSAVED) texts.unsaved else why(outcome)
        } catch (_: LongWork.Stopped) {
            // Nothing is left of it, and nothing to say.
        } finally {
            work = null
        }
    }

    // Goes to the map to draw one, into a layer of its own kept for them.
    fun drawOne() = scope.launch {
        if (newLayer !in from?.lines.orEmpty()) {
            val outcome = graph.invoke(Workspace.LAYER_CREATE, buildJsonObject { put("name", newLayer); put("template", Templates.FIELD_LINE.id); put("language", if (zh) "zh" else "en") })
            if (outcome !is Outcome.Done) {
                failure = why(outcome)
                return@launch
            }
        }
        // Back here, the line drawn is the one shown.
        picked = HashMap(picked).apply { put(LINE, newLayer) }
        fid = null
        onDraw(newLayer)
    }

    val shown = made
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.geo_cut)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    HelpButton(Help.CUT)
                    if (busy) CircularProgressIndicator(Modifier.padding(12.dp))
                    // An online project's data does not leave the app (ADR 0018).
                    IconButton(onClick = { saving = true }, enabled = shown != null && !busy && work == null && graph.exportable(project)) { Icon(Icons.Rounded.SaveAlt, stringResource(R.string.geo_section_save)) }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val source: @Composable () -> Unit = {
                if (from != null) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (from.lines.isNotEmpty()) {
                        PickList(stringResource(R.string.geo_cut_line_layer), from.lines, layer, required = true, empty = "") { fid = null; pick(LINE, it) }
                        if (layer.isNotEmpty() && lines != null) PickList(stringResource(R.string.geo_cut_line), lines.orEmpty().map { it.second }, line?.second.orEmpty(), required = true, empty = stringResource(R.string.geo_cut_layer_empty)) { name -> fid = lines?.firstOrNull { it.second == name }?.first }
                    } else {
                        Text(stringResource(R.string.geo_cut_no_line))
                    }
                    if (from.lines.isEmpty()) Button(onClick = { drawOne() }) { Text(stringResource(R.string.geo_cut_draw_line)) }
                    else OutlinedButton(onClick = { drawOne() }) { Text(stringResource(R.string.geo_cut_draw_line)) }
                    PickList(stringResource(R.string.analysis_param_raster), from.heights, picked[RASTER].orEmpty(), required = true, empty = stringResource(R.string.geo_cut_no_dem)) { pick(RASTER, it) }
                }
            }
            val pickers: @Composable () -> Unit = { if (from != null) Sources(from, picked, lack, ::pick) }
            if (shown == null) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    source()
                    if (from == null && failure == null) CircularProgressIndicator()
                    val said = stopped
                    if (said != null) Text(said, color = MaterialTheme.colorScheme.error)
                    else if (from != null && params == null && lack == null && from.lines.isNotEmpty()) Text(stringResource(R.string.geo_cut_pick), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (unsaved) Button(onClick = {
                        scope.launch {
                            val outcome = graph.invoke(Editing.SAVE_ALL)
                            if (outcome is Outcome.Done) reads++ else failure = why(outcome)
                        }
                    }) { Text(stringResource(R.string.geo_cut_save_edits)) }
                    pickers()
                }
            } else {
                Drawn(shown, high, zh, source, onUnit = { onFeature(picked[UNITS].orEmpty(), it) }) {
                    Choices(stringResource(R.string.geo_cut_high), CutFigure.HIGHS.map { n -> Triple(if (n == 1) stringResource(R.string.geo_cut_true) else stringResource(R.string.geo_cut_times, n), n == high) { high = n } })
                    pickers()
                    if (picked[ATTITUDES].orEmpty().isNotEmpty()) {
                        val options = REACHES.associateBy { stringResource(R.string.geo_cut_metres, it) }
                        PickList(stringResource(R.string.geo_cut_reach), options.keys.toList(), options.entries.firstOrNull { it.value == reach }?.key.orEmpty(), required = false, empty = "", none = stringResource(R.string.geo_cut_reach_auto)) { reach = options[it] }
                    }
                    Scales(stringResource(R.string.geo_section_scale_saved), SectionFigure.SCALES.filter { shown.section.line.length * 1000 / it < CutActions.WIDEST * 0.9 }, scale, CutFigure.scaleFor(shown.section.line.length)) { scale = it }
                }
            }
        }
    }

    if (saving) {
        ModalBottomSheet(onDismissRequest = { saving = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for ((icon, name, format) in listOf(Triple(Icons.Rounded.PictureAsPdf, "PDF", "pdf"), Triple(Icons.Rounded.Description, "Word", "docx"), Triple(Icons.Rounded.Image, "PNG", "png"), Triple(Icons.Rounded.Polyline, "SVG", "svg"))) {
                    SheetItem(icon, name) { saving = false; write(format) }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
    work?.let { PackingDialog(stringResource(R.string.geo_sample_making), it, null) }
    saved?.let { file ->
        val share = stringResource(R.string.share_title)
        ExportedDialog(exportedText(file.path, null), onShare = { saved = null; share(context, file, share) }, onDismiss = { saved = null })
    }
    failure?.let { MessageDialog(it) { failure = null } }
}

private const val YES = "yes"

/** The layers that go under the ground's line and the fields read from them; what is still to be picked is said in red. */
@Composable
private fun Sources(from: CutSources, picked: Map<String, String>, lack: Int?, pick: (key: String, value: String, along: Array<String>) -> Unit) {
    val leaveOut = stringResource(R.string.geo_cut_none)
    val none = stringResource(R.string.geo_col_none)
    fun names(layer: String) = from.fields[picked[layer]].orEmpty().map { it.name }
    fun numbers(layer: String) = from.fields[picked[layer]].orEmpty().filter { it.type in NUMBER_TYPES || it.type == "string" }.map { it.name }

    @Composable
    fun field(label: Int, key: String, options: List<String>, nothing: String? = none) =
        PickList(stringResource(label), options, picked[key].orEmpty(), required = nothing == null, empty = stringResource(R.string.geo_no_fields), none = nothing) { pick(key, it, emptyArray()) }

    // Directions, which may be strikes: a name that says so turns the switch on.
    @Composable
    fun attitude(layer: String, direction: String, dip: String, strike: String, nothing: String?) {
        val strikes = picked[strike] == YES
        PickList(stringResource(if (strikes) R.string.geo_field_strike else R.string.geo_cut_direction), numbers(layer), picked[direction].orEmpty(), required = nothing == null, empty = stringResource(R.string.geo_no_numbers), none = nothing) {
            pick(direction, it, emptyArray())
            pick(strike, if (Attitudes.isStrike(it)) YES else "", emptyArray())
        }
        if (picked[direction].orEmpty().isNotEmpty()) {
            Row(Modifier.fillMaxWidth().toggleable(strikes, role = Role.Switch) { pick(strike, if (it) YES else "", emptyArray()) }, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.geo_is_strike), Modifier.weight(1f))
                Switch(strikes, onCheckedChange = null)
            }
        }
        field(R.string.geo_cut_dip, dip, numbers(layer), nothing)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (lack != null) Text(stringResource(lack), color = MaterialTheme.colorScheme.error)
        PickList(stringResource(R.string.geo_cut_units), from.areas, picked[UNITS].orEmpty(), required = false, empty = stringResource(R.string.tool_no_layer), none = leaveOut) { pick(UNITS, it, arrayOf(UNIT_FIELD, ROCK_FIELD)) }
        if (picked[UNITS].orEmpty().isNotEmpty()) {
            field(R.string.geo_cut_unit_field, UNIT_FIELD, names(UNITS), nothing = null)
            field(R.string.geo_cut_rock_field, ROCK_FIELD, names(UNITS), nothing = stringResource(R.string.geo_cut_rock_same))
        }
        PickList(stringResource(R.string.geo_cut_attitudes), from.points, picked[ATTITUDES].orEmpty(), required = false, empty = stringResource(R.string.tool_no_layer), none = leaveOut) { name ->
            pick(ATTITUDES, name, arrayOf(DIRECTION, DIP, STRIKE))
            // Fields that are plainly an attitude's need no picking.
            Attitudes.of(from.fields[name].orEmpty().map { it.name to it.type })?.let { (direction, dip) -> pick(DIRECTION, direction, emptyArray()); pick(DIP, dip, emptyArray()) }
        }
        if (picked[ATTITUDES].orEmpty().isNotEmpty()) attitude(ATTITUDES, DIRECTION, DIP, STRIKE, nothing = null)
        PickList(stringResource(R.string.geo_cut_faults), from.lines, picked[FAULTS].orEmpty(), required = false, empty = stringResource(R.string.tool_no_layer), none = leaveOut) { pick(FAULTS, it, arrayOf(FAULT_FIELD, FAULT_DIRECTION, FAULT_DIP, FAULT_STRIKE)) }
        if (picked[FAULTS].orEmpty().isNotEmpty()) {
            field(R.string.geo_cut_fault_field, FAULT_FIELD, names(FAULTS))
            attitude(FAULTS, FAULT_DIRECTION, FAULT_DIP, FAULT_STRIKE, nothing = none)
        }
    }
}

// The section with what was said of it and what can be chosen.
@Composable
private fun Drawn(made: CutMade, high: Int, zh: Boolean, source: @Composable () -> Unit, onUnit: (Long) -> Unit, options: @Composable () -> Unit) {
    var picked by remember(made) { mutableStateOf<Int?>(null) }
    var figure by remember { mutableStateOf<Figure?>(null) }
    LaunchedEffect(made, high, zh) {
        val size = SectionFigure.Size.SCREEN
        figure = withContext(Dispatchers.Default) { CutFigure.of(made.section, CutFigure.scaleFor(made.section.line.length, size), high, CutTexts.words(zh), textWidth(), size) }
    }
    val notes = remember(made, high, zh) { CutTexts.notes(made, high, zh) }
    val units = made.section.units
    val says = units.joinToString("\n") { "${Sections.metres(it.from)}–${Sections.metres(it.to)}  ${it.name}" }
    ChartLayout(
        source,
        ratio = figure?.let { it.width / it.height } ?: 1.6,
        figure = { modifier -> figure?.let { FigureView(it, says, emptySet(), {}, modifier, patch = picked, onPatch = { p -> picked = p }) } },
        results = {
            picked?.let(units::getOrNull)?.let { u ->
                val detail = listOfNotNull(u.rock.takeIf { it != u.name }, stringResource(R.string.geo_cut_unit_lies, Sections.metres(u.from), Sections.metres(u.to))).joinToString("  ")
                TappedCard(listOf(Tapped(u.id, u.name.ifEmpty { "#${u.id}" }, detail)), onUnit)
            }
            Notes(notes)
        },
        options = { options() },
    )
}

@Composable
private fun Notes(notes: List<CutNote>) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    for (n in notes) Text(n.text, style = MaterialTheme.typography.bodyMedium, color = if (n.wrong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
}
