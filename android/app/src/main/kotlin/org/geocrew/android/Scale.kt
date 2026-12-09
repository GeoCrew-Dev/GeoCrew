package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Transform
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
import org.geocrew.storage.MAX_SCALE
import org.geocrew.storage.Workspace

/** How many times as large as typed: from 1/[MAX_SCALE] to [MAX_SCALE]; null for anything else. */
fun scaleFactor(text: String): Double? = Numbers.double(text)?.takeIf { it.isFinite() && it >= 1 / MAX_SCALE && it <= MAX_SCALE }

/** What the user is told when scaling a layer failed with [code]. */
fun scaleProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NO_SCALE -> R.string.scale_one
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.shift_nothing
    else -> R.string.scale_failed
}

/**
 * Scaling a layer (the tool 缩放 under 分析): the layer, how many times as
 * large (below 1 smaller) about the middle of the layer, and the new layer's
 * name. Made with the action layer.scale; [onDone] gets the project as it is
 * then and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScaleDialog(
    graph: AppGraph,
    layers: List<String>,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var typed by remember { mutableStateOf("1") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val factor = scaleFactor(typed)
    val name = typedName ?: stringResource(R.string.scale_name, layer.orEmpty())
    val scales = factor != null && factor != 1.0
    val valid = layer != null && scales && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Transform, null) },
        title = { Text(stringResource(R.string.tool_scale)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val f = factor ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.SCALE,
                            buildJsonObject { put("layer", l); put("factor", f); put("name", name.trim()) },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            is Outcome.Failed -> problem = scaleProblem(made.code)
                            else -> problem = R.string.scale_failed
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
                    OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it; problem = null },
                        label = { Text(stringResource(R.string.scale_factor)) },
                        singleLine = true,
                        isError = factor == null,
                        supportingText = { if (factor == null) Text(stringResource(R.string.scale_wrong)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (factor != null && !scales) Text(stringResource(R.string.scale_one), color = MaterialTheme.colorScheme.error)
                    OutlinedTextField(
                        value = name,
                        onValueChange = { typedName = it },
                        label = { Text(stringResource(R.string.buffer_layer_name)) },
                        singleLine = true,
                        isError = name.isBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.scale_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
