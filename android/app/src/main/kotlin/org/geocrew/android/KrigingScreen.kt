package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.StatisticsFigures
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.Variogram
import org.geocrew.storage.KrigingActions
import org.geocrew.storage.RasterActions
import org.geocrew.storage.Workspace

/** What raster.krige.look told of a field, as the page shows it. */
private class Looked(o: JsonObject) {
    private fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.doubleOrNull ?: 0.0
    private fun JsonObject.count(key: String) = (this[key] as? JsonPrimitive)?.intOrNull ?: 0
    val samples = o.count("samples")
    val blank = o.count("blank")
    val joined = o.count("joined")
    val stays = o.count("stays")
    val least = o.number("least")
    val most = o.number("most")
    val cell = o.number("cell")
    val steps = (o["steps"] as? JsonArray).orEmpty().map { it.jsonObject }.map { Triple(it.number("distance"), it.number("half"), (it["pairs"] as? JsonPrimitive)?.longOrNull ?: 0) }
    val variogram = o.getValue("variogram").jsonObject.let { v -> Variogram(Variogram.Model.entries.first { it.key == (v["model"] as? JsonPrimitive)?.contentOrNull }, v.number("nugget"), v.number("rise"), v.number("range")) }

    /** The root mean square of what the samples are off by, over their own errors, and how far they go together. */
    val check: Triple<Double, Double, Double>? = (o["check"] as? JsonObject)?.let { Triple(it.number("root"), it.number("scaled"), it.number("together")) }
}

private fun modelName(m: Variogram.Model): Int = when (m) {
    Variogram.Model.SPHERICAL -> R.string.krige_spherical
    Variogram.Model.EXPONENTIAL -> R.string.krige_exponential
    Variogram.Model.GAUSSIAN -> R.string.krige_gaussian
}

private fun short(v: Double) = Numbers.significant(v, 4)

