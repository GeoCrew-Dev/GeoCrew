package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FormatListNumbered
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
import org.geocrew.storage.MAX_NUMBER_PREFIX
import org.geocrew.storage.MAX_NUMBER_START
import org.geocrew.storage.Workspace

/** The number to start from that [text] gives: a whole number at most [MAX_NUMBER_START] either way; else null. */
fun numberStart(text: String): Long? =
    text.trim().toLongOrNull()?.takeIf { it in -MAX_NUMBER_START..MAX_NUMBER_START }

/**
 * What is wrong with labelling from [start] with [prefix] (none when it is
 * empty): a prefix longer than [MAX_NUMBER_PREFIX], or a start below 0; else
 * null.
 */
fun numberPrefixProblem(prefix: String, start: Long?): Int? = when {
    prefix.isEmpty() -> null
    prefix.length > MAX_NUMBER_PREFIX -> R.string.number_long_prefix
    start != null && start < 0 -> R.string.number_prefix_negative
    else -> null
}

/** What the user is told when numbering features failed with [code]. */
fun numberingProblem(code: String): Int = when (code) {
    "unsaved" -> R.string.buffer_unsaved
    Workspace.NO_FIELD -> R.string.number_no_field
    Workspace.OUT_OF_RANGE -> R.string.number_prefix_negative
    else -> R.string.number_failed
}

/**
 * The features of a layer numbered in the order of a field (the tool 按字段编号
 * under 分析): the layer, the field (or the order they were added), whether the
 * largest comes first, the number to start from, a prefix that makes the
 * numbers labels such as D001 (or none) and the new layer's name,
 * named after the layer until the user types their own. Made with the action
 * layer.number from what is saved; [onDone] gets the project as it is then and
 * the new layer's name. [layers] are the layers, with their fields.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NumberDialog(
    graph: AppGraph,
    layers: List<StatLayer>,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var field by remember { mutableStateOf<String?>(null) }
    var descending by remember { mutableStateOf(false) }
    var startText by remember { mutableStateOf("1") }
    var prefix by remember { mutableStateOf("") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val start = numberStart(startText)
    val name = typedName ?: stringResource(R.string.number_name, layer?.name.orEmpty())
    val prefixWrong = numberPrefixProblem(prefix, start)
    val valid = layer != null && start != null && prefixWrong == null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.FormatListNumbered, null) },
        title = { Text(stringResource(R.string.tool_number)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val s = start ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.NUMBER,
                            buildJsonObject {
                                put("layer", l.name)
                                field?.let { put("field", it) }
                                put("descending", descending)
                                put("start", s)
                                if (prefix.isNotEmpty()) put("prefix", prefix)
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        problem = when (made) {
                            is Outcome.Done -> { onDone(made.output.jsonObject, name.trim()); null }
                            is Outcome.Failed -> numberingProblem(made.code)
                            else -> R.string.number_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) {
                    Text(stringResource(R.string.buffer_no_layers))
                } else {
                    Text(stringResource(R.string.join_fields_layer), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l == layer,
                                onClick = { layer = l; field = null; problem = null },
                                label = { Text(l.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    Text(stringResource(R.string.number_field), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = field == null,
                            onClick = { field = null; problem = null },
                            label = { Text(stringResource(R.string.number_as_added)) },
                        )
                        for (f in layer?.fields.orEmpty()) {
                            FilterChip(
                                selected = f == field,
                                onClick = { field = f; problem = null },
                                label = { Text(f, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    FilterChip(
                        selected = descending,
                        enabled = field != null,
                        onClick = { descending = !descending },
                        label = { Text(stringResource(R.string.number_descending)) },
                    )
                }
                OutlinedTextField(
                    value = startText,
                    onValueChange = { startText = it },
                    label = { Text(stringResource(R.string.number_start)) },
                    singleLine = true,
                    isError = start == null,
                    supportingText = if (start == null) {
                        { Text(stringResource(R.string.number_bad_start, MAX_NUMBER_START)) }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = prefix,
                    onValueChange = { prefix = it },
                    label = { Text(stringResource(R.string.number_prefix)) },
                    placeholder = { Text(stringResource(R.string.number_prefix_hint)) },
                    singleLine = true,
                    isError = prefixWrong != null,
                    supportingText = when (prefixWrong) {
                        null -> null
                        R.string.number_long_prefix -> { { Text(stringResource(R.string.number_long_prefix, MAX_NUMBER_PREFIX)) } }
                        else -> { { Text(stringResource(prefixWrong)) } }
                    },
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
                    stringResource(R.string.number_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
