package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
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

/** What the user is told when joining points failed with [code]. */
fun pointLinesProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.buffer_unsaved
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.point_lines_nothing
    else -> R.string.point_lines_failed
}

/**
 * Points joined into lines (the tool 点连成线 under 分析): the layer of
 * points, the field they go in order of (or the order they were added) and
 * the field that says which line each is on (or one line for all), made with
 * the action layer.point_lines from what is saved, its count field named in
 * the app's language.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PointLinesDialog(graph: AppGraph, layers: List<StatLayer>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var order by remember { mutableStateOf<String?>(null) }
    var by by remember { mutableStateOf<String?>(null) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val defaultName = stringResource(R.string.point_lines_name, layer?.name.orEmpty())
    val name = typedName ?: defaultName
    val valid = layer != null && name.isNotBlank() && !running
    // A row of chips: the first says what happens with no field, then the layer's fields.
    @Composable
    fun FieldChips(label: Int, none: Int, chosen: String?, onChoose: (String?) -> Unit) {
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = chosen == null, onClick = { onChoose(null) }, label = { Text(stringResource(none)) })
            for (f in layer?.fields.orEmpty()) {
                FilterChip(
                    selected = f == chosen,
                    onClick = { onChoose(f) },
                    label = { Text(f, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
    }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.AutoMirrored.Rounded.ShowChart, null) },
        title = { Text(stringResource(R.string.tool_point_lines)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer?.name ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.POINT_LINES,
                            buildJsonObject {
                                put("layer", l)
                                order?.let { put("order", it) }
                                by?.let { put("by", it) }
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            is Outcome.Failed -> problem = pointLinesProblem(made.code)
                            else -> problem = R.string.point_lines_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) Text(stringResource(R.string.point_lines_no_layers))
                if (layers.isNotEmpty()) {
                    Text(stringResource(R.string.stats_layer), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l.name == layer?.name,
                                onClick = {
                                    if (l.name != layer?.name) {
                                        layer = l
                                        order = null
                                        by = null
                                        problem = null
                                    }
                                },
                                label = { Text(l.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    FieldChips(R.string.point_lines_order, R.string.point_lines_added, order) { order = it; problem = null }
                    FieldChips(R.string.point_lines_by, R.string.point_lines_one, by) { by = it; problem = null }
                    OutlinedTextField(
                        value = name,
                        onValueChange = { typedName = it },
                        label = { Text(stringResource(R.string.buffer_layer_name)) },
                        singleLine = true,
                        isError = name.isBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.point_lines_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
