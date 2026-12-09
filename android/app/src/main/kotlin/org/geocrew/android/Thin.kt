package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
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
import org.geocrew.storage.MAX_THIN_METRES
import org.geocrew.storage.Workspace

/** How far apart the points kept must lie, as typed, in metres: more than 0, at most [MAX_THIN_METRES]; null for anything else. */
fun thinMetres(text: String): Double? = Numbers.double(text)?.takeIf { it > 0 && it <= MAX_THIN_METRES }

/** What the user is told when thinning points failed with [code]. */
fun thinProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.thin_nothing
    Workspace.NO_FIELD -> R.string.join_fields_no_field
    else -> R.string.thin_failed
}

/**
 * Thinning points (the tool 点抽稀 under 分析): the point layer, how far
 * apart the points kept must lie, a field whose values are thinned each on
 * its own (or none) and the new layer's name. Made with the
 * action layer.thin; [onDone] gets the project as it is then and the new
 * layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThinDialog(
    graph: AppGraph,
    layers: List<StatLayer>,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var apart by remember { mutableStateOf("5") }
    var by by remember { mutableStateOf<String?>(null) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val metres = thinMetres(apart)
    val name = typedName ?: stringResource(R.string.thin_name, layer?.name.orEmpty())
    val valid = layer != null && metres != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.DeleteSweep, null) },
        title = { Text(stringResource(R.string.tool_thin)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer?.name ?: return@make
                    val m = metres ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.THIN,
                            buildJsonObject {
                                put("layer", l)
                                put("metres", m)
                                put("name", name.trim())
                                by?.let { put("by", it) }
                            },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            is Outcome.Failed -> problem = thinProblem(made.code)
                            else -> problem = R.string.thin_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) {
                    Text(stringResource(R.string.thin_no_layers))
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l == layer,
                                onClick = { layer = l; by = null; problem = null },
                                label = { Text(l.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    if (layer?.fields.orEmpty().isNotEmpty()) {
                        Text(stringResource(R.string.thin_by), style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = by == null, onClick = { by = null; problem = null }, label = { Text(stringResource(R.string.thin_together)) })
                            for (f in layer?.fields.orEmpty()) {
                                FilterChip(
                                    selected = f == by,
                                    onClick = { by = f; problem = null },
                                    label = { Text(f, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = apart,
                        onValueChange = { apart = it; problem = null },
                        label = { Text(stringResource(R.string.thin_metres)) },
                        singleLine = true,
                        isError = metres == null,
                        supportingText = { if (metres == null) Text(stringResource(R.string.thin_metres_wrong, MAX_THIN_METRES.toInt())) },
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
                        stringResource(R.string.thin_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
