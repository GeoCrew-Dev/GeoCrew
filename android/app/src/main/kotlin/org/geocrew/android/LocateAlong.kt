package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Straighten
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
import org.geocrew.storage.Workspace

/** The field of [fields] a distance along a line is most likely in: one named like 距, 里程, distance or chainage; null when none is. */
fun alongDistanceField(fields: List<String>): String? =
    fields.firstOrNull { f -> listOf("距", "里程", "distance", "chainage").any { it in f.lowercase() } }

/** What the user is told when placing by distance along lines failed with [code]. */
fun locateAlongProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NO_FIELD -> R.string.join_fields_no_field
    Workspace.NOT_LINES -> R.string.locate_not_lines
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.locate_nothing
    else -> R.string.locate_failed
}

/**
 * Points placed a distance along lines (the tool 按里程放点 under 分析): the
 * layer (any, a table too) with its field to match and its distance field,
 * the layer of lines with its field to match, and the new layer's name.
 * Made with the action layer.locate_along; [onDone] gets the project as it
 * is then and the new layer's name. [layers] are the layers with fields and
 * [lines] those of them that hold lines.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocateAlongDialog(
    graph: AppGraph,
    layers: List<StatLayer>,
    lines: List<StatLayer>,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val first = layers.firstOrNull { l -> lines.none { it.name == l.name } } ?: layers.firstOrNull()
    var layer by remember { mutableStateOf(first) }
    var field by remember { mutableStateOf(first?.fields?.firstOrNull()) }
    var distance by remember { mutableStateOf(first?.let { alongDistanceField(it.fields) }) }
    var line by remember { mutableStateOf(lines.firstOrNull()) }
    var lineField by remember { mutableStateOf(joinFieldFor(field, lines.firstOrNull())) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val name = typedName ?: stringResource(R.string.locate_name, layer?.name.orEmpty())
    val valid = layer != null && field != null && distance != null && line != null && lineField != null && name.isNotBlank() && !running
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
        icon = { Icon(Icons.Rounded.Straighten, null) },
        title = { Text(stringResource(R.string.tool_locate_along)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val f = field ?: return@make
                    val d = distance ?: return@make
                    val o = line ?: return@make
                    val of = lineField ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.LOCATE_ALONG,
                            buildJsonObject {
                                put("layer", l.name)
                                put("field", f)
                                put("distance", d)
                                put("lines", o.name)
                                put("lines_field", of)
                                put("name", name.trim())
                            },
                        )
                        running = false
                        problem = when (made) {
                            is Outcome.Done -> { onDone(made.output.jsonObject, name.trim()); null }
                            is Outcome.Failed -> locateAlongProblem(made.code)
                            else -> R.string.locate_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty() || lines.isEmpty()) {
                    Text(stringResource(R.string.locate_no_layers))
                } else {
                    chips(R.string.locate_layer, layers.map { it.name }, layer?.name) { picked ->
                        layer = layers.first { it.name == picked }
                        field = layer?.fields?.firstOrNull()
                        distance = layer?.let { alongDistanceField(it.fields) }
                    }
                    chips(R.string.join_fields_field, layer?.fields.orEmpty(), field) { field = it }
                    chips(R.string.locate_distance, layer?.fields.orEmpty(), distance) { distance = it }
                    chips(R.string.locate_lines, lines.map { it.name }, line?.name) { picked ->
                        line = lines.first { it.name == picked }
                        lineField = joinFieldFor(field, line)
                    }
                    chips(R.string.join_fields_other_field, line?.fields.orEmpty(), lineField) { lineField = it }
                    OutlinedTextField(
                        value = name,
                        onValueChange = { typedName = it },
                        label = { Text(stringResource(R.string.buffer_layer_name)) },
                        singleLine = true,
                        isError = name.isBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.locate_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
