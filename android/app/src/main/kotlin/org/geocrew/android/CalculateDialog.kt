package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.Fitting
import org.geocrew.core.project.Functions
import org.geocrew.core.project.LongWork
import org.geocrew.storage.AnalysisActions
import org.geocrew.storage.CalculateActions
import org.geocrew.storage.SyncActions
import org.geocrew.storage.Workspace

/** Which features a calculation is for. */
internal enum class CalculateOf { ALL, FILTERED, PICKED }

/**
 * What a [CalculateDialog] holds of layer [layer]: the field to set, for which
 * features, and the expression, none of them chosen for the user where there
 * is a choice. [filtered] says whether a filter hides some, [picked] which were
 * picked. What was looked at counts only while nothing of it has changed since.
 */
internal class CalculateForm(private val layer: String, val filtered: Boolean, val picked: List<Long>) {
    /** The choices there are; with one, nothing is asked. */
    val choices: List<CalculateOf> = CalculateOf.entries.filter { it == CalculateOf.ALL || it == CalculateOf.FILTERED && filtered || it == CalculateOf.PICKED && picked.isNotEmpty() }
    var of by mutableStateOf(if (picked.isNotEmpty()) CalculateOf.PICKED else CalculateOf.ALL.takeIf { choices.size == 1 })
    var field by mutableStateOf("")
    var expression by mutableStateOf("")
    private var looked by mutableStateOf<Pair<JsonObject, CalculateLook>?>(null)

    /** The parameters both actions take; null while something is still to be chosen or written. */
    val asked: JsonObject?
        get() {
            val which = of ?: return null
            // By its whole name: in a getter, field alone is another thing.
            val name = this.field
            if (name.isEmpty() || expression.isBlank()) return null
            return buildJsonObject {
                put("layer", layer)
                put("field", name)
                put("expression", expression.trim())
                if (which == CalculateOf.FILTERED) put("of", CalculateActions.FILTERED)
                if (which == CalculateOf.PICKED) putJsonArray("fids") { picked.forEach { add(it) } }
            }
        }

    /** What came out for what is asked now; null when that was not looked at yet. */
    val look: CalculateLook? get() = looked?.takeIf { it.first == asked }?.second

    fun looked(at: JsonObject, output: JsonObject) {
        looked = at to CalculateLook.of(output)
    }
}

/** What a calculation comes to: of [asked] features [set] get a new value, the others do not, by reason ([left]); and the first few. */
internal data class CalculateLook(val asked: Int, val set: Int, val left: Map<String, Int>, val first: List<Row>) {
    data class Row(val name: String?, val fid: Long, val old: String, val value: String, val why: String?)

    /** How many of the features without a value would lose the one they have, were they emptied: not a teammate's. */
    val clearable: Int get() = left.filterKeys { it !in KEPT }.values.sum()

    companion object {
        /** Why a feature keeps what it has whatever is asked of those without a value. */
        val KEPT = setOf(Fitting.SAME, Fitting.NOT_YOURS)

        // A number as people write it, not as JSON does: 36500123.456.
        private fun shown(value: JsonElement?) = (value as? JsonPrimitive)?.takeUnless { it.isString || it.longOrNull != null }?.doubleOrNull?.let(Functions::written) ?: fieldText(value)

        fun of(output: JsonObject): CalculateLook {
            fun int(key: String) = (output[key] as? JsonPrimitive)?.intOrNull ?: 0
            return CalculateLook(
                int("asked"), int("set"), (output["left"] as? JsonObject).orEmpty().mapValues { (_, n) -> (n as? JsonPrimitive)?.intOrNull ?: 0 },
                (output["first"] as? JsonArray).orEmpty().mapNotNull { r ->
                    val o = r as? JsonObject ?: return@mapNotNull null
                    Row((o["name"] as? JsonPrimitive)?.contentOrNull, (o["fid"] as? JsonPrimitive)?.longOrNull ?: 0, shown(o["old"]), shown(o["value"]), (o["why"] as? JsonPrimitive)?.contentOrNull)
                },
            )
        }
    }
}

