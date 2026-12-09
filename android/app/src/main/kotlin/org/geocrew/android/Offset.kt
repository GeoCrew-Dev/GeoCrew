package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.Numbers
import org.geocrew.storage.MAX_SHIFT_METRES
import org.geocrew.storage.Workspace

/** How far to move lines as typed, in metres: not 0, from -[MAX_SHIFT_METRES] to [MAX_SHIFT_METRES]; null for anything else. */
fun offsetMetres(text: String): Double? = shiftMetres(text)?.takeIf { it != 0.0 }

/** What the user is told when making parallel lines failed with [code]. */
fun offsetProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.buffer_unsaved
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.simplify_nothing
    Workspace.NOT_LINES -> R.string.cut_lengths_no_layers
    else -> R.string.offset_failed
}

/**
 * Parallel lines (the tool 平行线 under 分析): the layer of lines, how many
 * metres to the left as drawn (below 0 to the right), and the new layer's
 * name. Made with the action layer.offset; [onDone] gets the project as it is
 * then and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OffsetDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var every by remember { mutableStateOf("10") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val metres = offsetMetres(every)
    val name = typedName ?: stringResource(R.string.offset_name, layer.orEmpty())
    val valid = layer != null && metres != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.DragHandle, null) },
        title = { Text(stringResource(R.string.tool_offset)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val m = metres ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.OFFSET,
                            buildJsonObject {
                                put("layer", l)
                                put("metres", m)
                                put("name", name.trim())
                            },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            is Outcome.Failed -> problem = offsetProblem(made.code)
                            else -> problem = R.string.offset_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) {
                    Text(stringResource(R.string.cut_lengths_no_layers))
                } else {
                    Text(stringResource(R.string.offset_from), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l == layer,
                                onClick = { layer = l; problem = null },
                                label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = every,
                        onValueChange = { every = it; problem = null },
                        label = { Text(stringResource(R.string.offset_metres)) },
                        singleLine = true,
                        isError = metres == null,
                        supportingText = { if (metres == null) Text(stringResource(R.string.offset_wrong, MAX_SHIFT_METRES.toInt())) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { typedName = it },
                        label = { Text(stringResource(R.string.buffer_layer_name)) },
                        singleLine = true,
                        isError = name.isBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.offset_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
