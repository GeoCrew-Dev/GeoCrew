package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.geocrew.core.edit.FieldType

/** Whether field [f] holds numbers, so that a filter compares it as numbers. */
internal fun numberField(f: FormField): Boolean = FieldType.of(f.type) in setOf(FieldType.INTEGER, FieldType.INTEGER64, FieldType.REAL)

/**
 * The filter of [layer] (ADR 0007), in the [ConditionEditor]; a new one
 * begins with one condition on the first field. [onSet] gets the expression
 * to set and says what is wrong with it when it was not taken: then the
 * dialog stays as it is, for that to be put right.
 */
@Composable
fun LayerFilterDialog(layer: LayerInfo, onDismiss: () -> Unit, onSet: suspend (String) -> String?) {
    val scope = rememberCoroutineScope()
    var setting by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf<Pair<String, String>?>(null) }
    val names = layer.fields.map { it.name }
    val state = remember { ConditionState(layer.filter.orEmpty(), names, layer.fields.filter(::numberField).map { it.name }.toSet(), first = names.firstOrNull().orEmpty()) }
    val result = state.result
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.layer_filter_title, layer.name)) },
        confirmButton = {
            TextButton(
                enabled = result != null && !setting,
                onClick = {
                    val asked = result.orEmpty()
                    setting = true
                    scope.launch {
                        refused = onSet(asked)?.let { asked to it }
                        setting = false
                    }
                },
            ) { Text(stringResource(R.string.layer_filter_set)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Until it is written otherwise.
                refused?.takeIf { it.first == result }?.let { Text(it.second, color = MaterialTheme.colorScheme.error) }
                ConditionEditor(state)
            }
        },
    )
}