/** Why a feature gets no value, by its code. */
internal val CALCULATE_WHY: Map<String, Int> = mapOf(
    Fitting.SAME to R.string.calculate_same,
    Fitting.NOT_YOURS to R.string.calculate_not_yours,
    Fitting.EMPTY to R.string.calculate_empty,
    Fitting.NOT_NUMBER to R.string.calculate_not_number,
    Fitting.NOT_WHOLE to R.string.calculate_not_whole,
    Fitting.OUT_OF_RANGE to R.string.calculate_out_of_range,
    Fitting.NOT_OPTION to R.string.calculate_not_option,
    Fitting.NOT_DATE to R.string.calculate_not_date,
    Fitting.NOT_YES_NO to R.string.calculate_not_yes_no,
)

// The types of a field made here: an attitude is two fields, which one expression does not make.
private val CALCULATED_TYPES = listOf("real", "integer", "string", "date", "datetime", "boolean")

/**
 * The field calculator (ADR 0007): sets a field of [layer], one of [fields]
 * or a new one, to what an expression comes to, for all its features, those
 * its filter shows ([filtered]) or those [picked]. The first few and those it
 * cannot be worked out for are looked at before anything changes; the change
 * is an edit, undone in one step and kept once saved. [onChanged] is told
 * when the layer has changed under the page that opened it.
 */
