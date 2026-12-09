package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Category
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

/** What the user is told when counting points by a field failed with [code]. */
fun countByProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NO_FIELD -> R.string.number_no_field
    Workspace.TOO_MANY_VALUES -> R.string.count_by_too_many
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.count_by_nothing
    else -> R.string.count_by_failed
}

/**
 * How many points of each value of a field lie in each area (the tool 分类计数
 * under 分析): the layer of areas, the layer of points, its field and the new
 * layer's name. Made with the action layer.count_by from what is saved;
 * [onDone] gets the project as it is then and the new layer's name. [points]
 * are the layers of points with fields.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CountByDialog(
    graph: AppGraph,
    areas: List<String>,
    points: List<StatLayer>,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var area by remember { mutableStateOf(areas.firstOrNull()) }
    var counted by remember { mutableStateOf(points.firstOrNull()) }
    var field by remember { mutableStateOf(points.firstOrNull()?.fields?.firstOrNull()) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val name = typedName ?: stringResource(R.string.count_by_name, area.orEmpty(), field.orEmpty())
    val valid = area != null && counted != null && field != null && name.isNotBlank() && !running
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
        icon = { Icon(Icons.Rounded.Category, null) },
        title = { Text(stringResource(R.string.tool_count_by)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val a = area ?: return@make
                    val p = counted?.name ?: return@make
                    val f = field ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.COUNT_BY,
                            buildJsonObject {
                                put("layer", a)
                                put("points", p)
                                put("field", f)
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        if (made is Outcome.Done) onDone(made.output.jsonObject, name.trim()) else problem = countByProblem((made as? Outcome.Failed)?.code)
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (areas.isEmpty() || points.isEmpty()) {
                    Text(stringResource(R.string.count_by_no_layers))
                } else {
                    chips(R.string.count_points_areas, areas, area) { area = it }
                    chips(R.string.count_points_points, points.map { it.name }, counted?.name) { picked ->
                        if (picked != counted?.name) {
                            counted = points.first { it.name == picked }
                            field = counted?.fields?.firstOrNull()
                        }
                    }
                    chips(R.string.count_by_field, counted?.fields.orEmpty(), field) { field = it }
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
                    stringResource(R.string.count_by_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
