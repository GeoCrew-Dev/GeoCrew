package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.TableChart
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
import org.geocrew.core.files.manual.Help
import org.geocrew.core.geology.ColumnBed
import org.geocrew.core.geology.ColumnFigure
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.MeasuredSection
import org.geocrew.core.geology.SectionFields
import org.geocrew.core.geology.SectionFigure
import org.geocrew.core.geology.SectionProblem
import org.geocrew.core.geology.Sections
import org.geocrew.core.geology.Values
import org.geocrew.core.geology.sectionFields
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Templates
import org.geocrew.core.report.SectionReport
import org.geocrew.storage.Projects
import org.geocrew.storage.SectionActions
import org.geocrew.storage.SectionTexts
import org.geocrew.storage.Workspace

/** What the page of a measured section shows. */
internal enum class SectionView(val label: Int) { SECTION(R.string.geo_section_figure), COLUMN(R.string.geo_section_column), TABLES(R.string.geo_section_tables) }

/** The two layers sections are read from: their names, features and fields. */
internal class SectionLayers(val legs: String, val beds: String, val legRows: List<JsonObject>, val bedRows: List<JsonObject>, val fields: SectionFields) {
    val numbers: List<String> = Sections.numbers(legRows, bedRows, fields)
}

/** What is wrong or odd about a section, in words. */
@Composable
internal fun problemText(p: SectionProblem): String {
    val metres = Sections.metres(p.value ?: 0.0)
    // Its ground went to another bed, which looks right and is not.
    val passedOn = p.next?.let { stringResource(R.string.geo_section_passed_on, it) }.orEmpty()
    return when (p.kind) {
        SectionProblem.Kind.LEG_GAP -> stringResource(R.string.geo_section_leg_gap, p.name, p.next.orEmpty())
        SectionProblem.Kind.LEG_VALUES -> stringResource(R.string.geo_section_leg_values, p.name.ifEmpty { "?" })
        SectionProblem.Kind.LEG_TWICE -> stringResource(R.string.geo_section_leg_twice, p.name)
        SectionProblem.Kind.BED_NO_LEG -> stringResource(R.string.geo_section_bed_no_leg, p.name) + passedOn
        SectionProblem.Kind.BED_PAST_END -> stringResource(R.string.geo_section_bed_past, p.name, metres) + passedOn
        SectionProblem.Kind.BED_NOTHING -> stringResource(R.string.geo_section_bed_nothing, p.name) + passedOn
        SectionProblem.Kind.BED_NOT_NUMBER -> stringResource(R.string.geo_section_bed_not_number, p.name) + passedOn
        SectionProblem.Kind.BED_OUT_OF_TURN -> stringResource(R.string.geo_section_bed_turn, p.name)
        SectionProblem.Kind.BED_ATTITUDE -> stringResource(R.string.geo_section_bed_attitude, p.name)
        SectionProblem.Kind.NO_ATTITUDE -> stringResource(R.string.geo_section_no_attitude)
        SectionProblem.Kind.REST -> stringResource(R.string.geo_section_rest, metres)
        SectionProblem.Kind.OTHER_WAY -> stringResource(R.string.geo_section_other_way, p.name)
    }
}

