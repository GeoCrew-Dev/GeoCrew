package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Deselect
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Pentagon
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
import org.geocrew.storage.Workspace

/** The layers a layer can be clipped by: every other layer of areas. */
fun clipAreas(areas: List<String>, layer: String?): List<String> = areas.filter { it != layer }

/**
 * A layer's features within the areas of another layer (the tool 裁剪 under
 * 分析): the layer, the layer of areas and the new layer's name, named after
 * the two until the user types their own. Made with the action layer.clip
 * from what is saved; [onDone] gets the project as it is then and the new layer's name.
 * With another [tool], 擦除 (what lies outside), 相交 (what lies within, with the areas' values too)
 * or 标识 (all of it, cut, with the areas' values where within); 联合 lays two layers of areas
 * over each other, and 对称差 keeps what lies in only one of them, so [layers] are then areas too.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClipDialog(
    graph: AppGraph,
    layers: List<String>,
    areas: List<String>,
    onDismiss: () -> Unit,
    tool: AreaTool = AreaTool.CLIP,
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
    val named = stringResource(tool.named, layer.orEmpty(), by.orEmpty())
    val name = typedName ?: named
    val valid = layer != null && by != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(tool.icon, null) },
        title = { Text(stringResource(tool.title)) },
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
                        val made = graph.invoke(tool.action, buildJsonObject { put("layer", l); put("area", a); put("name", name.trim()) })
                        running = false
                        problem = when {
                            made is Outcome.Done -> { onDone(made.output.jsonObject, name.trim()); null }
                            made is Outcome.Failed -> clipProblem(made.code, tool)
                            else -> tool.failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty() || areas.isEmpty()) Text(stringResource(tool.noAreas))
                if (layers.isNotEmpty() && areas.isNotEmpty()) {
                    Text(stringResource(tool.layerLabel), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l == layer,
                                onClick = { layer = l; problem = null },
                                label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    Text(stringResource(tool.byLabel), style = MaterialTheme.typography.labelLarge)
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
                    stringResource(tool.body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}

/** The tools under 分析 that work a layer by the areas of another, each with its action and words. */
enum class AreaTool(
    val action: String,
    val icon: ImageVector,
    val title: Int,
    val named: Int,
    val layerLabel: Int,
    val byLabel: Int,
    val noAreas: Int,
    val body: Int,
    val failed: Int,
) {
    CLIP(
        Workspace.CLIP, Icons.Rounded.ContentCut, R.string.tool_clip, R.string.clip_name, R.string.clip_layer, R.string.clip_by,
        R.string.clip_no_areas, R.string.clip_body, R.string.clip_failed,
    ),
    ERASE(
        Workspace.ERASE, Icons.Rounded.CropFree, R.string.tool_erase, R.string.erase_name, R.string.erase_layer, R.string.erase_by,
        R.string.erase_no_areas, R.string.erase_body, R.string.erase_failed,
    ),
    INTERSECT(
        Workspace.INTERSECT, Icons.Rounded.Pentagon, R.string.tool_intersect, R.string.intersect_name, R.string.intersect_layer, R.string.intersect_by,
        R.string.clip_no_areas, R.string.intersect_body, R.string.intersect_failed,
    ),
    IDENTITY(
        Workspace.IDENTITY, Icons.Rounded.GridOn, R.string.tool_identity, R.string.identity_name, R.string.identity_layer, R.string.identity_by,
        R.string.clip_no_areas, R.string.identity_body, R.string.identity_failed,
    ),
    UNION(
        Workspace.UNION, Icons.Rounded.Contrast, R.string.tool_union, R.string.union_name, R.string.union_layer, R.string.union_by,
        R.string.union_no_areas, R.string.union_body, R.string.union_failed,
    ),
    SYM_DIFFERENCE(
        Workspace.SYM_DIFFERENCE, Icons.Rounded.Deselect, R.string.tool_sym_difference, R.string.sym_difference_name,
        R.string.union_layer, R.string.union_by, R.string.union_no_areas, R.string.sym_difference_body, R.string.sym_difference_failed,
    ),
}

/** What the user is told when [tool] failed with [code]. */
fun clipProblem(code: String, tool: AreaTool = AreaTool.CLIP): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NO_AREA -> R.string.clip_no_area
    Workspace.NOTHING_INSIDE -> R.string.clip_nothing_inside
    Workspace.NOTHING_OUTSIDE -> if (tool == AreaTool.SYM_DIFFERENCE) R.string.sym_difference_same else R.string.erase_nothing_outside
    Workspace.NOTHING_TO_BUFFER -> R.string.buffer_nothing
    else -> tool.failed
}
