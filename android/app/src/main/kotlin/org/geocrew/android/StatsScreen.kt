package org.geocrew.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.sync.StatCell
import org.geocrew.core.sync.StatDays
import org.geocrew.core.sync.StatSum
import org.geocrew.core.sync.statColumns
import org.geocrew.core.sync.summed
import org.geocrew.storage.ChatActions
import org.geocrew.storage.StatsActions

/** The days counted: the last [days] with today, all of them (0), or the user's own (null). */
private enum class StatRange(val label: Int, val days: Long?) {
    TODAY(R.string.stats_today, 1),
    WEEK(R.string.stats_week, 7),
    MONTH(R.string.stats_month, 30),
    ALL(R.string.stats_all, 0),
    OWN(R.string.stats_own, null),
}

// The answer of team.stats, its cells as the sums take them.
private class Counted(val o: JsonObject) {
    val cells: List<StatCell> = o.objects("cells").map { c ->
        StatCell(
            LocalDate.parse(c.text("day")), c.text("member").orEmpty(), c.text("layer").orEmpty(), c.text("rows")?.toLongOrNull() ?: 0, c.text("metres")?.toDoubleOrNull(),
            (c["value"] as? JsonPrimitive)?.takeIf { it !is JsonNull }, c.text("other") == "true",
        )
    }
    val names: Map<String, String> = o.objects("cells").mapNotNull { c -> c.text("name")?.let { c.text("member").orEmpty() to it } }.toMap()

