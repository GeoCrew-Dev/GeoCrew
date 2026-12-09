package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Details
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
import org.geocrew.core.project.Attitudes
import org.geocrew.core.project.Numbers
import org.geocrew.storage.Workspace

/** The azimuth of a section typed as [text]: 0 to 360 degrees, or null. */
fun sectionAzimuth(text: String): Double? = Numbers.double(text)?.takeIf { it in 0.0..360.0 }

/** The field of [fields] named like one of [names] (as [Attitudes] knows them), else null. */
fun attitudeField(fields: List<String>, names: Set<String>): String? = fields.firstOrNull { it.trim().lowercase() in names }

/** What the user is told when the apparent dip failed with [code]. */
fun apparentDipProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.buffer_unsaved
    Workspace.NO_FIELD -> R.string.number_no_field
    else -> R.string.apparent_dip_failed
}

/**
 * The apparent dip of planes in a section (the tool 视倾角 under 分析): a layer,
 * its dip direction and dip fields (guessed by name), the section's azimuth
 * and the new layer's name. Made with the action layer.apparent_dip, the
 * fields named in the app's language; [onDone] gets the project as it is then
 * and the new layer's name. [layers] are the layers with fields.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApparentDipDialog(graph: AppGraph, layers: List<StatLayer>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val first = layers.firstOrNull { attitudeField(it.fields, Attitudes.DIP_NAMES) != null } ?: layers.firstOrNull()
    var layer by remember { mutableStateOf(first) }
    var direction by remember { mutableStateOf(first?.let { attitudeField(it.fields, Attitudes.DIP_DIRECTION_NAMES) }) }
    var dip by remember { mutableStateOf(first?.let { attitudeField(it.fields, Attitudes.DIP_NAMES) }) }
    var azimuthText by remember { mutableStateOf("") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val azimuth = sectionAzimuth(azimuthText)
    val name = typedName ?: stringResource(R.string.apparent_dip_name, layer?.name.orEmpty())
    val valid = layer != null && direction != null && dip != null && azimuth != null && name.isNotBlank() && !running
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
        icon = { Icon(Icons.Rounded.Details, null) },
        title = { Text(stringResource(R.string.tool_apparent_dip)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer?.name ?: return@make
                    val d = direction ?: return@make
                    val a = dip ?: return@make
                    val z = azimuth ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.APPARENT_DIP,
                            buildJsonObject {
                                put("layer", l)
                                put("dip_direction", d)
                                put("dip", a)
                                put("azimuth", z)
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        if (made is Outcome.Done) onDone(made.output.jsonObject, name.trim()) else problem = apparentDipProblem((made as? Outcome.Failed)?.code)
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
                        }
                    }
                    chips(R.string.apparent_dip_direction_field, layer?.fields.orEmpty(), direction) { direction = it }
                    chips(R.string.apparent_dip_dip_field, layer?.fields.orEmpty(), dip) { dip = it }
                }
                OutlinedTextField(
                    value = azimuthText,
                    onValueChange = { azimuthText = it },
                    label = { Text(stringResource(R.string.apparent_dip_azimuth)) },
                    singleLine = true,
                    isError = azimuthText.isNotBlank() && azimuth == null,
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
                    stringResource(R.string.apparent_dip_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
