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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.geocrew.core.project.Filters

// The words for each way of comparing, in the order the chips show them.
internal val OP_NAMES = listOf(
    Filters.Op.EQUALS to R.string.filter_equals, Filters.Op.NOT_EQUALS to R.string.filter_not_equals,
    Filters.Op.CONTAINS to R.string.filter_contains, Filters.Op.GREATER to R.string.filter_greater,
    Filters.Op.LESS to R.string.filter_less, Filters.Op.EMPTY to R.string.filter_empty,
)

/** A layer's [filter] as the layer list shows it: in words when the simple editor wrote it, else as it is. */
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
 * What a [ConditionEditor] holds: conditions on [fields], all to be met or
 * any one, which make one SQLite expression ([result]); [numbers] are the
 * fields that hold numbers. It starts from the expression [start]; one the
 * editor did not write is edited as text. With no [start] it is one
 * condition with no value on field [first], none when that is empty.
 */
class ConditionState(start: String, val fields: List<String>, private val numbers: Set<String>, first: String) {
    private val parsed = if (start.isEmpty()) null else Filters.parse(start)
    private val blank = Filters.Condition(first, Filters.Op.EQUALS)

    /** Whether it was text from the start, written by hand. */
    val fixedText: Boolean = start.isNotEmpty() && parsed == null
    var asText by mutableStateOf(fixedText)
        private set
    var text by mutableStateOf(start)
    val conditions = mutableStateListOf<Filters.Condition>().apply { addAll(parsed?.conditions ?: listOf(blank)) }
    var all by mutableStateOf(parsed?.all ?: true)

    /** Whether condition [c] says enough to go by. */
    fun complete(c: Filters.Condition): Boolean = Filters.complete(c, c.field in numbers)

    fun add() {
        conditions += blank
    }

    /** From here on the expression is edited as text, starting from what the conditions make. */
    fun toText() {
        text = simple().orEmpty()
        asText = true
    }

    /** Whether the list of functions opens with the text ([toFunctions]). */
    var listFunctions = false
        private set

    /**
     * As [toText], with the functions listed at once: they are for an
     * expression written as text. A condition with no value yet is not taken
     * along: the function would land behind the nothing it compares with.
     */
    fun toFunctions() {
        listFunctions = true
        conditions.removeAll { it.op != Filters.Op.EMPTY && it.value.isBlank() }
        toText()
    }

    /** The expression, or null while something is still missing in it or it cannot be one. */
    val result: String?
        get() = if (asText) text.trim().takeIf { it.isNotEmpty() && ';' !in it } else simple()?.takeIf { conditions.all(::complete) }

    private fun simple(): String? =
        if (conditions.isEmpty() || conditions.any { it.field.isEmpty() }) null else Filters.sql(Filters.Simple(conditions.toList(), all), numbers::contains)
}

/** The editor of a condition on a layer's features (ADR 0007), as the layer's filter and the tools that take one show it. */
@Composable
fun ConditionEditor(state: ConditionState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.asText) {
            if (state.fixedText) Text(stringResource(R.string.filter_text_only), style = MaterialTheme.typography.bodySmall)
            ExpressionField(
                state.text, { state.text = it }, stringResource(R.string.filter_text), state.fields,
                problem = stringResource(R.string.filter_no_semicolon).takeIf { ';' in state.text },
                openList = state.listFunctions,
            )
            return@Column
        }
        for ((i, c) in state.conditions.withIndex()) {
            if (i > 0) HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    PickList(stringResource(R.string.style_field), state.fields, c.field, required = true, empty = stringResource(R.string.filter_no_fields)) {
                        state.conditions[i] = c.copy(field = it)
                    }
                }
                if (state.conditions.size > 1) {
                    IconButton(onClick = { state.conditions.removeAt(i) }) { Icon(Icons.Rounded.Close, stringResource(R.string.filter_remove)) }
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((op, name) in OP_NAMES) FilterChip(selected = c.op == op, onClick = { state.conditions[i] = c.copy(op = op) }, label = { Text(stringResource(name)) })
            }
            if (c.op != Filters.Op.EMPTY) {
                OutlinedTextField(
                    value = c.value,
                    onValueChange = { state.conditions[i] = c.copy(value = it) },
                    label = { Text(stringResource(R.string.filter_value)) },
                    // Text where the field holds numbers.
                    isError = c.value.isNotBlank() && c.field.isNotEmpty() && !state.complete(c),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        TextButton(onClick = state::add) { Text(stringResource(R.string.filter_add)) }
        if (state.conditions.size > 1) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = state.all, onClick = { state.all = true }, label = { Text(stringResource(R.string.filter_all)) })
                FilterChip(selected = !state.all, onClick = { state.all = false }, label = { Text(stringResource(R.string.filter_any)) })
            }
        }
        FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = state::toText) { Text(stringResource(R.string.filter_as_text)) }
            TextButton(onClick = state::toFunctions) { Text(stringResource(R.string.functions)) }
        }
    }
}
