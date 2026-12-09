package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddLocation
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

/** The field of [fields] a bearing to move towards is most likely in: one named like 方位 or bearing, else a strike's or dip direction's ([bearingField]). */
fun movedBearingField(fields: List<String>): String? =
    fields.firstOrNull { f -> listOf("方位", "bearing", "azimuth").any { it in f.lowercase() } } ?: bearingField(fields)

/** The field of [fields] a distance is most likely in: one named like 距离 or distance; null when none is. */
fun movedDistanceField(fields: List<String>): String? =
    fields.firstOrNull { f -> listOf("距", "distance").any { it in f.lowercase() } }

/** What the user is told when placing points by bearing and distance failed with [code]. */
fun bearingPointProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NO_FIELD -> R.string.bearing_no_field
    Workspace.NOT_POINTS -> R.string.nearest_no_points
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.moved_nothing
    else -> R.string.moved_failed
}

/**
 * Points placed from points by a bearing and a distance (the tool 按方位距离推点
 * under 分析): a layer of points, the fields its bearings and distances are
 * in, and the new layer's name. Made with the action layer.bearing_points;
 * [onDone] gets the project as it is then and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BearingPointsDialog(graph: AppGraph, layers: List<StatLayer>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var bearing by remember { mutableStateOf(layers.firstOrNull()?.let { movedBearingField(it.fields) }) }
    var distance by remember { mutableStateOf(layers.firstOrNull()?.let { movedDistanceField(it.fields) }) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val name = typedName ?: stringResource(R.string.moved_name, layer?.name.orEmpty())
    val valid = layer != null && bearing != null && distance != null && name.isNotBlank() && !running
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
        icon = { Icon(Icons.Rounded.AddLocation, null) },
        title = { Text(stringResource(R.string.tool_bearing_points)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer?.name ?: return@make
                    val b = bearing ?: return@make
                    val d = distance ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.BEARING_POINTS,
                            buildJsonObject {
                                put("layer", l)
                                put("bearing", b)
                                put("distance", d)
                                put("name", name.trim())
                            },
                        )
                        running = false
                        if (made is Outcome.Done) onDone(made.output.jsonObject, name.trim()) else problem = bearingPointProblem((made as? Outcome.Failed)?.code)
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) {
                    Text(stringResource(R.string.bearing_no_layers))
                } else {
                    chips(R.string.bearing_from, layers.map { it.name }, layer?.name) { picked ->
                        if (picked != layer?.name) {
                            layer = layers.first { it.name == picked }
                            bearing = layer?.let { movedBearingField(it.fields) }
                            distance = layer?.let { movedDistanceField(it.fields) }
                        }
                    }
                    chips(R.string.moved_bearing, layer?.fields.orEmpty(), bearing) { bearing = it }
                    chips(R.string.moved_distance, layer?.fields.orEmpty(), distance) { distance = it }
                    OutlinedTextField(
                        value = name,
                        onValueChange = { typedName = it },
                        label = { Text(stringResource(R.string.buffer_layer_name)) },
                        singleLine = true,
                        isError = name.isBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.moved_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
