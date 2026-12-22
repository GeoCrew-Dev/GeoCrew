package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Filters

// The words for each way of comparing, in the order the chips show them.
private val OP_NAMES = listOf(
    Filters.Op.EQUALS to R.string.filter_equals, Filters.Op.NOT_EQUALS to R.string.filter_not_equals,
    Filters.Op.CONTAINS to R.string.filter_contains, Filters.Op.GREATER to R.string.filter_greater,
    Filters.Op.LESS to R.string.filter_less, Filters.Op.EMPTY to R.string.filter_empty,
)

/** Whether field [f] holds numbers, so that a filter compares it as numbers. */
internal fun numberField(f: FormField): Boolean = FieldType.of(f.type) in setOf(FieldType.INTEGER, FieldType.INTEGER64, FieldType.REAL)

/** Layer [layer]'s filter as the layer list shows it: in words when the simple editor wrote it, else as it is. */
@Composable
fun filterSummary(filter: String): String {
    val simple = Filters.parse(filter) ?: return filter
    val ops = OP_NAMES.associate { (op, name) -> op to stringResource(name) }
    val joint = stringResource(if (simple.all) R.string.filter_and else R.string.filter_or)
    return simple.conditions.joinToString(" $joint ") { c ->
        listOfNotNull(c.field, ops.getValue(c.op), c.value.takeIf { c.op != Filters.Op.EMPTY }).joinToString(" ")
    }
}

/**
 * The filter of [layer] (ADR 0007): conditions on its fields, all to be met
 * or any one, which make one SQLite expression; an expression the editor did
 * not write is edited as text. [onSet] gets the expression to set.
 */
@Composable
fun LayerFilterDialog(layer: LayerInfo, onDismiss: () -> Unit, onSet: (String) -> Unit) {
    val start = layer.filter.orEmpty()
    val parsed = remember { if (start.isEmpty()) null else Filters.parse(start) }
    // Text from the start when it is not the editor's; a new filter begins with one condition on the first field.
    var asText by remember { mutableStateOf(start.isNotEmpty() && parsed == null) }
    val fixedText = start.isNotEmpty() && parsed == null
    var text by remember { mutableStateOf(start) }
    val first = Filters.Condition(layer.fields.firstOrNull()?.name.orEmpty(), Filters.Op.EQUALS)
    val conditions = remember { mutableStateListOf(*(parsed?.conditions ?: listOf(first)).toTypedArray()) }
    var all by remember { mutableStateOf(parsed?.all ?: true) }
    val numbers = layer.fields.filter(::numberField).map { it.name }.toSet()
    fun simpleSql(): String? = conditions.takeIf { c -> c.isNotEmpty() && c.all { it.field.isNotEmpty() } }
        ?.let { Filters.sql(Filters.Simple(it.toList(), all), numbers::contains) }
    val result = if (asText) text.trim() else simpleSql()
    val ready = asText || conditions.all { Filters.complete(it, it.field in numbers) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.layer_filter_title, layer.name)) },
        confirmButton = {
            TextButton(enabled = ready && !result.isNullOrEmpty() && ';' !in result, onClick = { onSet(result.orEmpty()) }) { Text(stringResource(R.string.layer_filter_set)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (asText) {
                    if (fixedText) Text(stringResource(R.string.filter_text_only), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        label = { Text(stringResource(R.string.filter_text)) },
                        isError = ';' in text,
                        supportingText = if (';' in text) ({ Text(stringResource(R.string.filter_no_semicolon)) }) else null,
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    for ((i, c) in conditions.withIndex()) {
                        if (i > 0) HorizontalDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                PickList(stringResource(R.string.style_field), layer.fields.map { it.name }, c.field, required = true, empty = stringResource(R.string.filter_no_fields)) {
                                    conditions[i] = c.copy(field = it)
                                }
                            }
                            if (conditions.size > 1) {
                                IconButton(onClick = { conditions.removeAt(i) }) { Icon(Icons.Rounded.Close, stringResource(R.string.filter_remove)) }
                            }
                        }
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((op, name) in OP_NAMES) FilterChip(selected = c.op == op, onClick = { conditions[i] = c.copy(op = op) }, label = { Text(stringResource(name)) })
                        }
                        if (c.op != Filters.Op.EMPTY) {
                            OutlinedTextField(
                                value = c.value,
                                onValueChange = { conditions[i] = c.copy(value = it) },
                                label = { Text(stringResource(R.string.filter_value)) },
                                // Text where the field holds numbers.
                                isError = c.value.isNotBlank() && !Filters.complete(c, c.field in numbers),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    TextButton(onClick = { conditions += first }) { Text(stringResource(R.string.filter_add)) }
                    if (conditions.size > 1) {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = all, onClick = { all = true }, label = { Text(stringResource(R.string.filter_all)) })
                            FilterChip(selected = !all, onClick = { all = false }, label = { Text(stringResource(R.string.filter_any)) })
                        }
                    }
                    TextButton(
                        onClick = {
                            text = simpleSql().orEmpty()
                            asText = true
                        },
                        modifier = Modifier.padding(top = 4.dp),
                    ) { Text(stringResource(R.string.filter_as_text)) }
                }
            }
        },
    )
}
