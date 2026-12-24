package org.geocrew.android

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.FormLayer
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.ToolForm
import org.geocrew.core.action.ToolForm.Problem
import org.geocrew.core.action.ToolResult
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.LongWork
import org.geocrew.storage.AnalysisActions

/**
 * An analysis tool's dialog, drawn from its action's parameters (ADR 0017)
 * and never written for the tool: layers and fields are picked from lists of
 * those [layers] that the tool takes, choices are options that wrap, numbers
 * have their unit beside them and yes-or-no is a switch. [label] names a
 * parameter, [option] one of a choice's options. While [run] runs, the dialog
 * says how far it is and can stop it, back to the form as it was filled in
 * ([LongWork], which [run] is given as its thread's), but not be closed;
 * afterwards it says what the new layer is
 * called and, when features were left out, how many and why, with what can be
 * done with it [next]. A [hint] is a line under a parameter, [below] stands under the
 * form and gets the parameters once it is filled in, and [made] names what was made. What is [given] was chosen before, and is not asked for
 * ([ToolForm]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolDialog(
    spec: ActionSpec,
    title: String,
    layers: List<FormLayer>,
    run: suspend (JsonObject) -> Outcome,
    onDismiss: () -> Unit,
    label: @Composable (String) -> String = { it },
    option: @Composable (slot: String, option: String) -> String = { _, o -> o },
    crsField: @Composable (label: String, srs: String, onPick: (String) -> Unit) -> Unit = { l, s, pick -> PlainCrsField(l, s, pick) },
    next: (ToolResult) -> List<ToolStep> = { emptyList() },
    hint: @Composable (String) -> String? = { null },
    below: @Composable (JsonObject?) -> Unit = {},
    @StringRes made: Int = R.string.tool_made,
    given: Map<String, JsonElement?> = emptyMap(),
) {
    val form = remember(spec, layers) { ToolForm(spec, layers, given) }
    // What the user filled in stays when the project's layers change under the dialog; null while the form is as it opened.
    var filled by remember(spec) { mutableStateOf<Map<String, String>?>(null) }
    val values = remember(form, filled) { filled?.let(form::keep) ?: form.start() }
    var running by remember { mutableStateOf<LongWork?>(null) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    // What asking the run to stop came to: it will, or it is too late; null when not asked.
    var stopping by remember { mutableStateOf<Boolean?>(null) }
    var result by remember { mutableStateOf<ToolResult?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val failures = failures()
    val failureWords = (ToolNames.FAILURES + RasterToolNames.FAILURES).mapValues { (code, id) ->
        if (code == AnalysisActions.TOO_WIDE) stringResource(id, values["layer"].orEmpty()) else stringResource(id)
    }
    val scope = rememberCoroutineScope()
    val params = form.params(values)
    val done = result
    AppDialog(
        onDismissRequest = { if (running == null) onDismiss() },
        twoPane = true,
        properties = DialogProperties(dismissOnBackPress = running == null, dismissOnClickOutside = false),
        title = { TitleWithHelp(title, Help.ANALYSIS) },
        text = {
            when {
                running != null -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Column {
                        Text(
                            stringResource(
                                when (stopping) {
                                    null -> R.string.tool_running
                                    true -> R.string.tool_stopping
                                    false -> R.string.tool_too_late
                                },
                            ),
                        )
                        // One of one says nothing.
                        progress?.takeIf { (_, of) -> stopping == null && of > 1 }?.let { (at, of) -> Text(stringResource(R.string.tool_progress, at, of)) }
                    }
                }
                done != null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (done.layer != null || done.figures.isEmpty()) {
                        Text(
                            done.layer?.let {
                                if (done.more > 0) pluralStringResource(R.plurals.tool_made_more, done.more, it, done.more) else stringResource(made, it)
                            } ?: stringResource(R.string.tool_done),
                        )
                    }
                    for ((name, value) in done.figures) {
                        Text(stringResource(R.string.tool_figure, ToolNames.FIGURES[name]?.let { stringResource(it) } ?: name, value))
                    }
                    if (done.common.isNotEmpty()) {
                        Text(stringResource(R.string.tool_common), style = MaterialTheme.typography.titleSmall)
                        for ((value, count) in done.common) Text(pluralStringResource(R.plurals.tool_common_value, count, value, count))
                    }
                    if (done.leftOut > 0) {
                        Text(pluralStringResource(R.plurals.tool_left_out, done.leftOut, done.leftOut, leftOutWhy(done.why)))
                    }
                    if (done.teammates > 0) {
                        Text(pluralStringResource(R.plurals.tool_left_out, done.teammates, done.teammates, leftOutWhy(ToolResult.TEAMMATE)))
                    }
                    if (done.savedOnly) Text(stringResource(R.string.tool_saved_only))
                    if (done.estimate) Text(stringResource(R.string.tool_estimate), color = MaterialTheme.colorScheme.error)
                    if (done.torn) Text(stringResource(R.string.tool_torn), color = MaterialTheme.colorScheme.error)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (step in next(done)) OutlinedButton(onClick = step.run) { Text(stringResource(step.label)) }
                    }
                }
                else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    for (slot in form.shown(values)) {
                        ToolSlot(form, slot, values, label(slot.name), { o -> option(slot.name, o) }, crsField) { filled = form.put(values, slot.name, it) }
                        hint(slot.name)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    below(params)
                }
            }
        },
        confirmButton = {
            when {
                running != null -> {}
                done != null -> TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
                else -> TextButton(
                    enabled = params != null,
                    onClick = {
                        val asked = params ?: return@TextButton
                        filled = values
                        val work = LongWork { at, of -> progress = at to of }
                        running = work
                        progress = null
                        stopping = null
                        failure = null
                        scope.launch {
                            // Stopped, it is back at the form; the coroutine itself is not cancelled, so what was made whole is always shown.
                            val outcome = try {
                                withContext(LongWork.current.asContextElement(work)) { run(asked) }
                            } catch (_: LongWork.Stopped) {
                                null
                            }
                            running = null
                            if (outcome == null) return@launch
                            if (outcome is Outcome.Done) result = ToolResult.of(outcome.output, asked) else failure = (outcome as? Outcome.Failed)?.code?.let(failureWords::get) ?: failures.of(outcome)
                        }
                    },
                ) { Text(stringResource(R.string.tool_run)) }
            }
        },
        dismissButton = when {
            done != null -> null
            else -> ({
                val work = running
                TextButton(enabled = work == null || stopping == null, onClick = { if (work == null) onDismiss() else stopping = work.stop() }) {
                    Text(stringResource(R.string.cancel))
                }
            })
        },
    )
}

/** Something to do with what a tool made, offered once it has run. */
class ToolStep(@StringRes val label: Int, val run: () -> Unit)

