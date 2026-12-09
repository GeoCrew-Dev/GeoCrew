package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Gradient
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
import org.geocrew.storage.MAX_IDW_POWER
import org.geocrew.storage.MIN_IDW_POWER
import org.geocrew.storage.Workspace

/** The power typed for an interpolation: from [MIN_IDW_POWER] to [MAX_IDW_POWER]; null for anything else. */
fun idwPower(text: String): Double? = Numbers.double(text)?.takeIf { it >= MIN_IDW_POWER && it <= MAX_IDW_POWER }

/** What the user is told when an interpolation failed with [code]. */
fun idwProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NO_FIELD -> R.string.number_no_field
    Workspace.NOT_POINTS -> R.string.sample_no_points
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.idw_nothing
    Workspace.TOO_MANY_POINTS -> R.string.idw_too_many
    else -> R.string.idw_failed
}

/**
 * The values of a field of sample points weighed by inverse distance onto
 * other points (the tool 反距离插值 under 分析): the layer of points to fill
 * in, the layer of samples, its field, the power and the new layer's name.
 * Made with the action layer.idw from what is saved; [onDone] gets the
 * project as it is then and the new layer's name. [samples] are the layers of
 * points with fields.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IdwDialog(
    graph: AppGraph,
    layers: List<String>,
    samples: List<StatLayer>,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var from by remember { mutableStateOf(samples.firstOrNull()) }
    var field by remember { mutableStateOf(samples.firstOrNull()?.fields?.firstOrNull()) }
    var powerText by remember { mutableStateOf("2") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val power = idwPower(powerText)
    val name = typedName ?: stringResource(R.string.idw_name, layer.orEmpty(), field.orEmpty())
    val valid = layer != null && from != null && field != null && power != null && name.isNotBlank() && !running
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
        icon = { Icon(Icons.Rounded.Gradient, null) },
        title = { Text(stringResource(R.string.tool_idw)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val s = from?.name ?: return@make
                    val f = field ?: return@make
                    val p = power ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.IDW,
                            buildJsonObject {
                                put("layer", l)
                                put("samples", s)
                                put("field", f)
                                put("power", p)
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        if (made is Outcome.Done) onDone(made.output.jsonObject, name.trim()) else problem = idwProblem((made as? Outcome.Failed)?.code)
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty() || samples.isEmpty()) {
                    Text(stringResource(R.string.idw_no_layers))
                } else {
                    chips(R.string.idw_layer, layers, layer) { layer = it }
                    chips(R.string.idw_samples, samples.map { it.name }, from?.name) { picked ->
                        if (picked != from?.name) {
                            from = samples.first { it.name == picked }
                            field = from?.fields?.firstOrNull()
                        }
                    }
                    chips(R.string.idw_field, from?.fields.orEmpty(), field) { field = it }
                }
                OutlinedTextField(
                    value = powerText,
                    onValueChange = { powerText = it; problem = null },
                    label = { Text(stringResource(R.string.idw_power)) },
                    singleLine = true,
                    isError = power == null,
                    supportingText = { if (power == null) Text(stringResource(R.string.idw_power_wrong)) },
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
                    stringResource(R.string.idw_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