/**
 * Measured sections of [project] (ADR 0027): legs and beds are put in, here or on
 * the map, and it shows what they come to, as a section, a column and
 * tables; all of it goes to a file. A tap on a bed or on what is wrong
 * leads to its row ([onFeature]).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SectionScreen(graph: AppGraph, project: String, onBack: () -> Unit, onFeature: (layer: String, fid: Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zh = AppLanguage.speaking(context) != "en"
    var reads by remember { mutableIntStateOf(0) }
    var layers by remember { mutableStateOf<SectionLayers?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var number by rememberSaveable { mutableStateOf<String?>(null) }
    var view by rememberSaveable { mutableStateOf(SectionView.SECTION) }
    var unfolded by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var lastOnTop by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var scale by rememberSaveable { mutableStateOf<Int?>(null) }
    var columnScale by rememberSaveable { mutableStateOf<Int?>(null) }
    var adding by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var work by remember { mutableStateOf<LongWork?>(null) }
    var saved by remember { mutableStateOf<File?>(null) }
    val notWorkedOut = stringResource(R.string.geo_section_not_worked_out)
    val notKept = stringResource(R.string.geo_section_not_kept)
    val saveFailed = stringResource(R.string.geo_save_failed)
    val texts = FailureTexts(unsaved = stringResource(R.string.geo_section_unsaved), failed = failures(), start = stringResource(R.string.start_failed))

    LaunchedEffect(project, reads) {
        val opened = graph.open(project)
        if (opened !is Outcome.Done) {
            failure = texts.of(opened)
            loaded = true
            return@LaunchedEffect
        }
        // The first two layers whose fields are a section's; the page makes such a pair when there is none.
        val named = listedLayers(opened.output.jsonObject).map { l ->
            l.name to formFields((graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", l.name) }) as? Outcome.Done)?.output as? JsonObject).map { it.name }
        }
        val pair = named.firstNotNullOfOrNull { (l, a) -> named.firstNotNullOfOrNull { (b, c) -> sectionFields(a, c)?.takeIf { l != b }?.let { Triple(l, b, it) } } }
        layers = pair?.let { (l, b, fields) ->
            // Whatever their filters: a section without one of its legs would come out wrong.
            val (one, two) = listOf(l, b).map { name ->
                val given = graph.invoke(Workspace.FEATURES, buildJsonObject { put("layer", name) })
                if (given !is Outcome.Done) {
                    failure = texts.of(given)
                    loaded = true
                    return@LaunchedEffect
                }
                Values.features(given.output as? JsonObject)
            }
            SectionLayers(l, b, one, two, fields)
        }
        val numbers = layers?.numbers.orEmpty()
        if (number !in numbers) number = numbers.lastOrNull()
        loaded = true
    }

    val from = layers
    val chosen = number?.takeIf { from != null && it in from.numbers }
    val (section, problems) = remember(from, chosen) { if (from == null || chosen == null) null to emptyList() else Sections.of(chosen, from.legRows, from.bedRows, from.fields) }
    val flat = unfolded ?: (section?.doubles == true)
    val onTop = lastOnTop ?: (section?.upward != false)
    val (column, notInColumn) = remember(section, onTop) { section?.column(onTop) ?: (emptyList<ColumnBed>() to 0) }
    val title = listOf(chosen.orEmpty(), stringResource(R.string.geo_section)).filter { it.isNotEmpty() }.joinToString(" ")
    val columnTitle = "$title ${stringResource(R.string.geo_section_column)}"

    fun sectionPage(s: MeasuredSection) = SectionFigure.of(s, scale ?: SectionFigure.scaleFor(s, flat), flat, SectionTexts.section(zh), textWidth(), title = title, notes = SectionReport(s, title, zh).warnings())
    fun columnPages() = ColumnFigure.of(column, columnScale ?: ColumnFigure.scaleFor(column), columnTitle, SectionTexts.column(zh), textWidth(), rising = true)

    // The tables, or all of it, by the action; the figure in view, by the page.
    fun write(format: String) = scope.launch {
        val run = LongWork()
        work = run
        val params = buildJsonObject {
            put("legs", from?.legs)
            put("beds", from?.beds)
            put("section", chosen)
            put("format", format)
            put("language", if (zh) "zh" else "en")
            put("unfolded", flat)
            put("last_on_top", onTop)
            scale?.let { put("scale", it) }
            columnScale?.let { put("column_scale", it) }
        }
        try {
            val outcome = withContext(LongWork.current.asContextElement(run)) { graph.invoke(SectionActions.REPORT, params) }
            if (outcome is Outcome.Done) saved = (outcome.output.jsonObject["path"] as? JsonPrimitive)?.contentOrNull?.let(::File)
            else failure = when ((outcome as? Outcome.Failed)?.code) {
                SectionActions.NOT_WORKED_OUT -> notWorkedOut
                org.geocrew.storage.AnalysisActions.NOT_KEPT -> notKept
                else -> texts.of(outcome)
            }
        } catch (_: LongWork.Stopped) {
            // Nothing is left of it, and nothing to say.
        } finally {
            work = null
        }
    }

    fun picture(format: FigureFormat) = scope.launch {
        val s = section ?: return@launch
        val pages = withContext(Dispatchers.Default) { if (view == SectionView.COLUMN) columnPages() else listOf(sectionPage(s)) }
        val (file, wrong) = trySaving(pages, format, File(graph.root, Projects.EXPORTS), if (view == SectionView.COLUMN) columnTitle else title)
        saved = file
        if (wrong != null) failure = saveFailed
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.geo_section)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    HelpButton(Help.SECTION)
                    // An online project's data does not leave the app (ADR 0018).
                    IconButton(onClick = { saving = true }, enabled = section != null && work == null && graph.exportable(project)) { Icon(Icons.Rounded.SaveAlt, stringResource(R.string.geo_section_save)) }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val source: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (from != null && from.numbers.size > 1) Choices(stringResource(R.string.geo_section_number), from.numbers.map { n -> Triple(n.ifEmpty { "–" }, n == chosen) { number = n } })
                    if (from != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { adding = LEG }) { Text(stringResource(R.string.geo_section_add_leg)) }
                        OutlinedButton(onClick = { adding = BED }, enabled = from.legRows.isNotEmpty()) { Text(stringResource(R.string.geo_section_add_bed)) }
                    }
                    if (section != null) Choices(stringResource(R.string.geo_section_show), SectionView.entries.map { v -> Triple(stringResource(v.label), view == v) { view = v } })
                }
            }
            if (from == null || section == null) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    when {
                        !loaded -> CircularProgressIndicator()
                        from == null && failure == null -> {
                            Text(stringResource(R.string.geo_section_none))
                            Button(onClick = {
                                scope.launch {
                                    for (t in listOf(Templates.SECTION_LEG, Templates.SECTION_BED)) {
                                        val made = graph.invoke(Workspace.LAYER_CREATE, buildJsonObject { put("name", t.name(if (zh) "zh" else "en")); put("template", t.id); put("language", if (zh) "zh" else "en") })
                                        if (made !is Outcome.Done) {
                                            failure = texts.of(made)
                                            break
                                        }
                                    }
                                    reads++
                                }
                            }) { Text(stringResource(R.string.geo_section_make_layers)) }
                        }
                        from != null -> {
                            source()
                            if (problems.isEmpty()) Text(stringResource(R.string.geo_section_no_legs))
                            Problems(problems, from, onFeature)
                        }
                    }
                }
            } else {
                Shown(section, column, notInColumn, view, flat, onTop, columnScale, title, zh, source, {
                    Problems(problems, from, onFeature)
                }, onBed = { onFeature(from.beds, it) }, onLeg = { onFeature(from.legs, it) }) {
                    if (view == SectionView.SECTION) {
                        Choices(
                            stringResource(R.string.geo_section_way),
                            listOf(Triple(stringResource(R.string.geo_section_straight), !flat) { unfolded = false }, Triple(stringResource(R.string.geo_section_unfolded), flat) { unfolded = true }),
                        )
                        Scales(stringResource(R.string.geo_section_scale_saved), SectionFigure.SCALES, scale, SectionFigure.scaleFor(section, flat)) { scale = it }
                    } else if (view == SectionView.COLUMN) {
                        Choices(
                            stringResource(R.string.geo_section_top),
                            listOf(Triple(stringResource(R.string.geo_section_last_top), onTop) { lastOnTop = true }, Triple(stringResource(R.string.geo_section_first_top), !onTop) { lastOnTop = false }),
                        )
                        if (column.isNotEmpty()) Scales(stringResource(R.string.geo_section_scale), ColumnFigure.SCALES, columnScale, ColumnFigure.scaleFor(column)) { columnScale = it }
                    }
                }
            }
        }
    }

    if (adding != null && from != null) {
        SectionRowDialog(graph, adding == LEG, from, chosen, onDismiss = { adding = null }) {
            adding = null
            number = it
            reads++
        }
    }
    if (saving) {
        ModalBottomSheet(onDismissRequest = { saving = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SheetItem(Icons.Rounded.TableChart, stringResource(R.string.geo_section_xlsx)) { saving = false; write("xlsx") }
                SheetItem(Icons.Rounded.Description, stringResource(R.string.geo_section_docx)) { saving = false; write("docx") }
                SheetItem(Icons.Rounded.PictureAsPdf, stringResource(R.string.geo_section_pdf)) { saving = false; write("pdf") }
                if (view == SectionView.SECTION || (view == SectionView.COLUMN && column.isNotEmpty())) {
                    val what = stringResource(view.label)
                    for (format in FigureFormat.entries) {
                        // Of a column over several pages a picture has the first alone: a PDF has them all.
                        if (format != FigureFormat.PDF && view == SectionView.COLUMN && ColumnFigure.scaleFor(column).let { least -> (columnScale ?: least) < least }) continue
                        SheetItem(format.icon, stringResource(R.string.geo_section_only, what, format.extension.uppercase())) { saving = false; picture(format) }
                    }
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

private const val LEG = "leg"
private const val BED = "bed"

@Composable
internal fun Scales(name: String, scales: List<Int>, chosen: Int?, automatic: Int, onPick: (Int?) -> Unit) {
    val auto = stringResource(R.string.geo_section_scale_auto, automatic)
    PickList(name, scales.map { "1:$it" }, chosen?.let { "1:$it" }.orEmpty(), required = false, empty = "", none = auto) { onPick(it.removePrefix("1:").toIntOrNull()) }
}

/** What is wrong, each with a way to its row; what is in the way of everything comes first, in red. */
@Composable
private fun Problems(problems: List<SectionProblem>, from: SectionLayers, onFeature: (String, Long) -> Unit) {
    if (problems.isEmpty()) return
    Column {
        for (p in problems.sortedByDescending { it.spoils }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(problemText(p), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = if (p.spoils) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                p.id?.let { id -> TextButton(onClick = { onFeature(if (p.kind.name.startsWith("LEG")) from.legs else from.beds, id) }) { Text(stringResource(R.string.geo_section_fix)) } }
            }
        }
    }
}

