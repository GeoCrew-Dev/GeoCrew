package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WhereToVote
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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

/** What the user is told when joining fields by location failed with [code]. */
fun locationJoinProblem(code: String): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NOT_POINTS, Workspace.NOT_AREAS -> R.string.count_points_no_layers
    Workspace.NO_MATCH -> R.string.join_location_none_inside
    else -> R.string.join_location_failed
}

/**
 * The values of the area each point lies in joined to a layer of points (the
 * tool 按位置连接 under 分析): the layer of points, the layer of areas and the
 * new layer's name, named after the points until the user types their own.
 * Made with the action layer.join_location from what is saved; [onDone] gets
 * the project as it is then and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocationJoinDialog(
    graph: AppGraph,
    points: List<String>,
    areas: List<String>,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(points.firstOrNull()) }
    var area by remember { mutableStateOf(areas.firstOrNull()) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var matchedOnly by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val name = typedName ?: stringResource(R.string.join_location_name, layer.orEmpty())
    val valid = layer != null && area != null && name.isNotBlank() && !running
    @Composable
    fun chips(label: Int, items: List<String>, chosen: String?, onPick: (String) -> Unit) {
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (item in items) {
                FilterChip(
                    selected = item == chosen,
                    onClick = { onPick(item); problem = null },
                    label = { Text(item, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
    }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.WhereToVote, null) },
        title = { Text(stringResource(R.string.tool_join_location)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val a = area ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.JOIN_LOCATION,
                            buildJsonObject {
                                put("layer", l)
                                put("areas", a)
                                put("name", name.trim())
                                if (matchedOnly) put("matched_only", true)
                            },
                        )
                        running = false
                        problem = when (made) {
                            is Outcome.Done -> { onDone(made.output.jsonObject, name.trim()); null }
                            is Outcome.Failed -> locationJoinProblem(made.code)
                            else -> R.string.join_location_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (points.isEmpty() || areas.isEmpty()) {
                    Text(stringResource(R.string.count_points_no_layers))
                } else {
                    chips(R.string.join_location_points, points, layer) { layer = it }
                    chips(R.string.join_location_areas, areas, area) { area = it }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.join_location_inside_only), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = matchedOnly, onCheckedChange = { matchedOnly = it; problem = null })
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
                    stringResource(R.string.join_location_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