    /** Counted by the server, but not among the members this phone knows, which it could not ask for: they may be new. */
    val unnamed: Set<String> = o.objects("cells").filter { it.text("unnamed") == "true" }.mapNotNull { it.text("member") }.toSet()
    val layers: Map<String, String> = o.objects("cells").mapNotNull { c -> c.text("layer_name")?.let { c.text("layer").orEmpty() to it } }.toMap()
    val tracks: Set<String> = o.objects("cells").filter { it.text("track") == "true" }.mapNotNull { it.text("layer") }.toSet()
    val unmeasured = o.text("unmeasured")?.toIntOrNull() ?: 0
    val fields: List<String> = (o["fields"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
}

/**
 * What the team collected (protocol v1 16), as the server counts it for what
 * this member sees: each person's, day by day, by layer, and of one layer by
 * the values of a field; and how far the recorded tracks go. All of it is
 * added up from one answer, so the numbers agree.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(graph: AppGraph, project: String, onBack: () -> Unit) {
    var range by rememberSaveable { mutableStateOf(StatRange.WEEK) }
    var first by rememberSaveable { mutableStateOf<String?>(null) }
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    // One layer opened, and the field it is divided by: null until the layer says what it is coloured by, "" for none.
    var layer by rememberSaveable { mutableStateOf<String?>(null) }
    var field by rememberSaveable { mutableStateOf<String?>(null) }
    var asks by remember { mutableIntStateOf(0) }
    var got by remember { mutableStateOf<Counted?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val offline = stringResource(R.string.stats_offline)
    val old = stringResource(R.string.stats_old_server)
    val sync = syncTexts()
    val today = LocalDate.now()
    val from = if (range == StatRange.OWN) first?.let(LocalDate::parse) else range.days?.takeIf { it > 0 }?.let { today.minusDays(it - 1) }
    val to = if (range == StatRange.OWN) last?.let(LocalDate::parse) else today.takeIf { range != StatRange.ALL }
    val wrong = from != null && to != null && from > to

    // A layer coloured by nothing goes from null to "", which asks the same.
    LaunchedEffect(project, from, to, layer, field.orEmpty(), asks) {
        if (wrong) return@LaunchedEffect
        busy = true
        graph.open(project)
        val done = graph.invoke(
            StatsActions.READ,
            buildJsonObject {
                from?.let { put("from", it.toString()) }
                to?.let { put("to", it.toString()) }
                layer?.let { put("layer", it) }
                field?.takeIf { it.isNotEmpty() }?.let { put("field", it) }
            },
        )
        busy = false
        if (done is Outcome.Done) {
            val counted = Counted(done.output as JsonObject)
            failure = null
            got = counted
            // What it is coloured by is what its kinds are most likely told apart by: it shows, and can be changed.
            if (layer != null && field == null) field = counted.o.text("coloured_by")?.takeIf { it in counted.fields }.orEmpty()
        } else if (!overtaken(done)) {
            // Numbers of other days are not left standing under the new ones' name.
            got = null
            failure = when ((done as? Outcome.Failed)?.code) {
                ChatActions.OFFLINE -> offline
                StatsActions.OLD_SERVER -> old
                else -> sync.of(done)
            }
        }
    }
    fun close() {
        layer = null
        field = null
        got = null
    }
    BackHandler(enabled = layer != null, onBack = ::close)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(layer ?: stringResource(R.string.stats_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = { if (layer != null) close() else onBack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    if (busy) CircularProgressIndicator(Modifier.padding(end = 16.dp).size(24.dp), strokeWidth = 3.dp)
                    else IconButton(onClick = { asks++ }) { Icon(Icons.Rounded.Refresh, stringResource(R.string.stats_again)) }
                    HelpButton(Help.STATS)
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "range") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (r in StatRange.entries) FilterChip(selected = r == range, onClick = { range = r }, label = { Text(stringResource(r.label)) })
                }
                if (range == StatRange.OWN) OwnDays(first, last, onFirst = { first = it }, onLast = { last = it })
                if (wrong) Text(stringResource(R.string.stats_wrong_days), color = MaterialTheme.colorScheme.error)
            }
            failure?.let { item(key = "failure") { Text(it, color = MaterialTheme.colorScheme.error) } }
            val shown = got.takeUnless { wrong } ?: return@LazyColumn
            if (layer != null && shown.fields.isNotEmpty()) item(key = "fields") { Fields(shown.fields, field.orEmpty()) { field = it } }
            if (shown.cells.isEmpty()) {
                item(key = "none") { Text(stringResource(R.string.stats_none), modifier = Modifier.padding(vertical = 32.dp)) }
                return@LazyColumn
            }
            item(key = "total") { Total(shown) }
            if (shown.unmeasured > 0) item(key = "unmeasured") { Text(pluralStringResource(R.plurals.stats_unmeasured, shown.unmeasured, shown.unmeasured), color = MaterialTheme.colorScheme.error) }
            if (layer != null && !field.isNullOrEmpty()) values(shown)
            people(shown)
            item(key = "days") { DaysTable(shown, from, to) }
            if (layer == null) layers(shown) {
                layer = it
                got = null
            }
        }
    }
}

@Composable
private fun OwnDays(first: String?, last: String?, onFirst: (String?) -> Unit, onLast: (String?) -> Unit) {
    var picking by remember { mutableStateOf<Boolean?>(null) }
    val none = stringResource(R.string.stats_any_day)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { picking = true }) { Text(stringResource(R.string.stats_from, first?.let { dayText(LocalDate.parse(it)) } ?: none)) }
        OutlinedButton(onClick = { picking = false }) { Text(stringResource(R.string.stats_to, last?.let { dayText(LocalDate.parse(it)) } ?: none)) }
    }
    picking?.let { start ->
        DateDialog((if (start) first else last)?.let(LocalDate::parse), onDismiss = { picking = null }) {
            picking = null
            if (start) onFirst(it.toString()) else onLast(it.toString())
        }
    }
}

@Composable
private fun Fields(fields: List<String>, chosen: String, onPick: (String) -> Unit) {
    Column {
        Title(stringResource(R.string.stats_by_field))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (f in fields) FilterChip(selected = f == chosen, onClick = { onPick(if (f == chosen) "" else f) }, label = { Text(f) })
        }
    }
}

@Composable
private fun Title(text: String) = Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))

@Composable
private fun dayText(day: LocalDate): String = day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(LocalConfiguration.current.locales[0]))

@Composable
private fun rowsText(rows: Long): String = pluralStringResource(R.plurals.stats_rows, rows.toInt(), rows)

@Composable
private fun Total(shown: Counted) {
    val all = shown.cells.fold(StatSum()) { s, c -> s + c }
    val people = shown.cells.map { it.member }.distinct().size
    val walked = shown.cells.filter { it.layer in shown.tracks }.mapNotNull { it.metres }.takeIf { it.isNotEmpty() }?.sum()
    val says = listOfNotNull(rowsText(all.rows), pluralStringResource(R.plurals.stats_people, people, people), walked?.let { stringResource(R.string.stats_tracks, distanceText(it)) })
    Text(says.joinToString(" · "), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
}

// One thing counted: its name, how many, and how that stands to the most ([share]).
@Composable
private fun Counting(name: String, says: String, share: Float, onClick: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        LinearProgressIndicator(progress = { share }, modifier = Modifier.fillMaxWidth(), drawStopIndicator = {})
        Text(says, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun personText(shown: Counted, member: String): String =
    shown.names[member] ?: stringResource(if (member in shown.unnamed) R.string.stats_unnamed else R.string.task_someone_left)

private fun LazyListScope.people(shown: Counted) {
    val sums = shown.cells.summed(name = { shown.names[it].orEmpty() }) { it.member }
    val walked = shown.cells.filter { it.layer in shown.tracks }.summed { it.member }.toMap()
    val most = sums.maxOf { it.second.rows }
    item(key = "people") { Title(stringResource(R.string.stats_by_person)) }
    items(sums, key = { "person/" + it.first }) { (member, sum) ->
        val track = walked[member]?.metres?.let { stringResource(R.string.stats_tracks, distanceText(it)) }
        Counting(personText(shown, member), listOfNotNull(rowsText(sum.rows), track).joinToString(" · "), sum.rows / most.toFloat())
    }
}

private fun LazyListScope.layers(shown: Counted, onOpen: (String) -> Unit) {
    val sums = shown.cells.summed(name = { shown.layers[it].orEmpty() }) { it.layer }
    val most = sums.maxOf { it.second.rows }
    item(key = "layers") { Title(stringResource(R.string.stats_by_layer)) }
    items(sums, key = { "layer/" + it.first }) { (id, sum) ->
        val name = shown.layers[id]
        // One this phone has not synced yet cannot be opened: its fields are not here.
        Counting(name ?: stringResource(R.string.stats_layer_new), listOfNotNull(rowsText(sum.rows), sum.metres?.let(::distanceText)).joinToString(" · "), sum.rows / most.toFloat(), name?.let { { onOpen(it) } })
    }
}

private fun LazyListScope.values(shown: Counted) {
    val sums = shown.cells.summed(name = { it.first?.content.orEmpty() }) { it.value to it.other }
    val most = sums.maxOf { it.second.rows }
    item(key = "values") { Title(stringResource(R.string.stats_by_value)) }
    items(sums, key = { (v, _) -> "value/" + v.second + "/" + v.first?.isString + "/" + v.first?.content }) { (v, sum) ->
        val (value, other) = v
        val name = when {
            other -> stringResource(R.string.stats_other)
            value == null -> stringResource(R.string.stats_empty)
            !value.isString && value.booleanOrNull != null -> stringResource(if (value.booleanOrNull == true) R.string.yes else R.string.no)
            else -> value.content
        }
        Counting(name, listOfNotNull(rowsText(sum.rows), sum.metres?.let(::distanceText)).joinToString(" · "), sum.rows / most.toFloat())
    }
}

// Who collected how many on each day, the newest day first; the names stay while the days scroll.
@Composable
private fun DaysTable(shown: Counted, from: LocalDate?, to: LocalDate?) {
    val columns = remember(shown, from, to) { statColumns(from ?: shown.cells.minOf { it.day }, to ?: shown.cells.maxOf { it.day }) }
    val members = remember(shown) { shown.cells.summed(name = { shown.names[it].orEmpty() }) { it.member }.map { it.first } }
    val sums = remember(shown, columns) { shown.cells.groupBy { it.member }.mapValues { (_, cells) -> columns.map { days -> cells.filter { it.day in days }.sumOf { it.rows } } } }
    val locale = LocalConfiguration.current.locales[0]
    val short = DateTimeFormatter.ofPattern("M/d", locale)
    // Columns of a month each say which, year and all: a project may go on past New Year.
    val monthly = columns.any { it.from.dayOfMonth == 1 && it.to.dayOfMonth == it.to.lengthOfMonth() }
    val month = DateTimeFormatter.ofPattern("yyyy-MM", locale)
    fun head(d: StatDays) = if (monthly) month.format(d.from) else if (d.from == d.to) short.format(d.from) else "${short.format(d.from)}–${short.format(d.to)}"
    val cell = Modifier.heightIn(min = 36.dp).padding(horizontal = 8.dp, vertical = 8.dp)
    Column {
        Title(stringResource(R.string.stats_by_day))
        Row {
            Column(Modifier.width(112.dp)) {
                Text("", cell)
                for (m in members) Text(personText(shown, m), cell.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                columns.forEachIndexed { i, days ->
                    Column(horizontalAlignment = Alignment.End) {
                        Text(head(days), cell, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        for (m in members) {
                            val n = sums.getValue(m)[i]
                            Text(if (n == 0L) "–" else n.toString(), cell, maxLines = 1, textAlign = TextAlign.End, color = if (n == 0L) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
