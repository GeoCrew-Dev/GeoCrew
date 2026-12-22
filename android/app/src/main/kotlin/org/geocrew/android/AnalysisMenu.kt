package org.geocrew.android

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Rule
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.FormLayer
import org.geocrew.core.action.Outcome
import org.geocrew.storage.AnalysisActions
import org.geocrew.storage.Workspace

private val GROUP_ICONS: Map<String, ImageVector> = mapOf(
    AnalysisActions.OVERLAY to Icons.Rounded.Layers,
    AnalysisActions.GEOMETRY to Icons.Rounded.Category,
    AnalysisActions.CHECK to Icons.Rounded.Rule,
    AnalysisActions.STATISTICS to Icons.Rounded.BarChart,
    AnalysisActions.ELEVATION to Icons.Rounded.Terrain,
    AnalysisActions.GEOLOGY to Icons.Rounded.Explore,
)

/** The analysis tools by menu group, in the groups' order and the tools' own; a group with no tool is left out. */
fun toolsByGroup(): List<Pair<String, List<ActionSpec>>> =
    AnalysisActions.GROUP_ORDER.mapNotNull { group ->
        AnalysisActions.SPECS.filter { AnalysisActions.GROUPS[it.id] == group }.takeIf { it.isNotEmpty() }?.let { group to it }
    }

/**
 * The analysis tools as the menu lists them: a group each of overlay,
 * shapes, checks, statistics, elevation and geology, in that order, each
 * tool under its group's icon; a group with no tool yet is left out. A tap
 * on a tool [open]s it.
 */
@Composable
fun analysisGroups(open: (ActionSpec) -> Unit): List<MenuGroup> =
    toolsByGroup().map { (group, specs) ->
        val icon = GROUP_ICONS.getValue(group)
        MenuGroup(
            stringResource(ToolNames.GROUPS.getValue(group)),
            icon,
            specs.map { spec -> MenuTool(stringResource(ToolNames.TOOLS.getValue(spec.id)), icon) { open(spec) } },
        )
    }

/**
 * The form of analysis tool [spec], over the open project's vector layers
 * ([layers], as project.current lists them, each with its fields read from
 * layer.info) and its DEMs ([rasters] of a single band whose file is
 * there). When the tool has made its layer, [onRan] gets the project as the
 * tool describes it; [onProfile] the layer of a profile whose chart to show.
 * Opened from elsewhere for something chosen there, that is [given], by the
 * tool's parameters, and [title] says what it does with it.
 */
@Composable
fun AnalysisDialog(
    graph: AppGraph,
    spec: ActionSpec,
    layers: List<JsonObject>,
    rasters: List<RasterInfo>,
    onRan: suspend (JsonObject) -> Unit,
    onDismiss: () -> Unit,
    onProfile: (String) -> Unit = {},
    given: Map<String, JsonElement?> = emptyMap(),
    title: String? = null,
) {
    var formLayers by remember(spec) { mutableStateOf<List<FormLayer>?>(null) }
    LaunchedEffect(spec, layers, rasters) {
        val vectors = layers.mapNotNull { layer ->
            val name = (layer["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val info = (graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", name) }) as? Outcome.Done)?.output as? JsonObject
            FormLayer.of(layer, info)
        }
        formLayers = vectors + rasters.filter { it.single && !it.missing }.map { FormLayer(it.name, FormLayer.Shape.DEM) }
    }
    val shown = formLayers ?: return
    val tool = stringResource(ToolNames.TOOLS.getValue(spec.id))
    ToolDialog(
        spec = spec,
        title = title ?: tool,
        layers = shown,
        run = { params ->
            graph.invoke(spec.id, named(spec, params, tool)).also { if (it is Outcome.Done) onRan(it.output.jsonObject) }
        },
        onDismiss = onDismiss,
        label = { name -> ToolNames.param(spec.id, name)?.let { stringResource(it) } ?: name },
        option = { name, value -> ToolNames.option(spec.id, name, value)?.let { stringResource(it) } ?: value },
        crsField = { label, srs, pick -> CrsField(graph, srs, pick, label = label) },
        next = { result ->
            val layer = result.layer
            if (spec.id != AnalysisActions.PROFILE || layer == null) return@ToolDialog emptyList()
            listOf(
                ToolStep(R.string.profile_show) {
                    onDismiss()
                    onProfile(layer)
                },
            )
        },
        given = given,
    )
}

/**
 * Features of layer [layer] saved as a new layer, those its [filter] shows or
 * those picked by hand ([fids]): the extract tool, which asks here only what
 * to call it. [onRan] gets the project as the tool describes it.
 */
@Composable
fun ExtractDialog(graph: AppGraph, layer: String, filter: String? = null, fids: List<Long>? = null, onRan: suspend (JsonObject) -> Unit, onDismiss: () -> Unit) {
    AnalysisDialog(
        graph, AnalysisActions.SPECS.first { it.id == AnalysisActions.EXTRACT }, layers = emptyList(), rasters = emptyList(), onRan = onRan, onDismiss = onDismiss,
        given = mapOf(
            "layer" to JsonPrimitive(layer),
            "filter" to filter?.let(::JsonPrimitive),
            "fids" to fids?.let { JsonArray(it.map(::JsonPrimitive)) },
        ),
        title = if (fids != null) pluralStringResource(R.plurals.extract_picked_title, fids.size, fids.size) else stringResource(R.string.extract_filtered),
    )
}

// A new layer left without a name is called by its layer and the tool, in the user's language ("采样点_缓冲区"): the
// action's own names are English. Tools that copy the areas are called by those; splitting names each layer by its value.
private fun named(spec: ActionSpec, params: JsonObject, title: String): JsonObject {
    fun text(key: String) = (params[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    if ((spec.params["properties"] as? JsonObject)?.containsKey("name") != true || text("name") != null) return params
    if (spec.id == AnalysisActions.SPLIT_BY_FIELD) return params
    val areas = if (spec.id == AnalysisActions.SUMMARIZE || spec.id == AnalysisActions.LINE_LENGTH) text("area") else null
    val of = areas ?: text("layer") ?: text("raster") ?: return params
    return JsonObject(params + ("name" to JsonPrimitive("${of}_$title".take(ProjectFormat.MAX_NAME))))
}
