package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HorizontalSplit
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
import org.geocrew.core.project.Numbers
import org.geocrew.storage.MAX_CUT_METRES
import org.geocrew.storage.Workspace

/** How near a point must lie to a line to cut it, as typed, in metres: 0 to [MAX_CUT_METRES]; null for anything else. */
fun cutMetres(text: String): Double? = Numbers.double(text)?.takeIf { it >= 0 && it <= MAX_CUT_METRES }

/** What the user is told when cutting lines at points failed with [code]. */
fun cutProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.crossings_unsaved
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.cut_nothing
    Workspace.NO_CUT -> R.string.cut_none
    else -> R.string.cut_failed
}

/**
 * Cutting lines at points (the tool 按点打断线 under 分析): the layer of
 * lines, the layer of points to cut them at, how near a point must lie to a
 * line, and the new layer's name. Made with the action layer.cut_at_points,
 * its field named in the app's language; [onDone] gets the project as it is
 * then and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CutDialog(
    graph: AppGraph,
    lines: List<String>,
    points: List<String>,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(lines.firstOrNull()) }
    var at by remember { mutableStateOf(points.firstOrNull()) }
    var near by remember { mutableStateOf("1") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val metres = cutMetres(near)
    val name = typedName ?: stringResource(R.string.cut_name, layer.orEmpty())
    val valid = layer != null && at != null && metres != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.HorizontalSplit, null) },
        title = { Text(stringResource(R.string.tool_cut)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val a = at ?: return@make
                    val m = metres ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.CUT_AT_POINTS,
                            buildJsonObject {
                                put("layer", l)
                                put("at", a)
                                put("metres", m)
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            is Outcome.Failed -> problem = cutProblem(made.code)
                            else -> problem = R.string.cut_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (lines.isEmpty() || points.isEmpty()) {
                    Text(stringResource(R.string.cut_no_layers))
                } else {
                    Text(stringResource(R.string.cut_lines), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in lines) {
                            FilterChip(
                                selected = l == layer,
                                onClick = { layer = l; problem = null },
                                label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    Text(stringResource(R.string.cut_points), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in points) {
                            FilterChip(
                                selected = l == at,
                                onClick = { at = l; problem = null },
                                label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = near,
                        onValueChange = { near = it; problem = null },
                        label = { Text(stringResource(R.string.cut_metres)) },
                        singleLine = true,
                        isError = metres == null,
                        supportingText = { if (metres == null) Text(stringResource(R.string.cut_metres_wrong, MAX_CUT_METRES.toInt())) },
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
                        stringResource(R.string.cut_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
