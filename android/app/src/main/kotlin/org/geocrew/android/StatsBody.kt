package org.geocrew.android

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.geocrew.core.geology.Distribution
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.Highs
import org.geocrew.core.geology.Histogram
import org.geocrew.core.geology.Sample
import org.geocrew.core.geology.Samples
import org.geocrew.core.geology.StatWords
import org.geocrew.core.geology.StatisticsFigures
import org.geocrew.core.geology.Summary
import org.geocrew.core.geology.TextWidth

/** The figures of a layer's numbers. */
internal enum class StatsKind(val label: Int) {
    HISTOGRAM(R.string.geo_histogram), CUMULATIVE(R.string.geo_cumulative), BOXES(R.string.geo_boxes), SCATTER(R.string.geo_scatter)
}

/** What was worked out of a layer's numbers for one figure. */
private class StatsDrawn(val kind: StatsKind, val samples: Samples, val x: Summary, val y: Summary?, val log: Boolean, val classWidth: Double, val figure: Figure) {
    /** Those above the mean and two standard deviations, of either field of a scatter plot. */
    val high: Set<Long> = Highs(x.high, y?.high).let { h -> samples.items.filter(h::has).map { it.id }.toSet() }
    val histogram: Histogram? = if (kind == StatsKind.HISTOGRAM) Histogram(samples.items, classWidth) else null
}

/** What goes under a figure of numbers, as patterns the numbers go into. */
internal class StatsTexts(
    private val counted: String, private val named: String, private val mean: String, private val geometric: String, private val sd: String, private val middle: String, private val range: String,
    private val high: String, private val alike: String, private val r: String, private val noR: String, private val logged: String,
) {
    private fun said(v: Double, log: Boolean) = Distribution.said(v, log)

    /** What the numbers of field [name] come to; with [log], their mean is the geometric one, and their spread is in powers of ten. */
    fun of(name: String, s: Summary, log: Boolean): String = named.format(
        name,
        listOfNotNull(
            (if (log) geometric else mean).format(said(s.mean, log)), middle.format(said(s.quantile(0.5), log)), range.format(said(s.min, log), said(s.max, log)),
            s.sd?.let { sd.format(Distribution.said(it, false)) + if (log) logged else "" },
        ).joinToString(counted),
    )

    fun high(s: Summary, log: Boolean): String = s.high?.let { high.format(said(it, log)) } ?: alike

    fun correlation(samples: List<Sample>, log: Boolean): String = Distribution.correlation(samples)?.let { r.format(String.format(Locale.ROOT, "%.3f", it)) + if (log) logged else "" } ?: noR
}

@Composable
internal fun statsTexts() = StatsTexts(
    counted = stringResource(R.string.geo_stat_and),
    named = stringResource(R.string.geo_stat_named),
    mean = stringResource(R.string.geo_stat_mean),
    geometric = stringResource(R.string.geo_stat_geometric),
    sd = stringResource(R.string.geo_stat_sd),
    middle = stringResource(R.string.geo_stat_middle),
    range = stringResource(R.string.geo_stat_range),
    high = stringResource(R.string.geo_stat_high),
    alike = stringResource(R.string.geo_stat_alike),
    r = stringResource(R.string.geo_stat_r),
    noR = stringResource(R.string.geo_stat_no_r),
    logged = stringResource(R.string.geo_stat_logged),
)

