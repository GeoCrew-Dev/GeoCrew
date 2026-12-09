package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.TableRows
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.MAX_SPLIT
import org.geocrew.storage.Workspace

/** What the user is told when splitting failed with [code]. */
fun splitProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.buffer_unsaved
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.split_nothing
    Workspace.TOO_MANY_VALUES -> R.string.split_too_many
    else -> R.string.split_failed
}

/** How many layers a split made, from what the action layer.split gave. */
fun splitCount(output: JsonObject): Int = (output["made"] as? JsonArray)?.size ?: 0

/**
 * A layer split into a layer for each value of a field (the tool 按字段拆分
 * under 分析): the layer and the field, made with the action layer.split from
 * what is saved, the empty values' layer named in the app's language;
 * [onDone] gets the project as it is then and how many layers were made.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SplitDialog(graph: AppGraph, layers: List<StatLayer>, onDismiss: () -> Unit, onDone: (about: JsonObject, made: Int) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var field by remember { mutableStateOf(layers.firstOrNull()?.fields?.firstOrNull()) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val valid = layer != null && field != null && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.TableRows, null) },
        title = { Text(stringResource(R.string.tool_split)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer?.name ?: return@make
                    val f = field ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.SPLIT,
                            buildJsonObject { put("layer", l); put("field", f); put("language", AppLanguage.speaking(context)) },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> made.output.jsonObject.let { onDone(it, splitCount(it)) }
                            is Outcome.Failed -> problem = splitProblem(made.code)
                            else -> problem = R.string.split_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) Text(stringResource(R.string.stats_no_layers))
                if (layers.isNotEmpty()) {
                    Text(stringResource(R.string.stats_layer), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l.name == layer?.name,
                                onClick = {
                                    if (l.name != layer?.name) {
                                        layer = l
                                        field = l.fields.firstOrNull()
                                        problem = null
                                    }
                                },
                                label = { Text(l.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    Text(stringResource(R.string.split_field), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (f in layer?.fields.orEmpty()) {
                            FilterChip(
                                selected = f == field,
                                onClick = { field = f; problem = null },
                                label = { Text(f, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.split_body, MAX_SPLIT),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let {
                    val said = if (it == R.string.split_too_many) stringResource(it, MAX_SPLIT) else stringResource(it)
                    Text(said, color = MaterialTheme.colorScheme.error)
                }
            }
        },
    )
}
