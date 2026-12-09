package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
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
import org.geocrew.storage.MAX_ALONG_POINTS
import org.geocrew.storage.MAX_BUFFER_METRES
import org.geocrew.storage.Workspace

/** The distance between points along lines as typed, in metres: at least 1 and at most [MAX_BUFFER_METRES]; null for anything else. */
fun alongMetres(text: String): Double? = Numbers.double(text)?.takeIf { it >= 1 && it <= MAX_BUFFER_METRES }

/** What the user is told when putting points along lines failed with [code]. */
fun alongProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.buffer_unsaved
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.simplify_nothing
    Workspace.ONLY_POINTS -> R.string.simplify_no_layers
    Workspace.TOO_MANY_POINTS -> R.string.along_too_many
    else -> R.string.along_failed
}

/**
 * Points along lines (the tool 沿线等距点 under 分析): the layer of lines or
 * areas, how many metres apart, and the new layer's name. Made with the action
 * layer.along, its field named in the app's language; [onDone] gets the
 * project as it is then and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlongDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var every by remember { mutableStateOf("50") }
    var withEnd by remember { mutableStateOf(false) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val metres = alongMetres(every)
    val name = typedName ?: stringResource(R.string.along_name, layer.orEmpty())
    val valid = layer != null && metres != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.MoreHoriz, null) },
        title = { Text(stringResource(R.string.tool_along)) },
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
                            Workspace.ALONG,
                            buildJsonObject {
                                put("layer", l)
                                put("metres", m)
                                if (withEnd) put("end", true)
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            is Outcome.Failed -> problem = alongProblem(made.code)
                            else -> problem = R.string.along_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) {
                    Text(stringResource(R.string.simplify_no_layers))
                } else {
                    Text(stringResource(R.string.along_from), style = MaterialTheme.typography.labelLarge)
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
                        value = every,
                        onValueChange = { every = it; problem = null },
                        label = { Text(stringResource(R.string.along_every)) },
                        singleLine = true,
                        isError = metres == null,
                        supportingText = { if (metres == null) Text(stringResource(R.string.along_every_wrong, MAX_BUFFER_METRES.toInt())) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.along_end), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = withEnd, onCheckedChange = { withEnd = it; problem = null })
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
                        stringResource(R.string.along_body, MAX_ALONG_POINTS),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
