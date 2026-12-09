package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PieChart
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
import androidx.compose.ui.platform.LocalContext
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

/** What the user is told when a Thiessen mean failed with [code]. */
fun thiessenMeanProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NO_FIELD -> R.string.number_no_field
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.idw_nothing
    Workspace.TOO_MANY_POINTS -> R.string.thiessen_mean_too_many
    else -> R.string.thiessen_mean_failed
}

/**
 * The mean of a field of sample points in each area, weighed by their
 * Thiessen polygons (the tool 面积加权平均 under 分析): the layer of areas,
 * the layer of samples, its field and the new layer's name. Made with the
 * action layer.thiessen_mean from what is saved; [onDone] gets the project as
 * it is then and the new layer's name. [samples] are the layers of points
 * with fields.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThiessenMeanDialog(
    graph: AppGraph,
    areas: List<String>,
    samples: List<StatLayer>,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(areas.firstOrNull()) }
    var from by remember { mutableStateOf(samples.firstOrNull()) }
    var field by remember { mutableStateOf(samples.firstOrNull()?.fields?.firstOrNull()) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val name = typedName ?: stringResource(R.string.thiessen_mean_name, layer.orEmpty(), field.orEmpty())
    val valid = layer != null && from != null && field != null && name.isNotBlank() && !running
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
        icon = { Icon(Icons.Rounded.PieChart, null) },
        title = { Text(stringResource(R.string.tool_thiessen_mean)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val s = from?.name ?: return@make
                    val f = field ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.THIESSEN_MEAN,
                            buildJsonObject {
                                put("layer", l)
                                put("samples", s)
                                put("field", f)
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        if (made is Outcome.Done) onDone(made.output.jsonObject, name.trim()) else problem = thiessenMeanProblem((made as? Outcome.Failed)?.code)
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (areas.isEmpty() || samples.isEmpty()) {
                    Text(stringResource(R.string.thiessen_mean_no_layers))
                } else {
                    chips(R.string.count_points_areas, areas, layer) { layer = it }
                    chips(R.string.idw_samples, samples.map { it.name }, from?.name) { picked ->
                        if (picked != from?.name) {
                            from = samples.first { it.name == picked }
                            field = from?.fields?.firstOrNull()
                        }
                    }
                    chips(R.string.idw_field, from?.fields.orEmpty(), field) { field = it }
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
                    stringResource(R.string.thiessen_mean_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
