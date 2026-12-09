package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Insights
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.MAX_NEIGHBOUR_POINTS
import org.geocrew.storage.Workspace

/** What the user is told when an average nearest neighbour failed with [code]. */
fun nearestNeighbourProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NOT_POINTS -> R.string.sample_no_points
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.neighbour_too_few
    Workspace.TOO_MANY_POINTS -> R.string.neighbour_too_many
    else -> R.string.neighbour_failed
}

/** The sentence for the pattern that layer.nearest_neighbours gave. */
fun neighbourPattern(pattern: String?): Int = when (pattern) {
    "clustered" -> R.string.neighbour_clustered
    "dispersed" -> R.string.neighbour_dispersed
    else -> R.string.neighbour_random
}

/** What layer.nearest_neighbours gave, as label and value rows: distances in metres, the area in square kilometres. */
fun neighbourRows(told: JsonObject): List<Pair<Int, String>> {
    fun number(key: String) = (told[key] as? JsonPrimitive)?.doubleOrNull
    return listOfNotNull(
        number("count")?.let { R.string.neighbour_count to statText(it) },
        number("mean_distance_m")?.let { R.string.neighbour_observed to statText(it) },
        number("expected_m")?.let { R.string.neighbour_expected to statText(it) },
        number("area_m2")?.let { R.string.neighbour_area to statText(it / 1e6) },
        number("ratio")?.let { R.string.neighbour_ratio to statText(it) },
        number("z")?.let { R.string.neighbour_z to statText(it) },
    )
}

/**
 * Whether the points of a layer cluster, keep apart or could lie at random
 * (the tool 最近邻分析 under 分析): pick a layer of points and 计算, and the
 * action layer.nearest_neighbours tells it from what is saved, with the mean
 * distance to the nearest point, the one points at random would have, their
 * ratio and its z score. Changes nothing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NearestNeighbourDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var told by remember { mutableStateOf<JsonObject?>(null) }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Insights, null) },
        title = { Text(stringResource(R.string.tool_nearest_neighbour)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        confirmButton = {
            TextButton(
                enabled = layer != null && !running,
                onClick = work@{
                    val l = layer ?: return@work
                    running = true
                    problem = null
                    told = null
                    scope.launch {
                        val done = graph.invoke(Workspace.NEAREST_NEIGHBOURS, buildJsonObject { put("layer", l) })
                        running = false
                        if (done is Outcome.Done) told = done.output.jsonObject else problem = nearestNeighbourProblem((done as? Outcome.Failed)?.code)
                    }
                },
            ) { Text(stringResource(R.string.neighbour_run)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) {
                    Text(stringResource(R.string.sample_no_points))
                } else {
                    Text(stringResource(R.string.idw_layer), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (item in layers) {
                            FilterChip(
                                selected = item == layer,
                                onClick = { layer = item; problem = null; told = null },
                                label = { Text(item, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }
                told?.let { result ->
                    Text(
                        stringResource(neighbourPattern((result["pattern"] as? JsonPrimitive)?.contentOrNull)),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Column {
                        for ((label, value) in neighbourRows(result)) {
                            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(stringResource(label), Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(value, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
                Text(
                    stringResource(R.string.neighbour_body, MAX_NEIGHBOUR_POINTS),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
