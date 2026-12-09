package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Casino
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
import org.geocrew.storage.MAX_RANDOM_PER_AREA
import org.geocrew.storage.Workspace

/** How many random points an area gets, as typed: 1 to [MAX_RANDOM_PER_AREA]; null for anything else. */
fun randomCount(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..MAX_RANDOM_PER_AREA }

/** What the user is told when taking random points failed with [code]. */
fun randomProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.buffer_unsaved
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.random_nothing
    Workspace.TOO_MANY_POINTS -> R.string.random_too_many
    Workspace.OUT_OF_RANGE -> R.string.nearest_bad_within
    else -> R.string.random_failed
}

/**
 * Random points in areas (the tool 随机点 under 分析): the layer of areas,
 * how many points each area gets, how far apart they must be at least (or
 * as near as they fall), and the new layer's name. Made with the
 * action layer.random_points, its field named in the app's language; [onDone]
 * gets what the action gave, with how many points could not be placed
 * ([leftOut]), and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RandomPointsDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var typedCount by remember { mutableStateOf("10") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var apartText by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val count = randomCount(typedCount)
    val apart = nearestWithin(apartText)
    val apartWrong = apart?.isNaN() == true
    val name = typedName ?: stringResource(R.string.random_name, layer.orEmpty())
    val valid = layer != null && count != null && name.isNotBlank() && !running && !apartWrong
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Casino, null) },
        title = { Text(stringResource(R.string.tool_random)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val c = count ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.RANDOM_POINTS,
                            buildJsonObject {
                                put("layer", l)
                                put("count", c)
                                apart?.let { put("min_distance", it) }
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            is Outcome.Failed -> problem = randomProblem(made.code)
                            else -> problem = R.string.random_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) {
                    Text(stringResource(R.string.random_no_layers))
                } else {
                    Text(stringResource(R.string.stats_layer), style = MaterialTheme.typography.labelLarge)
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
                        value = typedCount,
                        onValueChange = { typedCount = it; problem = null },
                        label = { Text(stringResource(R.string.random_count)) },
                        singleLine = true,
                        isError = count == null,
                        supportingText = { if (count == null) Text(stringResource(R.string.random_count_wrong, MAX_RANDOM_PER_AREA)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = apartText,
                        onValueChange = { apartText = it; problem = null },
                        label = { Text(stringResource(R.string.random_apart)) },
                        placeholder = { Text(stringResource(R.string.random_apart_any)) },
                        singleLine = true,
                        isError = apartWrong,
                        supportingText = if (apartWrong) {
                            { Text(stringResource(R.string.nearest_bad_within)) }
                        } else {
                            null
                        },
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
                        stringResource(R.string.random_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
