package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import org.geocrew.core.project.BadFunction
import org.geocrew.core.project.Functions
import org.geocrew.storage.AnalysisActions

/** What the app calls the functions an expression may use, their groups, and what can be wrong with an expression. */
internal object FunctionNames {
    val GROUPS: Map<Functions.Group, Int> = mapOf(
        Functions.Group.GEOMETRY to R.string.functions_geometry,
        Functions.Group.TEXT to R.string.functions_text,
        Functions.Group.MATH to R.string.functions_math,
        Functions.Group.DATE to R.string.functions_date,
    )

    /** What each function gives, by its name. */
    val SAYS: Map<String, Int> = mapOf(
        "line_length" to R.string.function_line_length,
        "area" to R.string.function_area,
        "perimeter" to R.string.function_perimeter,
        "x" to R.string.function_x,
        "y" to R.string.function_y,
        "longitude" to R.string.function_longitude,
        "latitude" to R.string.function_latitude,
        "distance_to" to R.string.function_distance_to,
        "azimuth_to" to R.string.function_azimuth_to,
        "in_area" to R.string.function_in_area,
        "distance_to_layer" to R.string.function_distance_to_layer,
        "regex_match" to R.string.function_regex_match,
        "regex_extract" to R.string.function_regex_extract,
        "regex_replace" to R.string.function_regex_replace,
        "to_number" to R.string.function_to_number,
        "length" to R.string.function_length,
        "substr" to R.string.function_substr,
        "replace" to R.string.function_replace,
        "trim" to R.string.function_trim,
        "upper" to R.string.function_upper,
        "coalesce" to R.string.function_coalesce,
        "round" to R.string.function_round,
        "floor" to R.string.function_floor,
        "ceil" to R.string.function_ceil,
        "trunc" to R.string.function_trunc,
        "abs" to R.string.function_abs,
        "min" to R.string.function_min,
        "max" to R.string.function_max,
        "sqrt" to R.string.function_sqrt,
        "power" to R.string.function_power,
        "exp" to R.string.function_exp,
        "ln" to R.string.function_ln,
        "log10" to R.string.function_log10,
        "sin" to R.string.function_sin,
        "cos" to R.string.function_cos,
        "tan" to R.string.function_tan,
        "asin" to R.string.function_asin,
        "acos" to R.string.function_acos,
        "atan" to R.string.function_atan,
        "atan2" to R.string.function_atan2,
        "radians" to R.string.function_radians,
        "degrees" to R.string.function_degrees,
        "pi" to R.string.function_pi,
        "today" to R.string.function_today,
        "date_add" to R.string.function_date_add,
        "days_between" to R.string.function_days_between,
        "year" to R.string.function_year,
        "month" to R.string.function_month,
        "day" to R.string.function_day,
    )

    /** What is wrong with an expression, and what to do, by the failure's code. */
    val FAILURES: Map<String, Int> = mapOf(
        AnalysisActions.BAD_CONDITION to R.string.tool_failed_bad_condition,
        AnalysisActions.EXPRESSION_FIELD to R.string.expression_failed_field,
        BadFunction.ARGUMENTS to R.string.expression_failed_arguments,
        BadFunction.OPEN to R.string.expression_failed_open,
        BadFunction.SELECT to R.string.expression_failed_select,
        BadFunction.PATTERN to R.string.expression_failed_pattern,
        BadFunction.UNIT to R.string.expression_failed_unit,
        BadFunction.LAYER to R.string.expression_failed_layer,
        BadFunction.AREAS to R.string.expression_failed_areas,
        BadFunction.CRS to R.string.expression_failed_crs,
        BadFunction.METRES to R.string.expression_failed_metres,
        BadFunction.DEGREES to R.string.expression_failed_degrees,
        BadFunction.ORDER to R.string.expression_failed_order,
        BadFunction.WIDE to R.string.expression_failed_wide,
    )
}

/**
 * An expression being written ([text]), in SQL: under it the layer's [fields]
 * and the button that lists the functions; what is tapped goes in where the
 * cursor is. After a function an example of it stays in view.
 */
@Composable
fun ExpressionField(text: String, onChange: (String) -> Unit, label: String, fields: List<String>, problem: String? = null, openList: Boolean = false) {
    var value by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    // Changed from outside, the cursor goes to the end.
    if (value.text != text) value = TextFieldValue(text, TextRange(text.length))
    var listing by rememberSaveable { mutableStateOf(openList) }
    var example by rememberSaveable { mutableStateOf<String?>(null) }
    fun insert(piece: String, cursor: Int) {
        val from = value.selection.min
        val now = value.text.replaceRange(from, value.selection.max, piece)
        value = TextFieldValue(now, TextRange(from + cursor))
        onChange(now)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = {
                value = it
                onChange(it.text)
            },
            label = { Text(label) },
            isError = problem != null,
            supportingText = (problem ?: example?.let { stringResource(R.string.functions_example, it) })?.let { { Text(it) } },
            // No capital at the start, and no word put right: neither is SQL.
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(onClick = { listing = true }) { Text(stringResource(R.string.functions)) }
        if (fields.isNotEmpty()) {
            Text(stringResource(R.string.functions_fields), style = MaterialTheme.typography.labelLarge)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (name in fields) {
                    AssistChip(onClick = { Functions.fieldName(name).let { insert(it, it.length) } }, label = { Text(name) })
                }
            }
        }
    }
    if (listing) {
        FunctionList(onDismiss = { listing = false }) { f ->
            listing = false
            example = f.example
            val (piece, cursor) = Functions.typed(f)
            insert(piece, cursor)
        }
    }
}

/** The functions an expression may use, a group at a time, each with what it gives and an example; [onPick] gets the one tapped. */
@Composable
private fun FunctionList(onDismiss: () -> Unit, onPick: (Functions.Function) -> Unit) {
    var group by rememberSaveable { mutableStateOf(Functions.Group.GEOMETRY) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.functions)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        text = {
            Column {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((g, name) in FunctionNames.GROUPS) FilterChip(selected = group == g, onClick = { group = g }, label = { Text(stringResource(name)) })
                }
                for (f in Functions.ALL) {
                    if (f.group != group) continue
                    Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(f) }.padding(vertical = 10.dp)) {
                        Text(f.name, style = MaterialTheme.typography.titleSmall)
                        FunctionNames.SAYS[f.name]?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
                        Text(f.example, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider()
                }
            }
        },
    )
}