// The section, its column or its tables, with what was said of it and what can be chosen.
@Composable
private fun Shown(
    section: MeasuredSection, column: List<ColumnBed>, notInColumn: Int, view: SectionView, flat: Boolean, onTop: Boolean, columnScale: Int?, title: String, zh: Boolean,
    source: @Composable () -> Unit, problems: @Composable () -> Unit, onBed: (Long) -> Unit, onLeg: (Long) -> Unit, options: @Composable () -> Unit,
) {
    val report = remember(section, title, zh) { SectionReport(section, title, zh) }
    if (view == SectionView.TABLES) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            source()
            problems()
            Text(stringResource(R.string.geo_section_legs), style = MaterialTheme.typography.titleMedium)
            section.legs.forEachIndexed { i, l ->
                val end = section.stations[i + 1]
                RowLine(
                    l.name, stringResource(R.string.geo_section_leg_row, Sections.metres(l.azimuth), Sections.metres(l.slope), Sections.metres(l.length)),
                    stringResource(R.string.geo_section_leg_comes, Sections.metres(end.along - section.stations[i].along), Sections.metres(end.up - section.stations[i].up)),
                ) { onLeg(l.id) }
            }
            Text(stringResource(R.string.geo_section_beds), style = MaterialTheme.typography.titleMedium)
            var sum = 0.0
            for (l in section.layers) {
                val t = section.forward(l)
                sum += t ?: 0.0
                RowLine(
                    l.bed.name, listOfNotNull(l.bed.unit, l.bed.rock).joinToString("  "),
                    if (t == null) stringResource(R.string.geo_section_bed_no_thickness, Sections.metres(l.length)) else stringResource(R.string.geo_section_bed_comes, Sections.metres(l.length), Sections.metres(t), Sections.metres(sum)),
                ) { onBed(l.bed.id) }
            }
            if (section.layers.isEmpty()) Text(stringResource(R.string.geo_section_no_beds))
            for (note in report.notes()) Text(note, style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    var page by rememberSaveable(view, columnScale, onTop) { mutableIntStateOf(0) }
    var picked by remember(section, view) { mutableStateOf<Int?>(null) }
    var pages by remember { mutableStateOf<List<Figure>>(emptyList()) }
    LaunchedEffect(section, view, flat, column, columnScale, zh) {
        pages = withContext(Dispatchers.Default) {
            if (view == SectionView.SECTION) {
                val size = SectionFigure.Size.SCREEN
                listOf(SectionFigure.of(section, SectionFigure.scaleFor(section, flat, size), flat, SectionTexts.section(zh), textWidth(), size))
            } else if (column.isEmpty()) {
                emptyList()
            } else {
                val size = ColumnFigure.Size.SCREEN
                ColumnFigure.of(column, columnScale ?: ColumnFigure.scaleFor(column, size), "", SectionTexts.column(zh), textWidth(), size, rising = true)
            }
        }
        page = page.coerceIn(0, maxOf(0, pages.size - 1))
    }
    val figure = pages.getOrNull(page)
    val beds = if (view == SectionView.SECTION) section.layers.map { it.bed.id } else column.map { it.id }
    ChartLayout(
        source,
        ratio = figure?.let { it.width / it.height } ?: 1.0,
        figure = { modifier ->
            figure?.let { FigureView(it, report.notes().joinToString("\n").ifEmpty { title }, emptySet(), {}, modifier, patch = picked, onPatch = { picked = it }) }
            if (pages.size > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { page-- }, enabled = page > 0) { Text(stringResource(R.string.geo_page_before)) }
                Text("${page + 1} / ${pages.size}")
                TextButton(onClick = { page++ }, enabled = page < pages.size - 1) { Text(stringResource(R.string.geo_page_after)) }
            }
        },
        results = {
            picked?.let { beds.getOrNull(it) }?.let { id ->
                val l = section.layers.first { it.bed.id == id }
                val t = section.forward(l)
                val said = listOfNotNull(l.bed.rock, t?.let { stringResource(R.string.geo_section_bed_thick, Sections.metres(it)) }).joinToString("  ")
                TappedCard(listOf(Tapped(id, stringResource(R.string.geo_section_bed_called, l.bed.name), said)), onBed)
            }
            problems()
            when {
                section.layers.isEmpty() -> Text(stringResource(R.string.geo_section_no_beds))
                view == SectionView.COLUMN && column.isEmpty() -> Text(stringResource(R.string.geo_section_no_column))
                view == SectionView.COLUMN && notInColumn > 0 -> Text(pluralStringResource(R.plurals.geo_section_not_in_column, notInColumn, notInColumn))
            }
            if (view == SectionView.SECTION) for (note in report.notes()) Text(note, style = MaterialTheme.typography.bodySmall)
        },
        options = { options() },
    )
}

@Composable
private fun RowLine(name: String, first: String, second: String, onTap: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onTap).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(name.ifEmpty { "?" }, style = MaterialTheme.typography.titleSmall)
        Column(Modifier.weight(1f)) {
            if (first.isNotEmpty()) Text(first, style = MaterialTheme.typography.bodyMedium)
            Text(second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
