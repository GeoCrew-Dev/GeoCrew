package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.MultipleStop
import androidx.compose.material.icons.rounded.Route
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

/** The tools under 分析 that make one feature of a layer's features, of all or of each value of a field. */
enum class GroupTool(
    val action: String,
    val icon: ImageVector,
    val title: Int,
    val named: Int,
    val body: Int,
    val noLayers: Int,
    val nothing: Int,
    val failed: Int,
    val by: Int,
    val one: Int,
    // Whether the features go in an order, of a field or as added.
    val ordered: Boolean,
    // Whether each feature can count as much as the number in a field.
    val weighted: Boolean = false,
) {
    POINT_LINES(
        Workspace.POINT_LINES, Icons.AutoMirrored.Rounded.ShowChart, R.string.tool_point_lines, R.string.point_lines_name,
        R.string.point_lines_body, R.string.point_lines_no_layers, R.string.point_lines_nothing, R.string.point_lines_failed,
        R.string.point_lines_by, R.string.point_lines_one, ordered = true,
    ),
    HULL(
        Workspace.HULL, Icons.Rounded.BubbleChart, R.string.tool_hull, R.string.hull_name, R.string.hull_body, R.string.hull_no_layers,
        R.string.hull_nothing, R.string.hull_failed, R.string.hull_by, R.string.hull_one, ordered = false,
    ),
    COLLECT(
        Workspace.COLLECT, Icons.Rounded.Hub, R.string.tool_collect, R.string.collect_name, R.string.collect_body, R.string.hull_no_layers,
        R.string.collect_nothing, R.string.collect_failed, R.string.collect_by, R.string.hull_one, ordered = false,
    ),
    MEAN_CENTRE(
        Workspace.MEAN_CENTRE, Icons.Rounded.CenterFocusStrong, R.string.tool_mean_centre, R.string.mean_centre_name,
        R.string.mean_centre_body, R.string.hull_no_layers, R.string.collect_nothing, R.string.mean_centre_failed,
        R.string.mean_centre_by, R.string.hull_one, ordered = false, weighted = true,
    ),
    ELLIPSE(
        Workspace.ELLIPSE, Icons.Rounded.Explore, R.string.tool_ellipse, R.string.ellipse_name,
        R.string.ellipse_body, R.string.hull_no_layers, R.string.ellipse_nothing, R.string.ellipse_failed,
        R.string.ellipse_by, R.string.hull_one, ordered = false,
    ),
    JOIN_LINES(
        Workspace.JOIN_LINES, Icons.Rounded.Route, R.string.tool_join_lines, R.string.join_lines_name,
        R.string.join_lines_body, R.string.lines_to_areas_no_layers, R.string.join_lines_nothing, R.string.join_lines_failed,
        R.string.join_lines_by, R.string.hull_one, ordered = false,
    ),
    POINT_STEPS(
        Workspace.POINT_STEPS, Icons.Rounded.MultipleStop, R.string.tool_point_steps, R.string.point_steps_name,
        R.string.point_steps_body, R.string.point_lines_no_layers, R.string.point_steps_nothing, R.string.point_steps_failed,
        R.string.point_steps_by, R.string.point_steps_one, ordered = true,
    ),
}

/** What the user is told when [tool] failed with [code]. */
fun pointLinesProblem(code: String?, tool: GroupTool = GroupTool.POINT_LINES): Int = when (code) {
    "unsaved" -> R.string.buffer_unsaved
    Workspace.NOTHING_TO_SIMPLIFY -> tool.nothing
    // Only layer.collect fails so: a layer of points, lines and areas at once.
    Workspace.NOT_SAME_KIND -> R.string.collect_mixed
    else -> tool.failed
}

/**
 * Points joined into lines (the tool 点连成线 under 分析): the layer of
 * points, the field they go in order of (or the order they were added) and
 * the field that says which line each is on (or one line for all), made with
 * the action layer.point_lines from what is saved, its count field named in
 * the app's language. With [tool] HULL, the convex hull (凸包) of a layer's
 * features, of all or of each value of a field, with layer.hull; with
 * COLLECT, their parts put together into multipart features (合成多部分),
 * with layer.collect; with MEAN_CENTRE, their mean centre (平均中心), each
 * counted once or as much as the number in a field, with layer.mean_centre; with ELLIPSE, their standard deviational ellipse
 * (标准差椭圆), with layer.ellipse; with JOIN_LINES, lines that meet end to
 * end joined (合并相连的线), with layer.join_lines; with POINT_STEPS, the
 * distance and azimuth from each point to the next (相邻点距离方位), with
 * layer.point_steps.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PointLinesDialog(
    graph: AppGraph,
    layers: List<StatLayer>,
    onDismiss: () -> Unit,
    tool: GroupTool = GroupTool.POINT_LINES,
    onDone: (about: JsonObject, name: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var order by remember { mutableStateOf<String?>(null) }
    var by by remember { mutableStateOf<String?>(null) }
    var weight by remember { mutableStateOf<String?>(null) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val defaultName = stringResource(tool.named, layer?.name.orEmpty())
    val name = typedName ?: defaultName
    val valid = layer != null && name.isNotBlank() && !running
    // A row of chips: the first says what happens with no field, then the layer's fields.
    @Composable
    fun FieldChips(label: Int, none: Int, chosen: String?, onChoose: (String?) -> Unit) {
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = chosen == null, onClick = { onChoose(null) }, label = { Text(stringResource(none)) })
            for (f in layer?.fields.orEmpty()) {
                FilterChip(
                    selected = f == chosen,
                    onClick = { onChoose(f) },
                    label = { Text(f, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
    }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(tool.icon, null) },
        title = { Text(stringResource(tool.title)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer?.name ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            tool.action,
                            buildJsonObject {
                                put("layer", l)
                                order?.let { put("order", it) }
                                by?.let { put("by", it) }
                                if (tool.weighted) weight?.let { put("weight", it) }
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            is Outcome.Failed -> problem = pointLinesProblem(made.code, tool)
                            else -> problem = tool.failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) Text(stringResource(tool.noLayers))
                if (layers.isNotEmpty()) {
                    Text(stringResource(R.string.stats_layer), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l.name == layer?.name,
                                onClick = {
                                    if (l.name != layer?.name) {
                                        layer = l
                                        order = null
                                        by = null
                                        weight = null
                                        problem = null
                                    }
                                },
                                label = { Text(l.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    if (tool.ordered) FieldChips(R.string.point_lines_order, R.string.point_lines_added, order) { order = it; problem = null }
                    FieldChips(tool.by, tool.one, by) { by = it; problem = null }
                    if (tool.weighted) FieldChips(R.string.mean_centre_weight, R.string.mean_centre_unweighted, weight) { weight = it; problem = null }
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
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
