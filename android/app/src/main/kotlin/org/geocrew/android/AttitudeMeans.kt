package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material.icons.rounded.TrackChanges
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.Attitudes
import org.geocrew.storage.Workspace

/** What the user is told when the attitude mean failed with [code]. */
fun attitudeMeanProblem(code: String?): Int = attitudeGroupProblem(code, R.string.attitude_mean_failed)

/** What the user is told when the fold axis failed with [code]. */
fun foldAxisProblem(code: String?): Int = attitudeGroupProblem(code, R.string.fold_axis_failed)

private fun attitudeGroupProblem(code: String?, failed: Int): Int = when (code) {
    "unsaved" -> R.string.buffer_unsaved
    Workspace.NO_FIELD -> R.string.number_no_field
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.attitude_mean_nothing
    else -> failed
}

/**
 * The Fisher mean of a layer's attitudes (the tool 产状统计 under 分析): a
 * layer, its dip direction and dip fields (guessed by name), all in one or
 * one for each value of a field, and the new layer's name. Made with the
 * action layer.attitude_mean, the fields named in the app's language;
 * [onDone] gets the project as it is then and the new layer's name. [layers]
 * are the layers with fields.
 */
@Composable
fun AttitudeMeanDialog(graph: AppGraph, layers: List<StatLayer>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    AttitudeGroupDialog(
        graph, layers, Workspace.ATTITUDE_MEAN, Icons.Rounded.TrackChanges, R.string.tool_attitude_mean, R.string.attitude_mean_name,
        R.string.attitude_mean_body, ::attitudeMeanProblem, onDismiss, onDone,
    )

/**
 * The π-axis of a layer's attitudes (the tool 褶皱枢纽 under 分析), asked as
 * [AttitudeMeanDialog] asks, made with the action layer.fold_axis.
 */
@Composable
fun FoldAxisDialog(graph: AppGraph, layers: List<StatLayer>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    AttitudeGroupDialog(
        graph, layers, Workspace.FOLD_AXIS, Icons.Rounded.Waves, R.string.tool_fold_axis, R.string.fold_axis_name,
        R.string.fold_axis_body, ::foldAxisProblem, onDismiss, onDone,
    )

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AttitudeGroupDialog(
    graph: AppGraph,
    layers: List<StatLayer>,
    action: String,
    icon: ImageVector,
    title: Int,
    defaultName: Int,
    body: Int,
    problemOf: (String?) -> Int,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val first = layers.firstOrNull { attitudeField(it.fields, Attitudes.DIP_NAMES) != null } ?: layers.firstOrNull()
    var layer by remember { mutableStateOf(first) }
    var direction by remember { mutableStateOf(first?.let { attitudeField(it.fields, Attitudes.DIP_DIRECTION_NAMES) }) }
    var dip by remember { mutableStateOf(first?.let { attitudeField(it.fields, Attitudes.DIP_NAMES) }) }
    var by by remember { mutableStateOf<String?>(null) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val name = typedName ?: stringResource(defaultName, layer?.name.orEmpty())
    val valid = layer != null && direction != null && dip != null && name.isNotBlank() && !running
    val whole = stringResource(R.string.hull_one)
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
        icon = { Icon(icon, null) },
        title = { Text(stringResource(title)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer?.name ?: return@make
                    val d = direction ?: return@make
                    val a = dip ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            action,
                            buildJsonObject {
                                put("layer", l)
                                put("dip_direction", d)
                                put("dip", a)
                                by?.let { put("by", it) }
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        if (made is Outcome.Done) onDone(made.output.jsonObject, name.trim()) else problem = problemOf((made as? Outcome.Failed)?.code)
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) {
                    Text(stringResource(R.string.buffer_no_layers))
                } else {
                    chips(R.string.join_fields_layer, layers.map { it.name }, layer?.name) { picked ->
                        if (picked != layer?.name) {
                            layer = layers.first { it.name == picked }
                            direction = layer?.let { attitudeField(it.fields, Attitudes.DIP_DIRECTION_NAMES) }
                            dip = layer?.let { attitudeField(it.fields, Attitudes.DIP_NAMES) }
                            by = null
                        }
                    }
                    chips(R.string.apparent_dip_direction_field, layer?.fields.orEmpty(), direction) { direction = it }
                    chips(R.string.apparent_dip_dip_field, layer?.fields.orEmpty(), dip) { dip = it }
                    Text(stringResource(R.string.mean_centre_by), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = by == null, onClick = { by = null; problem = null }, label = { Text(whole) })
                        for (field in layer?.fields.orEmpty()) {
                            FilterChip(
                                selected = field == by,
                                onClick = { by = field; problem = null },
                                label = { Text(field, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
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
                    stringResource(body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