@Composable
fun CalculateDialog(graph: AppGraph, layer: String, fields: List<FormField>, filtered: Boolean, picked: List<Long> = emptyList(), onChanged: () -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val form = remember { CalculateForm(layer, filtered, picked) }
    var added by remember { mutableStateOf<List<FormField>>(emptyList()) }
    val all = fields.filter { settable(it.type) } + added.filter { a -> fields.none { it.name == a.name } }
    // The result is a page of its own: put into the form, it would be scrolled out of sight of whoever just wrote the expression.
    var reading by remember { mutableStateOf(false) }
    var clear by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf<LongWork?>(null) }
    var stopping by remember { mutableStateOf(false) }
    // What is wrong, and with which question; an answer to another one says nothing any more.
    var problem by remember { mutableStateOf<Pair<JsonObject?, String>?>(null) }
    var done by remember { mutableStateOf<CalculateLook?>(null) }
    var newField by remember { mutableStateOf(false) }
    var saveFirst by remember { mutableStateOf<Triple<String, String, FieldLimits>?>(null) }
    // A range set on a team's shared layer stays on this phone.
    var linked by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { linked = ((graph.invoke(SyncActions.STATUS) as? Outcome.Done)?.output as? JsonObject)?.get("linked") == JsonPrimitive(true) }
    val words = FunctionNames.FAILURES.mapValues { (_, id) -> stringResource(id) } + ToolNames.FAILURES.mapValues { (_, id) -> stringResource(id) }.filterKeys { it !in FunctionNames.FAILURES } +
        (AnalysisActions.BAD_CONDITION to stringResource(R.string.calculate_bad))
    val failures = failures()
    fun why(outcome: Outcome) = (outcome as? Outcome.Failed)?.code?.let(words::get) ?: failures.of(outcome)

    // Runs [ask] as work that can be stopped; null when it was.
    fun work(ask: suspend () -> Unit) {
        val work = LongWork()
        running = work
        stopping = false
        problem = null
        scope.launch {
            try {
                withContext(LongWork.current.asContextElement(work)) { ask() }
            } catch (_: LongWork.Stopped) {
                // Back at the form, as it was.
            } finally {
                running = null
            }
        }
    }

    fun look(asked: JsonObject) = work {
        val outcome = graph.invoke(CalculateActions.PREVIEW, asked)
        if (outcome is Outcome.Done) form.looked(asked, outcome.output as JsonObject) else problem = asked to why(outcome)
        reading = outcome is Outcome.Done
    }

    fun calculate(asked: JsonObject) = work {
        // The layer starts being edited first, as for a value changed in the table; it may be already.
        val started = graph.invoke(Editing.START, buildJsonObject { put("layer", layer) })
        val outcome = if (started is Outcome.Done || (started as? Outcome.Failed)?.code == "editing") {
            graph.invoke(CalculateActions.CALCULATE, if (clear) JsonObject(asked + ("clear" to JsonPrimitive(true))) else asked)
        } else {
            started
        }
        onChanged()
        reading = false
        if (outcome is Outcome.Done) done = CalculateLook.of(outcome.output as JsonObject) else problem = asked to why(outcome)
    }

    fun addField(name: String, type: String, limits: FieldLimits) {
        scope.launch {
            val made = graph.invoke(Workspace.FIELD_ADD, buildJsonObject { put("layer", layer); put("name", name); put("type", type) })
            if ((made as? Outcome.Failed)?.code == "unsaved") {
                saveFirst = Triple(name, type, limits)
                return@launch
            }
            if (made !is Outcome.Done) {
                problem = form.asked to why(made)
                return@launch
            }
            added = added + FormField(name, type)
            form.field = name
            if (limits.min != null || limits.max != null) {
                val set = graph.invoke(Workspace.FIELD_RANGE, buildJsonObject { put("layer", layer); put("field", name); limits.min?.let { put("min", it) }; limits.max?.let { put("max", it) } })
                if (set !is Outcome.Done) problem = form.asked to why(set)
            }
            if (limits.options.isNotEmpty()) {
                val set = graph.invoke(Workspace.FIELD_OPTIONS, buildJsonObject { put("layer", layer); put("field", name); putJsonArray("options") { limits.options.forEach { add(it) } } })
                if (set !is Outcome.Done) problem = form.asked to why(set)
            }
            onChanged()
        }
    }

    val asked = form.asked
    val look = form.look?.takeIf { reading }
    val now = done
    AppDialog(
        // Back from the result goes to the form, not away with what was written.
        onDismissRequest = { if (running == null) { if (look != null) reading = false else onDismiss() } },
        twoPane = true,
        properties = DialogProperties(dismissOnBackPress = running == null, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.calculate_title, layer)) },
        text = {
            when {
                running != null -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Text(stringResource(if (stopping) R.string.tool_stopping else R.string.tool_running))
                }
                now != null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pluralStringResource(R.plurals.calculate_done, now.set, now.set))
                    LeftOut(now, cleared = clear)
                    Text(stringResource(R.string.calculate_unsaved))
                }
                look != null -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Look(look, type = all.firstOrNull { it.name == form.field }?.type.orEmpty())
                    if (look.clearable > 0) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.calculate_clear), Modifier.weight(1f))
                            Switch(checked = clear, onCheckedChange = { clear = it })
                        }
                    }
                }
                else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column {
                        PickList(stringResource(R.string.calculate_field), all.map { it.name }, form.field, required = true, empty = stringResource(R.string.calculate_no_field)) { form.field = it }
                        TextButton(onClick = { newField = true }) { Text(stringResource(R.string.calculate_new_field)) }
                    }
                    if (form.choices.size > 1) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.calculate_of), style = MaterialTheme.typography.labelLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (c in form.choices) FilterChip(
                                    selected = form.of == c,
                                    onClick = { form.of = c },
                                    label = {
                                        Text(
                                            when (c) {
                                                CalculateOf.ALL -> stringResource(R.string.calculate_all)
                                                CalculateOf.FILTERED -> stringResource(R.string.calculate_filtered)
                                                CalculateOf.PICKED -> pluralStringResource(R.plurals.calculate_picked, picked.size, picked.size)
                                            },
                                        )
                                    },
                                )
                            }
                        }
                    }
                    ExpressionField(form.expression, { form.expression = it }, stringResource(R.string.calculate_expression), fields.map { it.name } + added.map { it.name }.filter { a -> fields.none { it.name == a } }, problem = problem?.takeIf { it.first == asked }?.second)
                }
            }
        },
        confirmButton = {
            when {
                running != null -> {}
                now != null -> TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
                // Nothing is changed that was not looked at.
                look == null -> TextButton(enabled = asked != null, onClick = { asked?.let(::look) }) { Text(stringResource(R.string.calculate_look)) }
                else -> {
                    val changes = look.set + if (clear) look.clearable else 0
                    TextButton(enabled = changes > 0, onClick = { asked?.let(::calculate) }) { Text(pluralStringResource(R.plurals.calculate_set, changes, changes)) }
                }
            }
        },
        dismissButton = if (now != null) null else ({
            val work = running
            if (work == null && look != null) {
                TextButton(onClick = { reading = false }) { Text(stringResource(R.string.calculate_back)) }
            } else {
                TextButton(enabled = !stopping || work == null, onClick = { if (work == null) onDismiss() else stopping = work.stop() }) { Text(stringResource(R.string.cancel)) }
            }
        }),
    )
    if (newField) {
        AddFieldDialog(existing = all.map { it.name } + fields.map { it.name }, onDismiss = { newField = false }, rangeOnlyHere = linked, types = CALCULATED_TYPES) { name, type, limits ->
            newField = false
            addField(name, type, limits)
        }
    }
    saveFirst?.let { (name, type, limits) ->
        AppDialog(
            onDismissRequest = { saveFirst = null },
            title = { Text(stringResource(R.string.save_first_title)) },
            text = { Text(stringResource(R.string.save_first_body)) },
            confirmButton = {
                TextButton(onClick = {
                    saveFirst = null
                    scope.launch {
                        val saved = graph.invoke(Editing.SAVE_ALL)
                        if (saved is Outcome.Done) addField(name, type, limits) else problem = form.asked to why(saved)
                    }
                }) { Text(stringResource(R.string.save_and_add)) }
            },
            dismissButton = { TextButton(onClick = { saveFirst = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

// The first few features: what each has and what it gets, or why it gets nothing; then how many of the rest do not.
@Composable
internal fun Look(look: CalculateLook, type: String, some: String? = null) {
    if (look.asked == 0) {
        Text(stringResource(R.string.no_features))
        return
    }
    val empty = stringResource(R.string.calculate_blank)
    val yes = stringResource(R.string.yes)
    val no = stringResource(R.string.no)
    fun shown(text: String) = if (type == "boolean") when (text) {
        "true", "1" -> yes
        "false", "0" -> no
        else -> text.ifEmpty { empty }
    } else text.ifEmpty { empty }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            some ?: if (look.asked > look.first.size) stringResource(R.string.calculate_first, look.first.size) else pluralStringResource(R.plurals.calculate_looked, look.asked, look.asked),
            style = MaterialTheme.typography.labelLarge,
        )
        for (row in look.first) {
            Column(Modifier.fillMaxWidth()) {
                Text(row.name ?: "fid ${row.fid}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (row.why == Fitting.SAME) {
                    Text(stringResource(R.string.calculate_refused, shown(row.value), stringResource(R.string.calculate_same)))
                } else if (row.why == null) {
                    Text(stringResource(R.string.calculate_change, shown(row.old), shown(row.value)))
                } else {
                    val reason = stringResource(CALCULATE_WHY[row.why] ?: R.string.calculate_empty)
                    Text(if (row.value.isEmpty()) reason else stringResource(R.string.calculate_refused, row.value, reason), color = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (look.asked > look.first.size) Text(pluralStringResource(R.plurals.calculate_sum, look.asked, look.asked, look.set))
        LeftOut(look, cleared = false)
    }
}

// How many features get no value, a line for each reason.
@Composable
internal fun LeftOut(look: CalculateLook, cleared: Boolean) {
    for ((why, count) in look.left) {
        val reason = stringResource(CALCULATE_WHY[why] ?: R.string.calculate_empty)
        Text(pluralStringResource(if (cleared && why !in CalculateLook.KEPT) R.plurals.calculate_cleared else R.plurals.calculate_left, count, count, reason), style = MaterialTheme.typography.bodyMedium)
    }
}