/** The figures of the numbers of [layer] (ADR 0027), those that stand out in a colour of their own; [onFeature] shows one on the map, [onMarked] several. */
@Composable
internal fun StatsBody(layer: ChartLayer, output: ChartOutput, source: @Composable () -> Unit, onFeature: (Long) -> Unit, onMarked: (Set<Long>) -> Unit) {
    var kind by rememberSaveable { mutableStateOf(StatsKind.HISTOGRAM) }
    var x by rememberSaveable(layer.name) { mutableStateOf("") }
    var y by rememberSaveable(layer.name) { mutableStateOf("") }
    var by by rememberSaveable(layer.name) { mutableStateOf("") }
    var log by rememberSaveable(layer.name) { mutableStateOf(false) }
    // How many times wider than reckoned the classes are.
    var coarser by rememberSaveable { mutableStateOf(1.0) }

    val texts = statsTexts()
    val words = StatWords(
        stringResource(R.string.geo_stat_count), stringResource(R.string.geo_stat_share), stringResource(if (log) R.string.geo_stat_geometric_line else R.string.geo_stat_mean_line),
        stringResource(R.string.geo_stat_high_line), stringResource(R.string.geo_rest),
    )
    val grouped = kind == StatsKind.BOXES || kind == StatsKind.SCATTER
    val ready = x.isNotEmpty() && (kind != StatsKind.SCATTER || (y.isNotEmpty() && y != x))
    val group = if (grouped) by else ""
    var samples by remember(layer) { mutableStateOf<Samples?>(null) }
    var drawn by remember(layer) { mutableStateOf<StatsDrawn?>(null) }
    var working by remember { mutableStateOf(false) }
    var picked by remember(layer) { mutableStateOf<List<Long>>(emptyList()) }
    var bar by remember(layer) { mutableStateOf<Int?>(null) }

    fun figure(s: Samples, summary: Summary, classWidth: Double, width: TextWidth, title: String, notes: List<String>): Figure = when (kind) {
        StatsKind.HISTOGRAM -> StatisticsFigures.histogram(s.items, classWidth, log, x, words, width, title, notes)
        StatsKind.CUMULATIVE -> StatisticsFigures.cumulative(s.items, log, x, words, width, title, notes)
        StatsKind.BOXES -> StatisticsFigures.boxes(s.items, log, x, words, width, title, notes)
        StatsKind.SCATTER -> StatisticsFigures.scatter(s.items, log, x, y, words, width, title, notes)
    }
    fun notes(d: StatsDrawn, count: String): List<String> = listOfNotNull(
        count, texts.of(x, d.x, d.log), texts.high(d.x, d.log), d.y?.let { texts.of(y, it, d.log) }, d.y?.let { texts.high(it, d.log) },
        d.y?.let { texts.correlation(d.samples.items, d.log) },
    )
    val countText = samples?.items?.size?.let { pluralStringResource(R.plurals.geo_stat_counted, it, it) }.orEmpty()

    LaunchedEffect(layer, kind, x, y.takeIf { kind == StatsKind.SCATTER }, group, log, coarser) {
        output.pages = null
        picked = emptyList()
        bar = null
        if (!ready) {
            samples = null
            drawn = null
            return@LaunchedEffect
        }
        working = true
        val made = withContext(Dispatchers.Default) {
            val s = Samples.of(layer.features, x, y.takeIf { kind == StatsKind.SCATTER }, group.ifEmpty { null }, log)
            if (s.items.isEmpty()) return@withContext s to null
            val sum = Summary(s.items.map { it.x })
            val classWidth = sum.classWidth(coarser)
            s to StatsDrawn(kind, s, sum, if (kind == StatsKind.SCATTER) Summary(s.items.map { it.y }) else null, log, classWidth, figure(s, sum, classWidth, textWidth(), "", emptyList()))
        }
        samples = made.first
        drawn = made.second
        working = false
    }
    // What is saved has the notes, which need the count's words.
    LaunchedEffect(drawn, countText) {
        output.pages = drawn?.let { d -> { listOf(figure(d.samples, d.x, d.classWidth, textWidth(), layer.name, notes(d, countText))) } }
    }

    val shown = drawn?.let { notes(it, countText) }.orEmpty()
    ChartLayout(
        source,
        ratio = drawn?.figure?.let { it.width / it.height } ?: 1.3,
        figure = { modifier ->
            if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
            drawn?.let { d -> FigureView(d.figure, shown.joinToString("\n"), picked.toSet(), { picked = it }, modifier, patch = bar, onPatch = { bar = it }) }
        },
        results = {
            val d = drawn
            if (d != null && picked.isNotEmpty()) {
                val at = remember(picked, d) {
                    val wanted = picked.toSet()
                    d.samples.items.filter { it.id in wanted }.map { s ->
                        Tapped(s.id, layer.nameOf(s.id), listOfNotNull("$x ${Distribution.said(s.x, d.log)}", d.y?.let { "$y ${Distribution.said(s.y, d.log)}" }, s.group).joinToString("  "))
                    }
                }
                TappedCard(at, onFeature)
            }
            d?.histogram?.let { h ->
                bar?.let { k ->
                    val inside = h.classes.getOrNull(k) ?: return@let
                    PatchCard(stringResource(R.string.geo_stat_class, Distribution.said(h.edge(k), d.log), Distribution.said(h.edge(k + 1), d.log)), inside.map { it.id }.toSet(), onMarked)
                }
            }
            when {
                x.isEmpty() -> Text(stringResource(R.string.geo_stat_pick), color = MaterialTheme.colorScheme.onSurfaceVariant)
                !ready -> Text(stringResource(if (y == x) R.string.geo_stat_same else R.string.geo_stat_pick_two), color = MaterialTheme.colorScheme.onSurfaceVariant)
                samples == null -> Unit
                d == null -> Text(stringResource(if (samples!!.notPositive > 0) R.string.geo_stat_nothing_log else R.string.geo_stat_nothing), color = MaterialTheme.colorScheme.error)
                else -> {
                    for (note in shown) Text(note, style = MaterialTheme.typography.bodyMedium)
                    if (d.high.isNotEmpty()) Button(onClick = { onMarked(d.high) }) { Text(pluralStringResource(R.plurals.geo_mark_high, d.high.size, d.high.size)) }
                }
            }
            samples?.let { s ->
                if (s.blank > 0) Text(pluralStringResource(R.plurals.geo_left_blank, s.blank, s.blank), style = MaterialTheme.typography.bodySmall)
                if (s.wrong > 0) Text(pluralStringResource(R.plurals.geo_stat_wrong, s.wrong, s.wrong), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (s.notPositive > 0) Text(pluralStringResource(R.plurals.geo_stat_not_positive, s.notPositive, s.notPositive), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        },
        options = {
            Choices(stringResource(R.string.geo_draw), StatsKind.entries.map { k -> Triple(stringResource(k.label), kind == k) { kind = k } })
            val noNumbers = stringResource(R.string.geo_no_numbers)
            PickList(stringResource(if (kind == StatsKind.SCATTER) R.string.geo_stat_across else R.string.geo_stat_field), layer.numbers, x, required = true, empty = noNumbers) { x = it }
            if (kind == StatsKind.SCATTER) PickList(stringResource(R.string.geo_stat_up), layer.numbers, y, required = true, empty = noNumbers) { y = it }
            if (grouped) {
                PickList(
                    stringResource(if (kind == StatsKind.BOXES) R.string.geo_stat_box_by else R.string.geo_colour_by), layer.fields.map { it.name }, by, required = false,
                    empty = stringResource(R.string.geo_no_fields), none = stringResource(R.string.geo_stat_together),
                ) { by = it }
            }
            Row(Modifier.fillMaxWidth().toggleable(log, role = Role.Switch) { log = it }, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.geo_stat_log), Modifier.weight(1f))
                Switch(log, onCheckedChange = null)
            }
            if (kind == StatsKind.HISTOGRAM) {
                Choices(
                    stringResource(R.string.geo_stat_classes),
                    listOf(R.string.geo_stat_wide to 2.0, R.string.geo_stat_plain to 1.0, R.string.geo_stat_narrow to 0.5).map { (label, times) -> Triple(stringResource(label), coarser == times) { coarser = times } },
                )
            }
        },
    )
}