/** Why features were left out of a tool's layer, in words; a reason it does not know, in general words. */
@Composable
private fun leftOutWhy(why: String?): String = when (why) {
    ToolResult.EMPTY -> stringResource(R.string.tool_left_out_empty)
    ToolResult.NO_VALUE -> stringResource(R.string.tool_left_out_no_value)
    ToolResult.NOT_AREA -> stringResource(R.string.tool_left_out_not_area)
    ToolResult.OUTSIDE -> stringResource(R.string.tool_left_out_outside)
    ToolResult.NO_MATCH -> stringResource(R.string.tool_left_out_no_match)
    ToolResult.NOT_CLOSED -> stringResource(R.string.tool_left_out_not_closed)
    ToolResult.ALONE -> stringResource(R.string.tool_left_out_alone)
    ToolResult.NOT_LINE -> stringResource(R.string.tool_left_out_not_line)
    ToolResult.FLAT -> stringResource(R.string.tool_left_out_flat)
    ToolResult.NOT_POINT -> stringResource(R.string.tool_left_out_not_point)
    ToolResult.SAME_SPOT -> stringResource(R.string.tool_left_out_same_spot)
    ToolResult.BLANK -> stringResource(R.string.tool_left_out_blank)
    ToolResult.NOT_TRANSFORMED -> stringResource(R.string.tool_left_out_not_transformed)
    ToolResult.SMALL -> stringResource(R.string.tool_left_out_small)
    ToolResult.DUPLICATE -> stringResource(R.string.tool_left_out_duplicate)
    ToolResult.SHORT -> stringResource(R.string.tool_left_out_short)
    ToolResult.OFF_RASTER -> stringResource(R.string.tool_left_out_off_raster)
    ToolResult.NO_DATA -> stringResource(R.string.tool_left_out_no_data)
    ToolResult.ONE_LIMB -> stringResource(R.string.tool_left_out_one_limb)
    ToolResult.TEAMMATE -> stringResource(R.string.tool_left_out_teammate)
    ToolResult.NO_SIZE -> stringResource(R.string.tool_left_out_no_size)
    else -> stringResource(R.string.tool_left_out_other)
}

