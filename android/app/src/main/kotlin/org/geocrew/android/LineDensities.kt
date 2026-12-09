package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MultilineChart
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.MAX_BUFFER_METRES
import org.geocrew.storage.Workspace

/** What the user is told when a line density failed with [code]. */
fun lineDensityProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NOT_POINTS -> R.string.sample_no_points
    Workspace.NOT_LINES -> R.string.line_density_no_lines
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.line_density_nothing
    Workspace.TOO_MANY_POINTS -> R.string.idw_too_many
    else -> R.string.line_density_failed
}

/**
 * How many kilometres of lines lie round each point of a layer, per square
 * kilometre (the tool 线密度 under 分析): the layer of points to fill in, the
 * layer of lines measured, the radius in metres and the new layer's name.
 * Made with the action layer.line_density from what is saved; [onDone] gets
 * the project as it is then and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LineDensityDialog(graph: AppGraph, points: List<String>, lines: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(points.firstOrNull()) }
    var measured by remember { mutableStateOf(lines.firstOrNull()) }
    var radius by remember { mutableStateOf("1000") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val metres = kernelMetres(radius)
    val name = typedName ?: stringResource(R.string.line_density_name, layer.orEmpty())
    val valid = layer != null && measured != null && metres != null && name.isNotBlank() && !running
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
        icon = { Icon(Icons.Rounded.MultilineChart, null) },
        title = { Text(stringResource(R.string.tool_line_density)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val m = measured ?: return@make
                    val r = metres ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.LINE_DENSITY,
                            buildJsonObject {
                                put("layer", l)
                                put("lines", m)
                                put("metres", r)
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        if (made is Outcome.Done) onDone(made.output.jsonObject, name.trim()) else problem = lineDensityProblem((made as? Outcome.Failed)?.code)
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (points.isEmpty()) Text(stringResource(R.string.sample_no_points)) else chips(R.string.line_density_points, points, layer) { layer = it }
                if (lines.isEmpty()) Text(stringResource(R.string.line_density_no_lines)) else chips(R.string.line_density_lines, lines, measured) { measured = it }
                OutlinedTextField(
                    value = radius,
                    onValueChange = { radius = it; problem = null },
                    label = { Text(stringResource(R.string.relief_metres)) },
                    singleLine = true,
                    isError = metres == null,
                    supportingText = { if (metres == null) Text(stringResource(R.string.kernel_metres_wrong, MAX_BUFFER_METRES.toInt())) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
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
                    stringResource(R.string.line_density_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
