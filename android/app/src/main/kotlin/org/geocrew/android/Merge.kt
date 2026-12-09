package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryAdd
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.Workspace
import org.geocrew.storage.mergeKind

/** The layers of [kinds] (each layer's geometry as GDAL names it) that [layer] can be merged with: the others of its kind. */
fun mergeWith(kinds: Map<String, String?>, layer: String?): List<String> {
    val kind = mergeKind(kinds[layer]) ?: return emptyList()
    return kinds.filter { (name, geometry) -> name != layer && mergeKind(geometry) == kind }.keys.toList()
}

/** What the user is told when merging failed with [code]. */
fun mergeProblem(code: String): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NOT_SAME_KIND -> R.string.merge_not_same_kind
    Workspace.NOTHING_TO_BUFFER -> R.string.merge_nothing
    else -> R.string.merge_failed
}

/**
 * Two layers of one kind put together into a new layer (the tool 合并图层
 * under 分析): the layer, the layer to merge it with (only those holding
 * the same kind of features of [kinds] are offered) and the new layer's
 * name, named after the two until the user types their own. Made with the
 * action layer.merge from what is saved; [onDone] gets the project as it is
 * then and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MergeDialog(graph: AppGraph, kinds: Map<String, String?>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    val layers = kinds.keys.filter { mergeWith(kinds, it).isNotEmpty() }
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var picked by remember { mutableStateOf<String?>(null) }
    val choices = mergeWith(kinds, layer)
    val with = picked?.takeIf { it in choices } ?: choices.firstOrNull()
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val named = stringResource(R.string.merge_name, layer.orEmpty(), with.orEmpty())
    val name = typedName ?: named
    val valid = layer != null && with != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.LibraryAdd, null) },
        title = { Text(stringResource(R.string.tool_merge)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val w = with ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(Workspace.MERGE, buildJsonObject { put("layer", l); put("with", w); put("name", name.trim()) })
                        running = false
                        problem = when (made) {
                            is Outcome.Done -> { onDone(made.output.jsonObject, name.trim()); null }
                            is Outcome.Failed -> mergeProblem(made.code)
                            else -> R.string.merge_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) Text(stringResource(R.string.merge_no_layers))
                if (layers.isNotEmpty()) {
                    Text(stringResource(R.string.merge_layer), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l == layer,
                                onClick = { layer = l; problem = null },
                                label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    Text(stringResource(R.string.merge_with), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (w in choices) {
                            FilterChip(
                                selected = w == with,
                                onClick = { picked = w; problem = null },
                                label = { Text(w, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { typedName = it },
                    label = { Text(stringResource(R.string.buffer_layer_name)) },
                    singleLine = true,
                    isError = name.isBlank(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.merge_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