// One parameter of a tool's form, drawn as its kind of slot says; [change] gets the new text.
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolSlot(
    form: ToolForm,
    slot: ToolForm.Slot,
    values: Map<String, String>,
    name: String,
    option: @Composable (String) -> String,
    crsField: @Composable (label: String, srs: String, onPick: (String) -> Unit) -> Unit,
    change: (String) -> Unit,
) {
    val text = values[slot.name].orEmpty()
    // An empty slot's "required" is said by its list being empty or by the run button, not in red before anything is typed.
    val problem = form.problem(slot, values)?.takeIf { it != Problem.MISSING || text.isNotEmpty() }
    when (slot) {
        is ToolForm.LayerSlot -> {
            val offered = form.layersFor(slot)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PickList(name, offered, text, required = slot.required, empty = stringResource(R.string.tool_no_layer), onPick = change)
                // With a filter on, what the tool will work on: the map shows no more than that either.
                form.picked(slot, values)?.let { layer ->
                    val small = MaterialTheme.typography.bodySmall
                    layer.filtered?.let { Text(pluralStringResource(R.plurals.tool_filtered, it, it), style = small) }
                    if (layer.badFilter) Text(stringResource(R.string.failure_bad_filter), color = MaterialTheme.colorScheme.error, style = small)
                }
            }
        }
        is ToolForm.LayersSlot -> {
            val offered = form.layersFor(slot)
            val picked = ToolForm.names(text)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name, style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (o in offered) FilterChip(selected = o in picked, onClick = { change((if (o in picked) picked - o else picked + o).joinToString("\n")) }, label = { Text(o) })
                }
                if (offered.size < slot.least) Text(stringResource(R.string.raster_too_few, slot.least), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
        is ToolForm.FieldSlot -> {
            val offered = form.fieldsFor(slot, values)
            PickList(name, offered, text, required = slot.required, empty = stringResource(R.string.tool_no_field), onPick = change)
        }
        is ToolForm.ChoiceSlot -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (o in slot.options) {
                    FilterChip(
                        selected = text == o.content,
                        onClick = { change(if (text == o.content && !slot.required) "" else o.content) },
                        label = { Text(option(o.content)) },
                    )
                }
            }
        }
        is ToolForm.NumberSlot -> OutlinedTextField(
            value = text,
            onValueChange = change,
            label = { Text(name) },
            suffix = slot.unit?.let { u -> { Text(unitName(u)) } },
            singleLine = true,
            isError = problem != null,
            supportingText = problem?.let { { Text(problemText(it, slot)) } },
            keyboardOptions = KeyboardOptions(
                keyboardType = when {
                    // The number pads of some phones have no minus sign.
                    (slot.minimum ?: slot.above ?: -1.0) < 0 -> KeyboardType.Text
                    slot.whole -> KeyboardType.Number
                    else -> KeyboardType.Decimal
                },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        is ToolForm.SwitchSlot -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f))
            Switch(checked = text == "true", onCheckedChange = { change(it.toString()) })
        }
        is ToolForm.CrsSlot -> Column {
            crsField(name, text, change)
            if (!slot.required && text.isNotEmpty()) TextButton(onClick = { change("") }) { Text(stringResource(R.string.clear)) }
        }
        is ToolForm.FilterSlot -> {
            // Another layer starts it anew, with no field picked for the user: any would give a layer that looks right.
            val layer = values[slot.of].orEmpty()
            val state = remember(form, layer) {
                val fields = form.fieldsOf(slot, values)
                ConditionState(text, fields.map { it.name }, fields.filter { it.number }.map { it.name }.toSet(), first = "")
            }
            val now by rememberUpdatedState(change)
            LaunchedEffect(state) { snapshotFlow { state.result.orEmpty() }.collect { now(it) } }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name, style = MaterialTheme.typography.labelLarge)
                ConditionEditor(state)
            }
        }
        is ToolForm.TextSlot -> OutlinedTextField(
            value = text,
            onValueChange = change,
            label = { Text(name) },
            singleLine = true,
            isError = problem != null,
            supportingText = problem?.let { { Text(problemText(it, slot)) } },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// A CRS typed as text (EPSG:4547, WKT, a PROJ string), where no picker is given.
@Composable
private fun PlainCrsField(label: String, srs: String, onPick: (String) -> Unit) {
    OutlinedTextField(value = srs, onValueChange = onPick, label = { Text(label) }, modifier = Modifier.fillMaxWidth())
}

/** A number's unit as the user reads it: metres or degrees; any other as the tool gave it. */
@Composable
fun unitName(unit: String): String = when (unit) {
    "m" -> stringResource(R.string.unit_metres_short)
    "deg" -> stringResource(R.string.unit_degrees_short)
    "m2" -> stringResource(R.string.unit_square_metres_short)
    else -> unit
}

@Composable
private fun problemText(problem: Problem, slot: ToolForm.Slot): String {
    val number = slot as? ToolForm.NumberSlot
    return when (problem) {
        Problem.MISSING -> stringResource(R.string.coordinate_missing)
        Problem.NOT_A_NUMBER -> stringResource(R.string.field_not_a_number)
        Problem.NOT_WHOLE -> stringResource(R.string.field_not_a_whole_number)
        Problem.TOO_SMALL -> number?.minimum?.let { stringResource(R.string.field_range_at_least, plainNumber(it)) }
            ?: stringResource(R.string.field_range_above, plainNumber(number?.above ?: 0.0))
        Problem.TOO_LARGE -> number?.maximum?.let { stringResource(R.string.field_range_at_most, plainNumber(it)) }
            ?: stringResource(R.string.field_range_below, plainNumber(number?.below ?: 0.0))
        Problem.NOT_OFFERED -> stringResource(R.string.tool_not_offered)
    }
}

/**
 * One of [options] picked from a list under a box named [name], showing the
 * one [picked]; one not [required] can be cleared. With no options the box
 * says [empty]. Given [none], the list starts with it, and the box shows it
 * while nothing is picked; picking it clears the box.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickList(name: String, options: List<String>, picked: String, required: Boolean, empty: String, none: String? = null, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = open && options.isNotEmpty(), onExpandedChange = { open = it }) {
        OutlinedTextField(
            value = picked.ifEmpty { none.orEmpty() },
            onValueChange = {},
            readOnly = true,
            label = { Text(name) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
            isError = options.isEmpty() && required,
            supportingText = if (options.isEmpty()) ({ Text(empty) }) else null,
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = open && options.isNotEmpty(), onDismissRequest = { open = false }) {
            for (entry in pickEntries(options, picked, required, none = none != null)) {
                DropdownMenuItem(
                    text = { Text(entry.option ?: none ?: stringResource(R.string.clear)) },
                    trailingIcon = if (entry.picked) ({ Icon(Icons.Rounded.Check, stringResource(R.string.chosen)) }) else null,
                    onClick = {
                        open = false
                        onPick(entry.option ?: "")
                    },
                )
            }
        }
    }
}

/** The one of these called [picked] by [name], as a [PickList] of their names picks it; null for none, and for one that has gone since. */
internal fun <T> List<T>.pickedBy(picked: String, name: (T) -> String): T? = if (picked.isEmpty()) null else firstOrNull { name(it) == picked }

/** A line of a [PickList]'s menu: one of its options, [picked] or not, or (with no option) the one that clears it. */
data class PickEntry(val option: String?, val picked: Boolean = false)

/**
 * What a [PickList] offers: each of [options] once, in their order, the one
 * [picked] marked. With [none], a line for picking nothing comes first, marked
 * while nothing is picked; without it, a line that clears the pick comes last
 * when the pick is not [required] and something is picked. A value picked
 * before that is no longer an option is marked nowhere, but can be cleared.
 * With no options there is nothing to pick, not even nothing.
 */
fun pickEntries(options: List<String>, picked: String, required: Boolean, none: Boolean = false): List<PickEntry> {
    if (options.isEmpty()) return emptyList()
    val entries = options.distinct().map { PickEntry(it, picked.isNotEmpty() && it == picked) }
    return when {
        none -> listOf(PickEntry(null, picked.isEmpty())) + entries
        !required && picked.isNotEmpty() -> entries + PickEntry(null)
        else -> entries
    }
}
