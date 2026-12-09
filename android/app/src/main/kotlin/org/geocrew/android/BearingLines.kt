package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NorthEast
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.Attitudes
import org.geocrew.core.project.Numbers
import org.geocrew.storage.MAX_BUFFER_METRES
import org.geocrew.storage.Workspace

/** The length of a bearing line typed as [text]: above 0 and at most [MAX_BUFFER_METRES], or null. */
fun bearingMetres(text: String): Double? = Numbers.double(text)?.takeIf { it >= 0.01 && it <= MAX_BUFFER_METRES }

/** The field of [fields] a bearing is most likely in: a strike's, then a dip direction's, by name; null when none is. */
fun bearingField(fields: List<String>): String? =
    fields.firstOrNull { it.trim().lowercase() in Attitudes.STRIKE_NAMES }
        ?: fields.firstOrNull { it.trim().lowercase() in Attitudes.DIP_DIRECTION_NAMES }

/** What the user is told when the bearing lines failed with [code]. */
fun bearingProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NO_FIELD -> R.string.bearing_no_field
    Workspace.NOT_POINTS, Workspace.NOTHING_TO_SIMPLIFY -> R.string.nearest_no_points
    else -> R.string.bearing_failed
}

/**
 * Lines from points towards a bearing (the tool 方位线 under 分析): a layer of
 * points, the field its bearings are in, how long the lines are, whether they
 * are centred on the points, and the new layer's name. Made with the action
 * layer.bearing_lines; [onDone] gets the project as it is then and the new
 * layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BearingDialog(graph: AppGraph, layers: List<StatLayer>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var field by remember { mutableStateOf(layers.firstOrNull()?.let { bearingField(it.fields) }) }
    var length by remember { mutableStateOf("50") }
    var both by remember { mutableStateOf(false) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val metres = bearingMetres(length)
    val name = typedName ?: stringResource(R.string.bearing_name, layer?.name.orEmpty())
    val valid = layer != null && field != null && metres != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.NorthEast, null) },
        title = { Text(stringResource(R.string.tool_bearing_lines)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer?.name ?: return@make
                    val f = field ?: return@make
                    val m = metres ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.BEARING_LINES,
                            buildJsonObject {
                                put("layer", l)
                                put("field", f)
                                put("metres", m)
                                if (both) put("both", true)
                                put("name", name.trim())
                            },
                        )
                        running = false
                        if (made is Outcome.Done) onDone(made.output.jsonObject, name.trim()) else problem = bearingProblem((made as? Outcome.Failed)?.code)
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) {
                    Text(stringResource(R.string.bearing_no_layers))
                } else {
                    Text(stringResource(R.string.bearing_from), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l.name == layer?.name,
                                onClick = {
                                    if (l.name != layer?.name) {
                                        layer = l
                                        field = bearingField(l.fields)
                                        problem = null
                                    }
                                },
                                label = { Text(l.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    Text(stringResource(R.string.bearing_field), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (f in layer?.fields.orEmpty()) {
                            FilterChip(
                                selected = f == field,
                                onClick = { field = f; problem = null },
                                label = { Text(f, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = length,
                        onValueChange = { length = it; problem = null },
                        label = { Text(stringResource(R.string.bearing_metres)) },
                        singleLine = true,
                        isError = metres == null,
                        supportingText = { if (metres == null) Text(stringResource(R.string.bearing_metres_wrong, MAX_BUFFER_METRES.toInt())) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.bearing_both), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.bearing_both_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = both, onCheckedChange = { both = it })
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
                        stringResource(R.string.bearing_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
