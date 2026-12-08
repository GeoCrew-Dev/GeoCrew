package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LinearScale
import androidx.compose.material.icons.rounded.Timeline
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
import org.geocrew.core.project.Numbers
import org.geocrew.storage.MAX_SIMPLIFY_METRES
import org.geocrew.storage.Workspace

/** A simplifying tolerance as typed, in metres: more than 0 and at most [MAX_SIMPLIFY_METRES]; null for anything else. */
fun simplifyMetres(text: String): Double? = Numbers.double(text)?.takeIf { it > 0 && it <= MAX_SIMPLIFY_METRES }

/**
 * A layer's lines or areas with fewer vertices (the tool 简化 under 分析): the
 * layer, the tolerance in metres and the new layer's name, named after the two
 * until the user types their own. Made with the action layer.simplify from
 * what is saved; [onDone] gets the project as it is then and the new layer's name.
 * With [densify], the opposite (the tool 加密折点): vertices added so that no
 * segment is longer than the length given, with layer.densify. For a layer
 * among [areas], simplifying can keep the areas fitting together (together).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SimplifyDialog(
    graph: AppGraph,
    layers: List<String>,
    onDismiss: () -> Unit,
    densify: Boolean = false,
    areas: Set<String> = emptySet(),
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var distance by remember { mutableStateOf(if (densify) "100" else "5") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var together by remember { mutableStateOf(false) }
    val canTogether = !densify && layer in areas
    val metres = simplifyMetres(distance)
    val named = stringResource(if (densify) R.string.densify_name else R.string.simplify_name, layer.orEmpty(), metres?.let(::metresText) ?: distance.trim())
    val name = typedName ?: named
    val valid = layer != null && metres != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(if (densify) Icons.Rounded.LinearScale else Icons.Rounded.Timeline, null) },
        title = { Text(stringResource(if (densify) R.string.tool_densify else R.string.tool_simplify)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val m = metres ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            if (densify) Workspace.DENSIFY else Workspace.SIMPLIFY,
                            buildJsonObject {
                                put("layer", l)
                                put("metres", m)
                                put("name", name.trim())
                                if (canTogether && together) put("together", true)
                            },
                        )
                        running = false
                        when {
                            made is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            made is Outcome.Failed && made.code == "unsaved" -> problem = R.string.buffer_unsaved
                            made is Outcome.Failed && made.code == Workspace.ONLY_POINTS -> problem = if (densify) R.string.densify_points else R.string.simplify_points
                            made is Outcome.Failed && made.code == Workspace.NOTHING_TO_SIMPLIFY -> problem = R.string.simplify_nothing
                            else -> problem = if (densify) R.string.densify_failed else R.string.simplify_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) Text(stringResource(R.string.simplify_no_layers))
                if (layers.isNotEmpty()) Text(stringResource(R.string.stats_layer), style = MaterialTheme.typography.labelLarge)
                if (layers.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (l in layers) {
                        FilterChip(
                            selected = l == layer,
                            onClick = { layer = l; problem = null },
                            label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
                OutlinedTextField(
                    value = distance,
                    onValueChange = { distance = it; problem = null },
                    label = { Text(stringResource(if (densify) R.string.densify_length else R.string.simplify_tolerance)) },
                    singleLine = true,
                    isError = metres == null,
                    supportingText = { if (metres == null) Text(stringResource(R.string.simplify_tolerance_wrong, MAX_SIMPLIFY_METRES.toInt())) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (canTogether) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.simplify_together), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.simplify_together_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = together, onCheckedChange = { together = it; problem = null })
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
                    stringResource(if (densify) R.string.densify_body else R.string.simplify_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
