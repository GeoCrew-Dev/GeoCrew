package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FilterAlt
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.Compare
import org.geocrew.storage.Workspace

/** What the user is told when extracting failed with [code]. */
fun extractProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.buffer_unsaved
    Workspace.NO_MATCH -> R.string.extract_no_match
    else -> R.string.extract_failed
}

/** How [compare] reads on its chip. */
fun compareLabel(compare: Compare): Int = when (compare) {
    Compare.EQUAL -> R.string.extract_equal
    Compare.NOT_EQUAL -> R.string.extract_not_equal
    Compare.LESS -> R.string.extract_less
    Compare.AT_MOST -> R.string.extract_at_most
    Compare.MORE -> R.string.extract_more
    Compare.AT_LEAST -> R.string.extract_at_least
    Compare.CONTAINS -> R.string.extract_contains
    Compare.EMPTY -> R.string.extract_empty
    Compare.FILLED -> R.string.extract_filled
}

/**
 * A copy of a layer with only the features whose field matches a value (the
 * tool 按值提取 under 分析): the layer, the field, how it compares and the
 * value, and the new layer's name, made with the action layer.extract from
 * what is saved; [onDone] gets the project as it is then and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExtractDialog(graph: AppGraph, layers: List<StatLayer>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(layers.firstOrNull { it.fields.isNotEmpty() }) }
    var field by remember { mutableStateOf(layer?.fields?.firstOrNull()) }
    var compare by remember { mutableStateOf(Compare.EQUAL) }
    var value by remember { mutableStateOf("") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val name = typedName ?: stringResource(R.string.extract_name, layer?.name.orEmpty())
    val valid = layer != null && field != null && (!compare.takesValue || value.isNotBlank()) && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.FilterAlt, null) },
        title = { Text(stringResource(R.string.tool_extract)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer?.name ?: return@make
                    val f = field ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.EXTRACT,
                            buildJsonObject {
                                put("layer", l)
                                put("field", f)
                                put("op", compare.id)
                                if (compare.takesValue) put("value", value.trim())
                                put("name", name.trim())
                            },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            is Outcome.Failed -> problem = extractProblem(made.code)
                            else -> problem = R.string.extract_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val withFields = layers.filter { it.fields.isNotEmpty() }
                if (withFields.isEmpty()) {
                    Text(stringResource(R.string.extract_no_layers))
                } else {
                    Text(stringResource(R.string.stats_layer), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in withFields) {
                            FilterChip(
                                selected = l.name == layer?.name,
                                onClick = {
                                    if (l.name != layer?.name) {
                                        layer = l
                                        field = l.fields.firstOrNull()
                                        problem = null
                                    }
                                },
                                label = { Text(l.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    Text(stringResource(R.string.stats_field), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (f in layer?.fields.orEmpty()) {
                            FilterChip(
                                selected = f == field,
                                onClick = { field = f; problem = null },
                                label = { Text(f, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (c in Compare.entries) {
                            FilterChip(
                                selected = c == compare,
                                onClick = { compare = c; problem = null },
                                label = { Text(stringResource(compareLabel(c))) },
                            )
                        }
                    }
                    if (compare.takesValue) {
                        OutlinedTextField(
                            value = value,
                            onValueChange = { value = it; problem = null },
                            label = { Text(stringResource(R.string.extract_value)) },
                            singleLine = true,
                            isError = value.isBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        )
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
                        stringResource(R.string.extract_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
