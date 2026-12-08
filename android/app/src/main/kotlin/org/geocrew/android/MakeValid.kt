package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Healing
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

/**
 * A layer's lines and areas made valid (the tool 修复几何 under 分析): the
 * layer and the new layer's name, named after the layer until the user types
 * their own. Made with the action layer.make_valid from what is saved;
 * [onDone] gets the project as it is then and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MakeValidDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val named = stringResource(R.string.valid_name, layer.orEmpty())
    val name = typedName ?: named
    val valid = layer != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Healing, null) },
        title = { Text(stringResource(R.string.tool_make_valid)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(Workspace.MAKE_VALID, buildJsonObject { put("layer", l); put("name", name.trim()) })
                        running = false
                        when {
                            made is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            made is Outcome.Failed && made.code == "unsaved" -> problem = R.string.buffer_unsaved
                            made is Outcome.Failed && made.code == Workspace.NOTHING_TO_SIMPLIFY -> problem = R.string.simplify_nothing
                            else -> problem = R.string.valid_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) Text(stringResource(R.string.simplify_no_layers))
                if (layers.isNotEmpty()) Text(stringResource(R.string.stats_layer), style = MaterialTheme.typography.labelLarge)
                if (layers.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (l in layers) {
                        FilterChip(
                            selected = l == layer,
                            onClick = { layer = l; problem = null },
                            label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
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
                    stringResource(R.string.valid_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
