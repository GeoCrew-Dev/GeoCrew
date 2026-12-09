package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.OpenWith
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
import org.geocrew.storage.MAX_SHIFT_METRES
import org.geocrew.storage.Workspace

/** How far to move east or north as typed, in metres: from -[MAX_SHIFT_METRES] to [MAX_SHIFT_METRES]; null for anything else. */
fun shiftMetres(text: String): Double? = Numbers.double(text)?.takeIf { it.isFinite() && kotlin.math.abs(it) <= MAX_SHIFT_METRES }

/** What the user is told when shifting a layer failed with [code]. */
fun shiftProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NO_SHIFT -> R.string.shift_zero
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.shift_nothing
    else -> R.string.shift_failed
}

/**
 * Shifting a layer (the tool 平移 under 分析): the layer, how many metres
 * east and north (below 0 west and south) and the new layer's name. Made
 * with the action layer.shift; [onDone] gets the project as it is then and
 * the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShiftDialog(
    graph: AppGraph,
    layers: List<String>,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var typedEast by remember { mutableStateOf("0") }
    var typedNorth by remember { mutableStateOf("0") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val east = shiftMetres(typedEast)
    val north = shiftMetres(typedNorth)
    val name = typedName ?: stringResource(R.string.shift_name, layer.orEmpty())
    val moves = east != null && north != null && (east != 0.0 || north != 0.0)
    val valid = layer != null && moves && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.OpenWith, null) },
        title = { Text(stringResource(R.string.tool_shift)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val e = east ?: return@make
                    val n = north ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.SHIFT,
                            buildJsonObject { put("layer", l); put("east", e); put("north", n); put("name", name.trim()) },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            is Outcome.Failed -> problem = shiftProblem(made.code)
                            else -> problem = R.string.shift_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) {
                    Text(stringResource(R.string.shift_no_layers))
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l == layer,
                                onClick = { layer = l; problem = null },
                                label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    for ((typed, label) in listOf(typedEast to R.string.shift_east, typedNorth to R.string.shift_north)) {
                        val value = shiftMetres(typed)
                        OutlinedTextField(
                            value = typed,
                            onValueChange = { t -> if (label == R.string.shift_east) typedEast = t else typedNorth = t; problem = null },
                            label = { Text(stringResource(label)) },
                            singleLine = true,
                            isError = value == null,
                            supportingText = { if (value == null) Text(stringResource(R.string.shift_wrong, MAX_SHIFT_METRES.toInt())) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (east == 0.0 && north == 0.0) Text(stringResource(R.string.shift_zero), color = MaterialTheme.colorScheme.error)
                    OutlinedTextField(
                        value = name,
                        onValueChange = { typedName = it },
                        label = { Text(stringResource(R.string.buffer_layer_name)) },
                        singleLine = true,
                        isError = name.isBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.shift_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
