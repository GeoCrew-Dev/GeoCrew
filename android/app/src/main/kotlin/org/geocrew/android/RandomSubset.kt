package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Science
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
import org.geocrew.storage.MAX_SUBSET
import org.geocrew.storage.Workspace

/** How many features to take at random, as typed: 1 to [MAX_SUBSET]; null for anything else. */
fun subsetCount(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..MAX_SUBSET }

/** What the user is told when taking features at random failed with [code]. */
fun subsetProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.buffer_unsaved
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.subset_nothing
    Workspace.NO_FIELD -> R.string.join_fields_no_field
    else -> R.string.subset_failed
}

/**
 * Some features taken at random (the tool 随机抽取 under 分析): the layer,
 * how many to take (of each value of a field, if one is picked) and the new
 * layer's name. Made with the action
 * layer.random_subset; [onDone] gets what the action gave, with how many it
 * took, and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RandomSubsetDialog(graph: AppGraph, layers: List<StatLayer>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var typedCount by remember { mutableStateOf("10") }
    var by by remember { mutableStateOf<String?>(null) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val count = subsetCount(typedCount)
    val name = typedName ?: stringResource(R.string.subset_name, layer?.name.orEmpty())
    val valid = layer != null && count != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Science, null) },
        title = { Text(stringResource(R.string.tool_subset)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer?.name ?: return@make
                    val c = count ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.RANDOM_SUBSET,
                            buildJsonObject {
                                put("layer", l)
                                put("count", c)
                                by?.let { put("by", it) }
                                put("name", name.trim())
                            },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            is Outcome.Failed -> problem = subsetProblem(made.code)
                            else -> problem = R.string.subset_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) {
                    Text(stringResource(R.string.subset_no_layers))
                } else {
                    Text(stringResource(R.string.stats_layer), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l == layer,
                                onClick = { layer = l; by = null; problem = null },
                                label = { Text(l.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    if (layer?.fields.orEmpty().isNotEmpty()) {
                        Text(stringResource(R.string.subset_by), style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = by == null, onClick = { by = null; problem = null }, label = { Text(stringResource(R.string.thin_together)) })
                            for (f in layer?.fields.orEmpty()) {
                                FilterChip(
                                    selected = f == by,
                                    onClick = { by = f; problem = null },
                                    label = { Text(f, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = typedCount,
                        onValueChange = { typedCount = it; problem = null },
                        label = { Text(stringResource(R.string.subset_count)) },
                        singleLine = true,
                        isError = count == null,
                        supportingText = { if (count == null) Text(stringResource(R.string.subset_count_wrong, MAX_SUBSET)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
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
                        stringResource(R.string.subset_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
