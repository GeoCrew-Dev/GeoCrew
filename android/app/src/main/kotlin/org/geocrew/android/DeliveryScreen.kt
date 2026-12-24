package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.cos
import kotlin.math.ln
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.MapDrawing
import org.geocrew.core.project.Templates
import org.geocrew.core.style.StyleRange
import org.geocrew.core.style.StyleRule
import org.geocrew.core.style.boundText
import org.geocrew.storage.AnalysisActions
import org.geocrew.storage.Crs
import org.geocrew.storage.DeliveryActions
import org.geocrew.storage.DeliveryTexts
import org.geocrew.storage.Finding
import org.geocrew.storage.NotLooked
import org.geocrew.storage.Workspace
import org.geocrew.storage.Wrong

/** What a check gave, as delivery.check tells it: all there is of each kind, and the first of them. */
internal class Checked(val counts: Map<Wrong, Int>, val found: Map<Wrong, List<Finding>>, val notLooked: List<NotLooked>)

internal fun checkedOf(o: JsonObject): Checked {
    fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    val found = (o["problems"] as? JsonArray).orEmpty().mapNotNull { p ->
        val f = p as? JsonObject ?: return@mapNotNull null
        Finding(
            Wrong.of(f.text("what").orEmpty()) ?: return@mapNotNull null, f.text("layer").orEmpty(), (f["fid"] as? JsonPrimitive)?.longOrNull, f.text("name"), (f["other"] as? JsonPrimitive)?.longOrNull, f.text("other_name"),
            (f["size"] as? JsonPrimitive)?.doubleOrNull, (f["bounds"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size == 4 },
        )
    }
    val counts = (o["counts"] as? JsonObject).orEmpty().mapNotNull { (id, n) -> Wrong.of(id)?.let { it to ((n as? JsonPrimitive)?.intOrNull ?: 0) } }.toMap()
    val not = (o["not_looked"] as? JsonArray).orEmpty().mapNotNull { n -> (n as? JsonObject)?.let { NotLooked(Wrong.of(it.text("what").orEmpty()) ?: return@mapNotNull null, it.text("layer").orEmpty(), it.text("why").orEmpty()) } }
    return Checked(counts, found.groupBy { it.what }, not)
}

/** The map's zoom at which a dp of the screen is as much ground as the same length on paper at 1:[scale]: what a style shows from some zoom on goes by it. */
internal fun zoomFor(scale: Int, latitude: Double): Double = ln(40_075_016.7 * cos(Math.toRadians(latitude)) / (512 * MapDrawing.MM_PER_DP / 1000 * scale)) / ln(2.0)

private val LEASTS = listOf(0, 1, 10, 100, 1_000)

/**
 * The check of [project] before it is handed over: what is missing or wrong in
 * the layers picked, by kind; one tapped leads to it on the map ([onZoom]).
 * Then all of it packed in one zip, with what was still wrong written down in it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeliveryScreen(graph: AppGraph, project: String, onBack: () -> Unit, onZoom: (Zoom) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zh = AppLanguage.speaking(context) != "en"
    var reads by remember { mutableIntStateOf(0) }
    var about by remember { mutableStateOf<JsonObject?>(null) }
    var fields by remember { mutableStateOf<Map<String, List<FormField>>>(emptyMap()) }
    // The layers taken out: one made later is looked at unless it is taken out too.
    var without by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var area by rememberSaveable { mutableStateOf("") }
    var least by rememberSaveable { mutableIntStateOf(1) }
    var nameField by rememberSaveable { mutableStateOf("") }
    var descriptionField by rememberSaveable { mutableStateOf("") }
    var checked by remember { mutableStateOf<Checked?>(null) }
    var busy by remember { mutableStateOf(false) }
    var stopped by remember { mutableStateOf<String?>(null) }
    var unsaved by remember { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var map by rememberSaveable { mutableStateOf(true) }
    var book by rememberSaveable { mutableStateOf(true) }
    var photos by rememberSaveable { mutableStateOf(true) }
    var dateField by rememberSaveable { mutableStateOf("") }
    var word by rememberSaveable { mutableStateOf(false) }
    var work by remember { mutableStateOf<LongWork?>(null) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var made by remember { mutableStateOf<Pair<JsonObject, Int?>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val texts = FailureTexts(unsaved = stringResource(R.string.geo_book_unsaved), failed = failures(), start = stringResource(R.string.start_failed))
    val words = mapOf(
        AnalysisActions.UNSAVED to stringResource(R.string.geo_hand_unsaved), AnalysisActions.NOT_AREAS to stringResource(R.string.geo_hand_no_areas), AnalysisActions.NO_CRS to stringResource(R.string.geo_hand_no_crs),
        DeliveryActions.NO_SPACE to stringResource(R.string.geo_hand_no_space), Workspace.NOTHING_TO_EXPORT to stringResource(R.string.geo_hand_nothing),
    )
    fun why(o: Outcome) = (o as? Outcome.Failed)?.let { words[it.code] } ?: texts.of(o)

    LaunchedEffect(project, reads) {
        val opened = graph.open(project)
        if (opened !is Outcome.Done) {
            failure = texts.of(opened)
            return@LaunchedEffect
        }
        val now = opened.output.jsonObject
        fields = listedLayers(now).associate { l -> l.name to formFields((graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", l.name) }) as? Outcome.Done)?.output as? JsonObject) }
        about = now
    }

    val layers = about?.let(::listedLayers).orEmpty()
    val within = area.takeIf { a -> layers.any { it.name == a } }.orEmpty()
    val picked = layers.map { it.name }.filter { it !in without && it != within }
    val params = if (about == null || picked.isEmpty()) null else buildJsonObject {
        putJsonArray("layers") { picked.forEach { add(it) } }
        if (within.isNotEmpty()) put("area", within)
        put("least", least)
        if (nameField.isNotEmpty()) put("name_field", nameField)
        if (descriptionField.isNotEmpty()) put("description_field", descriptionField)
    }
    LaunchedEffect(params, reads) {
        stopped = null
        unsaved = false
        if (params == null) {
            checked = null
            return@LaunchedEffect
        }
        busy = true
        val run = LongWork()
        try {
            val outcome = withContext(LongWork.current.asContextElement(run)) { graph.invoke(DeliveryActions.CHECK, JsonObject(params + ("limit" to JsonPrimitive(500)))) }
            checked = (outcome as? Outcome.Done)?.let { checkedOf(it.output.jsonObject) }
            if (outcome !is Outcome.Done) stopped = why(outcome)
            unsaved = (outcome as? Outcome.Failed)?.code == AnalysisActions.UNSAVED
        } catch (_: LongWork.Stopped) {
            // Another check took its place.
        } finally {
            run.stop()
            busy = false
        }
    }

    // What a layer has several dates for a record to go by has to be told, or the notebook cannot be made.
    val points = layers.filter { it.name in picked && "POINT" in it.geometry.orEmpty().uppercase() }.ifEmpty { layers.filter { it.name in picked } }.map { fields[it.name].orEmpty() }
    val dates = points.flatten().filter { it.type == "date" || it.type == "datetime" }.map { it.name }.distinct()
    val unsure = points.any { f -> f.count { it.type == "date" || it.type == "datetime" } > 1 && Templates.TRACK.column(Templates.STARTED, f.map { it.name }) == null }
    val exportable = graph.exportable(project)
    val rangeText = stringResource(R.string.style_range)
    val moreText = stringResource(R.string.pdf_more)
    val noMemory = stringResource(R.string.failure_out_of_memory)
    val rules = layerObjects(about).flatMap { styleOf(it, Color.Black).rules.orEmpty() }.distinct().associateWith { ruleText(it) }

    fun pack() = scope.launch {
        progress = null
        val run = LongWork { at, of -> progress = at to of }
        work = run
        var pdf: File? = null
        try {
            var noMap: Int? = null
            if (map) {
                val drawn = wholeMap(graph, project, about ?: return@launch, picked.toSet() + within, context.cacheDir, { rangeText.format(boundText(it.from), boundText(it.to)) }, { rules[it] ?: it.name ?: it.where }) { moreText.format(it) }
                pdf = drawn.file
                noMap = drawn.problem
            }
            val all = buildJsonObject {
                params?.forEach { (k, v) -> put(k, v) }
                pdf?.let { put("map", it.path) }
                put("notebook", book)
                put("photos", photos)
                if (dateField in dates) put("date_field", dateField)
                put("format", if (word) "docx" else "pdf")
                put("language", if (zh) "zh" else "en")
            }
            val outcome = withContext(LongWork.current.asContextElement(run)) { graph.invoke(DeliveryActions.PACK, all) }
            if (outcome is Outcome.Done) made = outcome.output.jsonObject to noMap else failure = if ((outcome as? Outcome.Failed)?.code == AnalysisActions.UNSAVED) texts.unsaved else why(outcome)
        } catch (_: LongWork.Stopped) {
            // Nothing is left of it, and nothing to say.
        } catch (_: OutOfMemoryError) {
            failure = noMemory
        } finally {
            // It is in the zip.
            pdf?.delete()
            work = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.geo_hand)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    HelpButton(Help.DELIVERY)
                    Button(onClick = { pack() }, enabled = params != null && !busy && !unsaved && work == null && exportable && (!book || !unsure || dateField in dates), modifier = Modifier.padding(end = 8.dp)) { Text(stringResource(R.string.geo_hand_pack)) }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (!exportable) Text(stringResource(R.string.failure_online_project), color = MaterialTheme.colorScheme.error)
                if (about != null && layers.isEmpty()) Text(stringResource(R.string.tool_no_layer))
                if (layers.isNotEmpty()) Choices(stringResource(R.string.geo_hand_layers), layers.filter { it.name != within }.map { l -> Triple(l.name, l.name in picked) { without = if (l.name in without) without - l.name else without + l.name } })
                val areas = layers.filter { "POLYGON" in it.geometry.orEmpty().uppercase() }.map { it.name }
                if (areas.isNotEmpty()) PickList(stringResource(R.string.geo_hand_area), areas, within, required = false, empty = "", none = stringResource(R.string.geo_hand_no_area)) { area = it }

                val said = stopped
                val now = checked
                when {
                    busy -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.geo_hand_checking))
                    }
                    said != null -> {
                        Text(said, color = MaterialTheme.colorScheme.error)
                        if (unsaved) Button(onClick = {
                            scope.launch {
                                val outcome = graph.invoke(Editing.SAVE_ALL)
                                if (outcome is Outcome.Done) reads++ else failure = why(outcome)
                            }
                        }) { Text(stringResource(R.string.geo_cut_save_edits)) }
                    }
                    now != null -> Results(now, zh, open, { id -> open = if (id in open) open - id else open + id }) { f ->
                        val fid = f.fid
                        val other = f.other
                        // Two of them, or the ground between: shown whole. One alone is opened, to be put right there.
                        onZoom(if (fid == null) Zoom("", bounds = f.box) else if (f.what == Wrong.OVERLAP && other != null) Zoom(f.layer, fids = setOf(fid, other)) else Zoom(f.layer, fid))
                    }
                }
                if (now != null && now.notLooked.any { it.why == org.geocrew.storage.DeliveryCheck.NO_FIELD } || nameField.isNotEmpty() || descriptionField.isNotEmpty()) {
                    val texted = picked.flatMap { fields[it].orEmpty() }.filter { it.type == "string" }.map { it.name }.distinct()
                    if (texted.isNotEmpty()) {
                        PickList(stringResource(R.string.geo_hand_name_field), texted, nameField.takeIf { it in texted }.orEmpty(), required = false, empty = "", none = stringResource(R.string.geo_hand_by_itself)) { nameField = it }
                        PickList(stringResource(R.string.geo_hand_description_field), texted, descriptionField.takeIf { it in texted }.orEmpty(), required = false, empty = "", none = stringResource(R.string.geo_hand_by_itself)) { descriptionField = it }
                    }
                }
                if (areas.any { it in picked }) Choices(stringResource(R.string.geo_hand_least), LEASTS.map { n -> Triple(if (n == 0) stringResource(R.string.geo_hand_all) else stringResource(R.string.geo_hand_square, n), n == least) { least = n } })

                HorizontalDivider()
                Column {
                    Text(stringResource(R.string.geo_hand_inside), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.geo_hand_always), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
                    Turn(R.string.geo_hand_map, map) { map = it }
                    Turn(R.string.geo_book, book) { book = it }
                    Turn(R.string.geo_hand_photos, photos) { photos = it }
                }
                if (book && dates.size > 1) {
                    PickList(stringResource(R.string.geo_book_date_field), dates, dateField.takeIf { it in dates }.orEmpty(), required = unsure, empty = "", none = if (unsure) null else stringResource(R.string.geo_hand_by_itself)) { dateField = it }
                }
                Choices(stringResource(R.string.geo_hand_format), listOf(false to R.string.geo_book_pdf, true to R.string.geo_book_docx).map { (w, label) -> Triple(stringResource(label), word == w) { word = w } })
            }
        }
    }

    work?.let { PackingDialog(stringResource(R.string.geo_hand_packing), it, progress) }
    made?.let { (m, noMap) ->
        fun number(key: String) = (m[key] as? JsonPrimitive)?.intOrNull ?: 0
        val file = File((m.getValue("path") as JsonPrimitive).content)
        val share = stringResource(R.string.share_title)
        val said = listOfNotNull(
            exportedText(file.path, null),
            number("photos").takeIf { it > 0 }?.let { pluralStringResource(R.plurals.geo_hand_photos_in, it, it) },
            number("photos_missing").takeIf { it > 0 }?.let { pluralStringResource(R.plurals.geo_book_missing, it, it) },
            noMap?.let { stringResource(R.string.geo_hand_without_map, stringResource(it)) },
            if (book && m["no_notebook"] != null) stringResource(R.string.geo_hand_without_book) else null,
            number("filtered_out").takeIf { it > 0 }?.let { pluralStringResource(R.plurals.geo_filtered_out, it, it) },
            number("problems").takeIf { it > 0 }?.let { pluralStringResource(R.plurals.geo_hand_still, it, it) },
        )
        ExportedDialog(said.joinToString("\n\n"), onShare = { made = null; share(context, file, share) }, onDismiss = { made = null })
    }
    failure?.let { MessageDialog(it) { failure = null } }
}

private fun layerObjects(about: JsonObject?): List<JsonObject> = (about?.get("layers") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

@Composable
private fun Turn(label: Int, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(on, role = Role.Switch) { set(it) }, verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f).padding(end = 8.dp))
        Switch(on, onCheckedChange = null)
    }
}

/** What was found, kind by kind: how many, and under a tap each of them. */
@Composable
private fun Results(c: Checked, zh: Boolean, open: List<String>, toggle: (String) -> Unit, onTap: (Finding) -> Unit) {
    val total = c.counts.values.sum()
    Column {
        Text(
            if (total == 0) stringResource(R.string.geo_hand_fine) else pluralStringResource(R.plurals.geo_hand_found, total, total),
            style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp),
        )
        for (what in Wrong.entries) {
            val n = c.counts[what] ?: continue
            val on = what.id in open
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { toggle(what.id) }, verticalAlignment = Alignment.CenterVertically) {
                Text(DeliveryTexts.title(what, zh), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Text("$n", Modifier.padding(horizontal = 8.dp), color = MaterialTheme.colorScheme.error)
                Icon(if (on) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
            }
            if (on) {
                var shown by remember(what) { mutableIntStateOf(PAGE) }
                val all = c.found[what].orEmpty()
                for (f in all.take(shown)) {
                    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onTap(f) }.padding(start = 16.dp, top = 6.dp, bottom = 6.dp), verticalArrangement = Arrangement.Center) {
                        Text(DeliveryTexts.line(f, zh), style = MaterialTheme.typography.bodyMedium)
                        Text(f.layer, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (all.size > shown) TextButton(onClick = { shown += PAGE * 4 }) { Text(stringResource(R.string.geo_hand_more, all.size - shown)) }
                else if (n > all.size) Text(stringResource(R.string.geo_hand_not_all, all.size), Modifier.padding(start = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
        for (n in c.notLooked) Text(DeliveryTexts.notLooked(n, zh), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private const val PAGE = 25

/** Those of [names] of [about]'s layers, a project as project.current has it, that show, as a PDF on one sheet in [dir], drawn as "Map to PDF" does what the screen shows. */
private suspend fun wholeMap(graph: AppGraph, project: String, about: JsonObject, names: Set<String>, dir: File, range: (StyleRange) -> String, rule: (StyleRule) -> String, more: (Int) -> String): PdfMade {
    val corners = ArrayList<Pair<Double, Double>>()
    val shown = layerObjects(about).filter { (it["visible"] as? JsonPrimitive)?.contentOrNull != "false" && (it["name"] as? JsonPrimitive)?.contentOrNull in names }
    for (layer in shown) {
        val name = (layer["name"] as? JsonPrimitive)?.contentOrNull ?: continue
        val srs = (layer["srs"] as? JsonPrimitive)?.contentOrNull ?: continue
        val info = (graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", name); put("extent", true) }) as? Outcome.Done)?.output as? JsonObject
        val box = (info?.get("extent") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size == 4 } ?: continue
        for (x in listOf(box[0], box[2])) for (y in listOf(box[1], box[3])) convertPosition(graph, Position(x, y, srs), Crs.LONGITUDE_LATITUDE)?.let { corners += it.x to it.y }
    }
    if (corners.isEmpty()) return PdfMade(problem = R.string.pdf_empty)
    // A twentieth more all round, and some ground round a single point.
    val wide = maxOf(0.001, (corners.maxOf { it.first } - corners.minOf { it.first }) * 0.05)
    val high = maxOf(0.001, (corners.maxOf { it.second } - corners.minOf { it.second }) * 0.05)
    val round = corners.flatMap { (x, y) -> listOf(x - wide to y - high, x + wide to y + high) }.map { (x, y) -> x.coerceIn(-180.0, 180.0) to y.coerceIn(-90.0, 90.0) }
    val edges = listOf(round.minOf { it.first }, round.maxOf { it.first }).flatMap { x -> listOf(round.minOf { it.second }, round.maxOf { it.second }).map { x to it } }
    val (plan, problem) = planPdf(edges, 0.0, { crsName(graph, it) }) { at, to -> convertPosition(graph, at, to) }
    if (plan == null) return PdfMade(problem = problem)
    val zoom = zoomFor(plan.sheet.scale, corners.map { it.second }.average())
    return makePdf(graph, PdfPlan(plan.srs, plan.srsName, plan.sheet, plan.north, zoom), plan.sheet.scale, project, project, shown, range, rule, more, dir)
}
