package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.TableLook
import org.geocrew.storage.TableActions

// The types of fields whose values are replaced as the texts they are shown as.
private val REPLACED_TYPES = setOf("string", "integer", "integer64", "real", "date")

internal fun replaceable(field: FormField): Boolean = field.type in REPLACED_TYPES

/** Which columns a table shows and which stay at its left, all of them in one list; [onLook] takes each change at once. */
@Composable
internal fun TableColumnsDialog(columns: List<String>, look: TableLook, onLook: (TableLook) -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.table_columns)) },
        text = {
            Column {
                val left = columns.count { it !in look.hidden }
                for (name in columns) {
                    val shown = name !in look.hidden
                    val pinned = name in look.pinned
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        // The last one stays: a table without a column shows nothing to bring one back by.
                        val may = !shown || left > 1
                        val turn = { onLook(look.copy(hidden = if (shown) look.hidden + name else look.hidden - name)) }
                        Row(Modifier.weight(1f).clickable(enabled = may, role = Role.Checkbox, onClick = turn).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = shown, enabled = may, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                            Text(name, color = if (shown) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconToggleButton(checked = pinned, enabled = shown, onCheckedChange = { onLook(look.copy(pinned = if (pinned) look.pinned - name else look.pinned + name)) }) {
                            Icon(if (pinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin, stringResource(R.string.table_pin_named, name))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.table_change_done)) } },
        dismissButton = if (look.hidden.isEmpty() && look.pinned.isEmpty() && look.widths.isEmpty()) null else ({
            TextButton(onClick = { onLook(look.copy(pinned = emptyList(), hidden = emptySet(), widths = emptyMap())) }) { Text(stringResource(R.string.table_columns_reset)) }
        }),
    )
}

/** Which rows a replacement is for. */
internal enum class ReplaceOf { ALL, SHOWN, PICKED }

/**
 * What a [ReplaceDialog] holds: the [field], what to find and what to put
 * there. [shown] are the rows a search leaves, when it hides some, [picked]
 * those picked; which it is for is not chosen for the user where there is a
 * choice, unless rows were picked. [filtered]: the layer's own filter hides
 * some, which are never touched. What was looked at counts only while nothing
 * of it has changed since.
 */
internal class ReplaceForm(private val layer: String, field: String, private val shown: List<Long>?, private val picked: List<Long>, private val filtered: Boolean) {
    val choices: List<ReplaceOf> = ReplaceOf.entries.filter { it == ReplaceOf.ALL || it == ReplaceOf.SHOWN && shown != null || it == ReplaceOf.PICKED && picked.isNotEmpty() }
    var of by mutableStateOf(if (picked.isNotEmpty()) ReplaceOf.PICKED else ReplaceOf.ALL.takeIf { choices.size == 1 })
    var field by mutableStateOf(field)
    var find by mutableStateOf("")
    var with by mutableStateOf("")
    var whole by mutableStateOf(false)
    var sameCase by mutableStateOf(true)
    private var looked by mutableStateOf<Pair<JsonObject, CalculateLook>?>(null)

    /** The parameters both actions take; null while something is still to be chosen or written, or there is no row it would be for. */
    val asked: JsonObject?
        get() {
            val which = of ?: return null
            val name = this.field
            if (name.isEmpty() || find.isEmpty() || find == with) return null
            val fids = when (which) {
                ReplaceOf.ALL -> null
                ReplaceOf.SHOWN -> shown.orEmpty()
                ReplaceOf.PICKED -> picked
            }
            if (fids?.isEmpty() == true) return null
            return buildJsonObject {
                put("layer", layer)
                put("field", name)
                put("find", find)
                put("with", with)
                if (whole) put("whole", true)
                if (!sameCase) put("ignore_case", true)
                if (fids != null) putJsonArray("fids") { fids.forEach { add(it) } } else if (filtered) put("of", org.geocrew.storage.CalculateActions.FILTERED)
            }
        }

    val look: CalculateLook? get() = looked?.takeIf { it.first == asked }?.second

    fun looked(at: JsonObject, output: JsonObject) {
        looked = at to CalculateLook.of(output)
    }
}

/**
 * Finds a text in a column of [layer]'s table and puts another in its place,
 * [field] chosen already when it was opened from a column. What would come
 * out is looked at before anything changes; it is an edit, undone in one step.
 */
@Composable
internal fun ReplaceDialog(
    graph: AppGraph, layer: String, fields: List<FormField>, field: String, filtered: Boolean, shown: List<Long>?, picked: List<Long>,
    onChanged: () -> Unit, onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val form = remember { ReplaceForm(layer, field, shown, picked, filtered) }
    var reading by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf<LongWork?>(null) }
    var stopping by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf<CalculateLook?>(null) }
    val failures = failures()
    val readOnly = stringResource(R.string.table_replace_not_yours)

    fun ask(action: String, asked: JsonObject, then: (JsonObject) -> Unit) {
        val work = LongWork()
        running = work
        stopping = false
        problem = null
        scope.launch {
            try {
                withContext(LongWork.current.asContextElement(work)) {
                    // The layer starts being edited first, as for a value changed in the table; it may be already.
                    val started = if (action == TableActions.REPLACE) graph.invoke(Editing.START, buildJsonObject { put("layer", layer) }) else null
                    val outcome = if (started == null || started is Outcome.Done || (started as? Outcome.Failed)?.code == "editing") graph.invoke(action, asked) else started
                    if (outcome is Outcome.Done) then(outcome.output as JsonObject)
                    else problem = if ((outcome as? Outcome.Failed)?.code == "read-only") readOnly else failures.of(outcome)
                }
            } catch (_: LongWork.Stopped) {
                // Back at the form, as it was.
            } finally {
                running = null
            }
        }
    }

    val asked = form.asked
    val look = form.look?.takeIf { reading }
    val now = done
    AppDialog(
        onDismissRequest = { if (running == null) { if (look != null) reading = false else onDismiss() } },
        twoPane = true,
        properties = DialogProperties(dismissOnBackPress = running == null, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.table_replace)) },
        text = {
            when {
                running != null -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Text(stringResource(if (stopping) R.string.tool_stopping else R.string.tool_running))
                }
                now != null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pluralStringResource(R.plurals.calculate_done, now.set, now.set))
                    LeftOut(now, cleared = false)
                    Text(stringResource(R.string.calculate_unsaved))
                }
                look != null -> if (look.asked == 0) Text(stringResource(R.string.table_replace_none, form.field, form.find)) else Look(look, type = "", some = pluralStringResource(R.plurals.table_replace_found, look.asked, look.asked))
                else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PickList(stringResource(R.string.table_replace_in), fields.filter(::replaceable).map { it.name }, form.field, required = true, empty = stringResource(R.string.calculate_no_field)) { form.field = it }
                    OutlinedTextField(form.find, { form.find = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.table_replace_find)) }, singleLine = true)
                    OutlinedTextField(
                        form.with, { form.with = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.table_replace_with)) }, singleLine = true,
                        supportingText = { Text(stringResource(R.string.table_replace_with_hint)) },
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.table_replace_whole), Modifier.weight(1f))
                        Switch(checked = form.whole, onCheckedChange = { form.whole = it })
                    }
                    // Only letters have a case: not asked of 灰岩.
                    if (form.find.any { it.isLetter() && it.lowercaseChar() != it.uppercaseChar() }) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.table_replace_case), Modifier.weight(1f))
                            Switch(checked = form.sameCase, onCheckedChange = { form.sameCase = it })
                        }
                    }
                    if (form.choices.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (c in form.choices) FilterChip(
                            selected = form.of == c,
                            onClick = { form.of = c },
                            label = {
                                Text(
                                    when (c) {
                                        ReplaceOf.ALL -> stringResource(if (filtered) R.string.calculate_filtered else R.string.calculate_all)
                                        ReplaceOf.SHOWN -> pluralStringResource(R.plurals.table_replace_shown, shown.orEmpty().size, shown.orEmpty().size)
                                        ReplaceOf.PICKED -> pluralStringResource(R.plurals.calculate_picked, picked.size, picked.size)
                                    },
                                )
                            },
                        )
                    }
                    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            when {
                running != null -> {}
                now != null -> TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
                // Nothing is changed that was not looked at.
                look == null -> TextButton(enabled = asked != null, onClick = {
                    asked?.let { a ->
                        ask(TableActions.PREVIEW, a) {
                            form.looked(a, it)
                            reading = true
                        }
                    }
                }) { Text(stringResource(R.string.calculate_look)) }
                else -> TextButton(enabled = look.set > 0, onClick = {
                    asked?.let { a ->
                        reading = false
                        ask(TableActions.REPLACE, a) {
                            done = CalculateLook.of(it)
                            onChanged()
                        }
                    }
                }) { Text(pluralStringResource(R.plurals.calculate_set, look.set, look.set)) }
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
}
