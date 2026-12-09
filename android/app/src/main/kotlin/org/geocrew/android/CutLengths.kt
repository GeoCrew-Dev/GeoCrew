package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCut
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
import org.geocrew.storage.MAX_BUFFER_METRES
import org.geocrew.storage.MAX_CUT_PARTS
import org.geocrew.storage.MAX_LENGTH_PIECES
import org.geocrew.storage.Workspace

/** How many equal parts to cut each line into, as typed: 2 to [MAX_CUT_PARTS]; null for anything else. */
fun cutParts(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 2..MAX_CUT_PARTS }

/** What the user is told when cutting lines into lengths failed with [code]. */
fun cutLengthsProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.buffer_unsaved
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.simplify_nothing
    Workspace.NOT_LINES -> R.string.cut_lengths_no_layers
    Workspace.TOO_MANY_PIECES -> R.string.cut_lengths_too_many
    Workspace.OUT_OF_RANGE -> R.string.cut_lengths_out_of_range
    else -> R.string.cut_lengths_failed
}

/**
 * Cutting lines into lengths (the tool 按长度切分线 under 分析): the layer of
 * lines, how many metres long each piece is (or how many pieces of the same
 * length each line is cut into), and the new layer's name. Made
 * with the action layer.cut_lengths, its fields named in the app's language;
 * [onDone] gets the project as it is then and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CutLengthsDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var every by remember { mutableStateOf("100") }
    var byParts by remember { mutableStateOf(false) }
    var partsText by remember { mutableStateOf("4") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val metres = alongMetres(every)
    val parts = cutParts(partsText)
    val name = typedName ?: stringResource(R.string.cut_lengths_name, layer.orEmpty())
    val valid = layer != null && (if (byParts) parts != null else metres != null) && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.ContentCut, null) },
        title = { Text(stringResource(R.string.tool_cut_lengths)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val m = metres
                    val n = parts
                    if (if (byParts) n == null else m == null) return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.CUT_LENGTHS,
                            buildJsonObject {
                                put("layer", l)
                                if (byParts && n != null) put("parts", n) else if (m != null) put("metres", m)
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            is Outcome.Failed -> problem = cutLengthsProblem(made.code)
                            else -> problem = R.string.cut_lengths_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) {
                    Text(stringResource(R.string.cut_lengths_no_layers))
                } else {
                    Text(stringResource(R.string.cut_lengths_from), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l == layer,
                                onClick = { layer = l; problem = null },
                                label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !byParts, onClick = { byParts = false; problem = null }, label = { Text(stringResource(R.string.cut_lengths_by_length)) })
                        FilterChip(selected = byParts, onClick = { byParts = true; problem = null }, label = { Text(stringResource(R.string.cut_lengths_by_parts)) })
                    }
                    if (byParts) {
                        OutlinedTextField(
                            value = partsText,
                            onValueChange = { partsText = it; problem = null },
                            label = { Text(stringResource(R.string.cut_lengths_parts)) },
                            singleLine = true,
                            isError = parts == null,
                            supportingText = { if (parts == null) Text(stringResource(R.string.cut_lengths_parts_wrong, MAX_CUT_PARTS)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else OutlinedTextField(
                        value = every,
                        onValueChange = { every = it; problem = null },
                        label = { Text(stringResource(R.string.cut_lengths_every)) },
                        singleLine = true,
                        isError = metres == null,
                        supportingText = { if (metres == null) Text(stringResource(R.string.along_every_wrong, MAX_BUFFER_METRES.toInt())) },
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
                        stringResource(R.string.cut_lengths_body, MAX_LENGTH_PIECES),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