/**
 * Kriging a field of a layer of points of [project]: how its values vary with
 * distance, drawn with the variogram that fits; how well each point is told
 * by the others; and a raster of what lies between them, with one of its
 * errors, shown on the map by [onMap] with the ground it is of.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun KrigingScreen(graph: AppGraph, project: String, onBack: () -> Unit, onMap: (List<Double>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zh = AppLanguage.speaking(context) != "en"
    // The number fields of each layer of points.
    var layers by remember { mutableStateOf<Map<String, List<String>>?>(null) }
    var layer by rememberSaveable { mutableStateOf("") }
    var field by rememberSaveable(layer) { mutableStateOf("") }
    var model by rememberSaveable { mutableStateOf<String?>(null) }
    var own by rememberSaveable(layer, field) { mutableStateOf(false) }
    var nugget by rememberSaveable(layer, field) { mutableStateOf("") }
    var rise by rememberSaveable(layer, field) { mutableStateOf("") }
    var range by rememberSaveable(layer, field) { mutableStateOf("") }
    var cell by rememberSaveable(layer, field) { mutableStateOf("") }
    var errors by rememberSaveable { mutableStateOf(true) }
    var name by rememberSaveable(layer, field) { mutableStateOf("") }
    var looked by remember { mutableStateOf<Looked?>(null) }
    var failed by remember { mutableStateOf<Outcome?>(null) }
    var looking by remember { mutableStateOf(false) }
    var work by remember { mutableStateOf<LongWork?>(null) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var made by remember { mutableStateOf<Pair<List<String>, List<Double>?>?>(null) }
    var unmade by remember { mutableStateOf<Outcome?>(null) }

    LaunchedEffect(project) {
        val about = (graph.open(project) as? Outcome.Done)?.output as? JsonObject
        val found = about?.let(::listedLayers).orEmpty().filter { it.geometry?.contains("POINT") == true }.associate { l ->
            l.name to formFields((graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", l.name) }) as? Outcome.Done)?.output as? JsonObject).filter { it.type in NUMBER_TYPES }.map { it.name }
        }
        layers = found
        if (layer !in found) layer = found.keys.singleOrNull().orEmpty()
    }
    fun figures() = listOf(nugget, rise, range).map { it.trim().toDoubleOrNull()?.takeIf(Double::isFinite) }
    val badOwn = own && figures().let { (n, r, a) -> n == null || r == null || a == null || n < 0 || r < 0 || a <= 0 }
    val badCell = cell.isNotBlank() && (cell.trim().toDoubleOrNull()?.takeIf(Double::isFinite) ?: 0.0) <= 0
    fun params() = buildJsonObject {
        put("layer", layer)
        put("field", field)
        put("language", if (zh) "zh" else "en")
        if (own) {
            val (n, r, a) = figures()
            put("model", model ?: looked!!.variogram.model.key)
            put("nugget", n)
            put("rise", r)
            put("range", a)
        } else model?.let { put("model", it) }
    }
    // What is typed is looked at once it has been let be for a moment.
    val asked = if (layer.isEmpty() || field.isEmpty() || badOwn || (own && looked == null)) null else params()
    LaunchedEffect(asked) {
        if (asked == null) return@LaunchedEffect
        if (own) delay(500)
        looking = true
        failed = null
        try {
            val o = graph.invoke(KrigingActions.LOOK, asked)
            if (o is Outcome.Done) looked = withContext(Dispatchers.Default) { Looked(o.output.jsonObject) } else {
                failed = o
                looked = null
            }
        } finally {
            looking = false
        }
    }

    fun make() = scope.launch {
        progress = null
        val run = LongWork { at, of -> progress = at to of }
        work = run
        val all = JsonObject(
            params() + buildJsonObject {
                cell.trim().toDoubleOrNull()?.let { put("cell", it) }
                put("errors", errors)
                if (name.isNotBlank()) put("name", name.trim())
            },
        )
        try {
            val o = withContext(LongWork.current.asContextElement(run)) { graph.invoke(KrigingActions.MAKE, all) }
            if (o is Outcome.Done) {
                val names = (o.output.jsonObject["made"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                // Greys say little of how much is where; its colours are the user's to change, as any raster's.
                for (n in names) graph.invoke(RasterActions.DISPLAY, buildJsonObject { put("name", n); put("render", RENDER_RELIEF); put("ramp", "blue_red"); if (n != names.first()) put("visible", false) })
                made = names to listedRasters(o.output.jsonObject).firstOrNull { it.name == names.firstOrNull() }?.extent
            } else unmade = o
        } catch (_: LongWork.Stopped) {
            // Nothing is left of it, and nothing to say.
        } finally {
            work = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.krige)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = { HelpButton(Help.KRIGING) },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val source: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PickList(stringResource(R.string.analysis_param_layer), layers.orEmpty().keys.toList(), layer, required = true, empty = stringResource(R.string.krige_no_points)) { layer = it }
                    if (layer.isNotEmpty()) PickList(stringResource(R.string.krige_field), layers.orEmpty()[layer].orEmpty(), field, required = true, empty = stringResource(R.string.krige_no_numbers)) {
                        looked = null
                        field = it
                    }
                }
            }
            val now = looked
            if (now == null) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (layers != null) source()
                    when {
                        looking || layers == null -> CircularProgressIndicator()
                        failed != null -> Text(whyNot(failed!!), color = MaterialTheme.colorScheme.error)
                        field.isEmpty() -> Text(stringResource(R.string.krige_pick), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Models(model) { model = it }
                }
            } else {
                val words = listOf(R.string.krige_x, R.string.krige_y, R.string.krige_range_mark).map { stringResource(it) }
                var figure by remember { mutableStateOf<Figure?>(null) }
                LaunchedEffect(now, words) {
                    figure = withContext(Dispatchers.Default) { if (now.steps.isEmpty()) null else StatisticsFigures.variogram(now.steps, now.variogram::at, now.variogram.range, words[0], words[1], words[2], textWidth()) }
                }
                val said = told(now)
                ChartLayout(
                    source,
                    ratio = figure?.let { it.width / it.height } ?: 1.3,
                    figure = { modifier -> figure?.let { FigureView(it, said.joinToString("\n"), emptySet(), {}, modifier) } },
                    results = { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { for (t in said) Text(t, style = MaterialTheme.typography.bodyMedium) } },
                    options = {
                        Models(model) { model = it }
                        Toggle(stringResource(R.string.krige_own), stringResource(R.string.krige_own_about), own) { on ->
                            // From what was worked out, to be changed from there.
                            if (on) now.variogram.let { v ->
                                nugget = short(v.nugget)
                                rise = short(v.rise)
                                range = short(v.range)
                            }
                            own = on
                        }
                        if (own) {
                            Figures(R.string.krige_nugget, nugget, (nugget.trim().toDoubleOrNull() ?: -1.0) < 0) { nugget = it }
                            Figures(R.string.krige_rise, rise, (rise.trim().toDoubleOrNull() ?: -1.0) < 0) { rise = it }
                            Figures(R.string.krige_range, range, (range.trim().toDoubleOrNull() ?: 0.0) <= 0) { range = it }
                        }
                        Figures(R.string.krige_cell, cell, badCell, hint = short(now.cell)) { cell = it }
                        OutlinedTextField(name, { name = it.take(100) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.krige_name)) }, placeholder = { Text("$layer $field ${stringResource(R.string.krige)}") }, singleLine = true)
                        Toggle(stringResource(R.string.krige_errors), stringResource(R.string.krige_errors_about), errors) { errors = it }
                        Button(onClick = ::make, enabled = !badOwn && !badCell && !looking && work == null) { Text(stringResource(R.string.krige_make)) }
                    },
                )
            }
        }
    }
    work?.let { PackingDialog(stringResource(R.string.krige_making), it, progress) }
    made?.let { (names, ground) ->
        AppDialog(
            onDismissRequest = { made = null },
            text = { Text(stringResource(R.string.krige_made, names.joinToString(stringResource(R.string.list_separator)))) },
            confirmButton = { if (ground != null) TextButton(onClick = { made = null; onMap(ground) }) { Text(stringResource(R.string.krige_show)) } },
            dismissButton = { TextButton(onClick = { made = null }) { Text(stringResource(R.string.close)) } },
        )
    }
    unmade?.let { o -> MessageDialog(whyNot(o)) { unmade = null } }
}

@Composable
private fun whyNot(o: Outcome): String = when ((o as? Outcome.Failed)?.code) {
    KrigingActions.TOO_FEW -> stringResource(R.string.krige_too_few)
    KrigingActions.TOO_FINE -> stringResource(R.string.krige_too_fine)
    KrigingActions.NOT_WRITTEN -> stringResource(R.string.pdf_failed)
    else -> FailureTexts(unsaved = stringResource(R.string.geo_section_unsaved), failed = failures(), start = stringResource(R.string.start_failed)).of(o)
}

// What the figure and the check come to, a sentence each.
@Composable
private fun told(l: Looked): List<String> {
    val v = l.variogram
    return listOfNotNull(
        stringResource(R.string.krige_samples, l.samples, short(l.least), short(l.most)),
        if (l.blank > 0) stringResource(R.string.krige_blank, l.blank) else null,
        if (l.joined > 0) stringResource(R.string.krige_joined, l.joined) else null,
        if (l.stays > 0) stringResource(R.string.krige_stays, l.stays) else null,
        if (v.rise <= v.nugget * 0.01) stringResource(R.string.krige_flat) else stringResource(R.string.krige_fit, stringResource(modelName(v.model)), short(v.nugget), short(v.rise), short(v.range)),
        l.check?.let { (root, scaled, together) ->
            stringResource(R.string.krige_check, short(root), Numbers.significant(together, 2)) +
                stringResource(if (scaled > 1.25) R.string.krige_check_small else if (scaled < 0.75) R.string.krige_check_large else R.string.krige_check_good)
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Models(picked: String?, onPick: (String?) -> Unit) = Column {
    Text(stringResource(R.string.krige_model), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = picked == null, onClick = { onPick(null) }, label = { Text(stringResource(R.string.krige_model_auto)) })
        for (m in Variogram.Model.entries) FilterChip(selected = picked == m.key, onClick = { onPick(m.key) }, label = { Text(stringResource(modelName(m))) })
    }
}

@Composable
private fun Figures(label: Int, value: String, wrong: Boolean, hint: String? = null, onChange: (String) -> Unit) = OutlinedTextField(
    value, { onChange(it.take(20)) }, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, placeholder = hint?.let { { Text(it) } }, singleLine = true, isError = wrong,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
)
