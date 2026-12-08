package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Straighten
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

/** What the user is told when measuring the lines in areas failed with [code]. */
fun lineLengthProblem(code: String): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.count_points_no_area
    else -> R.string.line_length_failed
}

/**
 * How many metres of the lines of one layer lie in each area of another (the
 * tool 按面算线长 under 分析): the layer of areas, the layer of lines and the
 * new layer's name, named after the areas until the user types their own.
 * Made with the action layer.line_length from what is saved, its field named
 * in the app's language; [onDone] gets the project as it is then and the new
 * layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LineLengthDialog(
    graph: AppGraph,
    areas: List<String>,
    lines: List<String>,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var area by remember { mutableStateOf(areas.firstOrNull()) }
    var measured by remember { mutableStateOf(lines.firstOrNull()) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val name = typedName ?: stringResource(R.string.line_length_name, area.orEmpty())
    val valid = area != null && measured != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Straighten, null) },
        title = { Text(stringResource(R.string.tool_line_length)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val a = area ?: return@make
                    val m = measured ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.LINE_LENGTH,
                            buildJsonObject { put("layer", a); put("lines", m); put("name", name.trim()); put("language", AppLanguage.speaking(context)) },
                        )
                        running = false
                        problem = when (made) {
                            is Outcome.Done -> { onDone(made.output.jsonObject, name.trim()); null }
                            is Outcome.Failed -> lineLengthProblem(made.code)
                            else -> R.string.line_length_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (areas.isEmpty() || lines.isEmpty()) {
                    Text(stringResource(R.string.line_length_no_layers))
                } else {
                    Text(stringResource(R.string.count_points_areas), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in areas) {
                            FilterChip(
                                selected = l == area,
                                onClick = { area = l; problem = null },
                                label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    Text(stringResource(R.string.line_length_lines), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in lines) {
                            FilterChip(
                                selected = l == measured,
                                onClick = { measured = l; problem = null },
                                label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                    stringResource(R.string.line_length_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
