package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Radar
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
import org.geocrew.storage.MAX_BUFFER_METRES
import org.geocrew.storage.Workspace

/**
 * The distance within which to keep points that [text] gives: null when it
 * is empty (keep them all), NaN when it is not a number more than 0 and at
 * most [MAX_BUFFER_METRES].
 */
fun nearestWithin(text: String): Double? =
    if (text.isBlank()) null else Numbers.double(text)?.takeIf { it > 0 && it <= MAX_BUFFER_METRES } ?: Double.NaN

/** What the user is told when measuring to the nearest failed with [code]. */
fun nearestProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NONE_WITHIN -> R.string.nearest_none_within
    Workspace.OUT_OF_RANGE -> R.string.nearest_bad_within
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.nearest_no_points
    Workspace.NO_AREA -> R.string.nearest_nothing_to
    else -> R.string.nearest_failed
}

/**
 * How far each point of a layer is from the nearest feature of another (the
 * tool 最近距离 under 分析): the layer of points, the layer to measure to and,
 * if wanted, a field of it to bring along, a distance to keep only the
 * points within (or all of them), and the new layer's name. Made
 * with the action layer.nearest, its fields named in the app's language;
 * [onDone] gets the project as it is then and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NearestDialog(
    graph: AppGraph,
    points: List<String>,
    targets: List<StatLayer>,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(points.firstOrNull()) }
    var to by remember { mutableStateOf(targets.firstOrNull { it.name != layer } ?: targets.firstOrNull()) }
    var field by remember { mutableStateOf<String?>(null) }
    var lines by remember { mutableStateOf(false) }
    var withinText by remember { mutableStateOf("") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val name = typedName ?: stringResource(if (lines) R.string.nearest_lines_name else R.string.nearest_name, layer.orEmpty())
    val within = nearestWithin(withinText)
    val withinWrong = within?.isNaN() == true
    val valid = layer != null && to != null && name.isNotBlank() && !running && !withinWrong
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Radar, null) },
        title = { Text(stringResource(R.string.tool_nearest)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val t = to?.name ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.NEAREST,
                            buildJsonObject {
                                put("layer", l)
                                put("to", t)
                                field?.let { put("field", it) }
                                if (lines) put("lines", true)
                                within?.let { put("within", it) }
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            is Outcome.Failed -> problem = nearestProblem(made.code)
                            else -> problem = R.string.nearest_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (points.isEmpty() || targets.isEmpty()) {
                    Text(stringResource(R.string.nearest_no_layers))
                } else {
                    Text(stringResource(R.string.nearest_from), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in points) {
                            FilterChip(
                                selected = l == layer,
                                onClick = { layer = l; problem = null },
                                label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    Text(stringResource(R.string.nearest_to), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (t in targets) {
                            FilterChip(
                                selected = t.name == to?.name,
                                onClick = {
                                    if (t.name != to?.name) {
                                        to = t
                                        field = null
                                        problem = null
                                    }
                                },
                                label = { Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    Text(stringResource(R.string.nearest_field), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = field == null, onClick = { field = null }, label = { Text(stringResource(R.string.nearest_no_field)) })
                        for (f in to?.fields.orEmpty()) {
                            FilterChip(
                                selected = f == field,
                                onClick = { field = f },
                                label = { Text(f, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.nearest_lines), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.nearest_lines_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = lines, onCheckedChange = { lines = it; problem = null })
                    }
                    OutlinedTextField(
                        value = withinText,
                        onValueChange = { withinText = it; problem = null },
                        label = { Text(stringResource(R.string.nearest_within)) },
                        placeholder = { Text(stringResource(R.string.nearest_within_all)) },
                        singleLine = true,
                        isError = withinWrong,
                        supportingText = if (withinWrong) {
                            { Text(stringResource(R.string.nearest_bad_within)) }
                        } else {
                            null
                        },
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
                        stringResource(R.string.nearest_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
