package org.geocrew.android

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import org.geocrew.core.edit.FieldType

/** Whether field [f] holds numbers, so that a filter compares it as numbers. */
internal fun numberField(f: FormField): Boolean = FieldType.of(f.type) in setOf(FieldType.INTEGER, FieldType.INTEGER64, FieldType.REAL)

/**
 * The filter of [layer] (ADR 0007), in the [ConditionEditor]; a new one
 * begins with one condition on the first field. [onSet] gets the expression
 * to set.
 */
@Composable
fun LayerFilterDialog(layer: LayerInfo, onDismiss: () -> Unit, onSet: (String) -> Unit) {
    val names = layer.fields.map { it.name }
    val state = remember { ConditionState(layer.filter.orEmpty(), names, layer.fields.filter(::numberField).map { it.name }.toSet(), first = names.firstOrNull().orEmpty()) }
    val result = state.result
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.layer_filter_title, layer.name)) },
        confirmButton = {
            TextButton(enabled = result != null, onClick = { onSet(result.orEmpty()) }) { Text(stringResource(R.string.layer_filter_set)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        text = { ConditionEditor(state) },
    )
}
