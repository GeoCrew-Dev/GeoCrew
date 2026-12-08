package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.CropFree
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

/** The layers a layer can be clipped by: every other layer of areas. */
fun clipAreas(areas: List<String>, layer: String?): List<String> = areas.filter { it != layer }

/**
 * A layer's features within the areas of another layer (the tool 裁剪 under
 * 分析): the layer, the layer of areas and the new layer's name, named after
 * the two until the user types their own. Made with the action layer.clip
 * from what is saved; [onDone] gets the project as it is then and the new layer's name.
 * With [erase], the opposite (the tool 擦除): what lies outside, with layer.erase.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClipDialog(
    graph: AppGraph,
    layers: List<String>,
    areas: List<String>,
    onDismiss: () -> Unit,
    erase: Boolean = false,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var layer by remember { mutableStateOf(layers.firstOrNull { it !in areas } ?: layers.firstOrNull()) }
    var area by remember { mutableStateOf<String?>(null) }
    val choices = clipAreas(areas, layer)
    val by = area?.takeIf { it in choices } ?: choices.firstOrNull()
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val named = stringResource(if (erase) R.string.erase_name else R.string.clip_name, layer.orEmpty(), by.orEmpty())
    val name = typedName ?: named
    val valid = layer != null && by != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(if (erase) Icons.Rounded.CropFree else Icons.Rounded.ContentCut, null) },
        title = { Text(stringResource(if (erase) R.string.tool_erase else R.string.tool_clip)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val a = by ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(if (erase) Workspace.ERASE else Workspace.CLIP, buildJsonObject { put("layer", l); put("area", a); put("name", name.trim()) })
                        running = false
                        problem = when {
                            made is Outcome.Done -> { onDone(made.output.jsonObject, name.trim()); null }
                            made is Outcome.Failed -> clipProblem(made.code, erase)
                            else -> R.string.clip_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty() || areas.isEmpty()) Text(stringResource(if (erase) R.string.erase_no_areas else R.string.clip_no_areas))
                if (layers.isNotEmpty() && areas.isNotEmpty()) {
                    Text(stringResource(if (erase) R.string.erase_layer else R.string.clip_layer), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l == layer,
                                onClick = { layer = l; problem = null },
                                label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    Text(stringResource(if (erase) R.string.erase_by else R.string.clip_by), style = MaterialTheme.typography.labelLarge)
                    if (choices.isEmpty()) Text(stringResource(R.string.clip_no_other_areas))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (a in choices) {
                            FilterChip(
                                selected = a == by,
                                onClick = { area = a; problem = null },
                                label = { Text(a, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                    stringResource(if (erase) R.string.erase_body else R.string.clip_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}

/** What the user is told when clipping (or, with [erase], erasing) failed with [code]. */
fun clipProblem(code: String, erase: Boolean = false): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NO_AREA -> R.string.clip_no_area
    Workspace.NOTHING_INSIDE -> R.string.clip_nothing_inside
    Workspace.NOTHING_OUTSIDE -> R.string.erase_nothing_outside
    else -> if (erase) R.string.erase_failed else R.string.clip_failed
}
