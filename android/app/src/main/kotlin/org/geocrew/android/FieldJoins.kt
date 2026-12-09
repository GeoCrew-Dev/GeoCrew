package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.JoinLeft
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.Workspace

/** What the user is told when joining fields by value failed with [code]. */
fun fieldJoinProblem(code: String): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NO_FIELD -> R.string.join_fields_no_field
    Workspace.NO_MATCH -> R.string.join_fields_no_match
    else -> R.string.join_fields_failed
}

/** What the user is told when drawing lines between points whose fields match failed with [code]. */
fun hubLineProblem(code: String): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NO_FIELD -> R.string.join_fields_no_field
    Workspace.NOT_POINTS -> R.string.hub_lines_not_points
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.hub_lines_nothing
    else -> R.string.hub_lines_failed
}

/** The field of [other] to join on at first: one named like [field], else its first. */
fun joinFieldFor(field: String?, other: StatLayer?): String? =
    other?.fields?.firstOrNull { it == field } ?: other?.fields?.firstOrNull()

/**
 * The values of another layer joined to a layer by a field (the tool 按字段连接
 * under 分析): the layer and its field, the other layer and its field, and the
 * new layer's name, named after the layer until the user types their own.
 * Made with the action layer.join_fields from what is saved; [onDone] gets
 * the project as it is then and the new layer's name. [layers] are the layers
 * with fields. With [hub] it is the tool 按字段连线 instead: [layers] are the
 * layers of points, and the action layer.hub_lines draws a line from each
 * point to the point of the other layer whose field matches.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FieldJoinDialog(
    graph: AppGraph,
    layers: List<StatLayer>,
    onDismiss: () -> Unit,
    hub: Boolean = false,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var field by remember { mutableStateOf(layers.firstOrNull()?.fields?.firstOrNull()) }
    var other by remember { mutableStateOf(layers.getOrNull(1)) }
    var otherField by remember { mutableStateOf(joinFieldFor(field, layers.getOrNull(1))) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var matchedOnly by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val name = typedName ?: stringResource(if (hub) R.string.hub_lines_name else R.string.join_fields_name, layer?.name.orEmpty())
    val valid = layer != null && field != null && other != null && otherField != null && name.isNotBlank() && !running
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
        icon = { Icon(if (hub) Icons.Rounded.Cable else Icons.Rounded.JoinLeft, null) },
        title = { Text(stringResource(if (hub) R.string.tool_hub_lines else R.string.tool_join_fields)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val f = field ?: return@make
                    val o = other ?: return@make
                    val of = otherField ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            if (hub) Workspace.HUB_LINES else Workspace.JOIN_FIELDS,
                            buildJsonObject {
                                put("layer", l.name)
                                put("field", f)
                                put("other", o.name)
                                put("other_field", of)
                                put("name", name.trim())
                                if (hub) put("language", AppLanguage.speaking(context))
                                if (!hub && matchedOnly) put("matched_only", true)
                            },
                        )
                        running = false
                        problem = when (made) {
                            is Outcome.Done -> { onDone(made.output.jsonObject, name.trim()); null }
                            is Outcome.Failed -> if (hub) hubLineProblem(made.code) else fieldJoinProblem(made.code)
                            else -> if (hub) R.string.hub_lines_failed else R.string.join_fields_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.size < 2) {
                    Text(stringResource(if (hub) R.string.hub_lines_no_layers else R.string.join_fields_no_layers))
                } else {
                    chips(R.string.join_fields_layer, layers.map { it.name }, layer?.name) { picked ->
                        layer = layers.first { it.name == picked }
                        field = layer?.fields?.firstOrNull()
                    }
                    chips(R.string.join_fields_field, layer?.fields.orEmpty(), field) { field = it }
                    chips(R.string.join_fields_other, layers.map { it.name }, other?.name) { picked ->
                        other = layers.first { it.name == picked }
                        otherField = joinFieldFor(field, other)
                    }
                    chips(R.string.join_fields_other_field, other?.fields.orEmpty(), otherField) { otherField = it }
                    if (!hub) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.join_fields_matched_only), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                stringResource(R.string.join_fields_matched_only_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = matchedOnly, onCheckedChange = { matchedOnly = it; problem = null })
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
                    stringResource(if (hub) R.string.hub_lines_body else R.string.join_fields_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
