package org.geocrew.android

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AddLocation
import androidx.compose.material.icons.rounded.Adjust
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.Architecture
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.BorderOuter
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.ChangeHistory
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material.icons.rounded.CompassCalibration
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.ControlPointDuplicate
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.FilterCenterFocus
import androidx.compose.material.icons.rounded.FormatColorFill
import androidx.compose.material.icons.rounded.Functions
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Handyman
import androidx.compose.material.icons.rounded.Hexagon
import androidx.compose.material.icons.rounded.Hiking
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.LinearScale
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Looks
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.PanoramaFishEye
import androidx.compose.material.icons.rounded.PinDrop
import androidx.compose.material.icons.rounded.Polyline
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Rule
import androidx.compose.material.icons.rounded.ScatterPlot
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Spellcheck
import androidx.compose.material.icons.rounded.SquareFoot
import androidx.compose.material.icons.rounded.StackedBarChart
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.VerticalAlignCenter
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material.icons.rounded.Workspaces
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
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.FormLayer
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.ToolResult
import org.geocrew.storage.AnalysisActions
import org.geocrew.storage.RasterTools
import org.geocrew.storage.Workspace

private val GROUP_ICONS: Map<String, ImageVector> = mapOf(
    AnalysisActions.OVERLAY to Icons.Rounded.Layers,
    AnalysisActions.GEOMETRY to Icons.Rounded.Category,
    AnalysisActions.CHECK to Icons.Rounded.Rule,
    AnalysisActions.STATISTICS to Icons.Rounded.BarChart,
    AnalysisActions.ELEVATION to Icons.Rounded.Terrain,
    AnalysisActions.GEOLOGY to Icons.Rounded.Explore,
)

/** Each tool's own icon, so that a tool is known by more than its name in the menu. */
internal val TOOL_ICONS: Map<String, ImageVector> = mapOf(
    AnalysisActions.BUFFER to Icons.Rounded.Adjust,
    AnalysisActions.CLIP to Icons.Rounded.Crop,
    AnalysisActions.ERASE to Icons.Rounded.RemoveCircleOutline,
    AnalysisActions.INTERSECT to Icons.Rounded.Contrast,
    AnalysisActions.UNION to Icons.Rounded.AllInclusive,
    AnalysisActions.MERGE to Icons.Rounded.LibraryAdd,
    AnalysisActions.LOCATION_JOIN to Icons.Rounded.AddLocation,
    AnalysisActions.FIELD_JOIN to Icons.Rounded.Link,
    AnalysisActions.SIMPLIFY to Icons.Rounded.Polyline,
    AnalysisActions.SMOOTH to Icons.Rounded.Gesture,
    AnalysisActions.DENSIFY to Icons.Rounded.LinearScale,
    AnalysisActions.CENTRES to Icons.Rounded.FilterCenterFocus,
    AnalysisActions.AREA_TO_LINE to Icons.Rounded.BorderOuter,
    AnalysisActions.LINE_TO_AREA to Icons.Rounded.FormatColorFill,
    AnalysisActions.POINTS_TO_LINE to Icons.Rounded.Timeline,
    AnalysisActions.VERTICES to Icons.Rounded.ScatterPlot,
    AnalysisActions.SPLIT_LINES to Icons.Rounded.ContentCut,
    AnalysisActions.BOUNDS to Icons.Rounded.CropFree,
    AnalysisActions.MOVE to Icons.Rounded.OpenWith,
    AnalysisActions.THIESSEN to Icons.Rounded.Hexagon,
    AnalysisActions.GRID to Icons.Rounded.GridOn,
    AnalysisActions.SINGLE_PARTS to Icons.Rounded.Workspaces,
    AnalysisActions.SPLIT_BY_FIELD to Icons.Rounded.AccountTree,
    AnalysisActions.EXTRACT to Icons.Rounded.FilterAlt,
    AnalysisActions.REPROJECT to Icons.Rounded.Public,
    AnalysisActions.PARALLEL to Icons.Rounded.DragHandle,
    AnalysisActions.POINTS_ALONG to Icons.Rounded.MoreHoriz,
    AnalysisActions.CHAINAGE to Icons.Rounded.PinDrop,
    AnalysisActions.SNAP to Icons.Rounded.VerticalAlignCenter,
    AnalysisActions.CROSSINGS to Icons.Rounded.Shuffle,
    AnalysisActions.PUSH to Icons.Rounded.NorthEast,
    AnalysisActions.CHECK_GEOMETRY to Icons.Rounded.Spellcheck,
    AnalysisActions.REPAIR_GEOMETRY to Icons.Rounded.Handyman,
    AnalysisActions.FILL_HOLES to Icons.Rounded.RadioButtonChecked,
    AnalysisActions.DROP_SMALL to Icons.Rounded.CleaningServices,
    AnalysisActions.DEDUPE to Icons.Rounded.ControlPointDuplicate,
    AnalysisActions.FIELD_STATS to Icons.Rounded.QueryStats,
    AnalysisActions.SUMMARIZE to Icons.Rounded.Functions,
    AnalysisActions.MEASURE to Icons.Rounded.SquareFoot,
    AnalysisActions.NEAREST to Icons.Rounded.NearMe,
    AnalysisActions.CLUSTER to Icons.Rounded.BubbleChart,
    AnalysisActions.ELLIPSE to Icons.Rounded.PanoramaFishEye,
    AnalysisActions.LINE_LENGTH to Icons.Rounded.Straighten,
    AnalysisActions.CONTOUR to Icons.Rounded.Waves,
    AnalysisActions.SAMPLE to Icons.Rounded.Colorize,
    AnalysisActions.SLOPE to Icons.Rounded.ChangeHistory,
    AnalysisActions.PROFILE to Icons.AutoMirrored.Rounded.ShowChart,
    AnalysisActions.ZONAL to Icons.Rounded.StackedBarChart,
    AnalysisActions.CLIMB to Icons.Rounded.Hiking,
    AnalysisActions.RELIEF to Icons.Rounded.Landscape,
    AnalysisActions.IDW to Icons.Rounded.Grain,
    AnalysisActions.ROUTE to Icons.Rounded.Route,
    AnalysisActions.APPARENT_DIP to Icons.Rounded.Architecture,
    AnalysisActions.ATTITUDE_MEAN to Icons.Rounded.CompassCalibration,
    AnalysisActions.FOLD_AXIS to Icons.Rounded.Looks,
)

/** The analysis tools by menu group, in the groups' order and the tools' own; a group with no tool is left out. */
fun toolsByGroup(): List<Pair<String, List<ActionSpec>>> =
    AnalysisActions.GROUP_ORDER.mapNotNull { group ->
        AnalysisActions.SPECS.filter { AnalysisActions.GROUPS[it.id] == group }.takeIf { it.isNotEmpty() }?.let { group to it }
    }

/**
 * The analysis tools as the menu lists them: a group each of overlay,
 * shapes, checks, statistics, elevation and geology, in that order, and then
 * the raster tools ([rasterGroup]), each
 * tool under an icon of its own; a group with no tool yet is left out. A tap
 * on a tool [open]s it.
 */
@Composable
fun analysisGroups(open: (ActionSpec) -> Unit): List<MenuGroup> =
    toolsByGroup().map { (group, specs) ->
        MenuGroup(
            stringResource(ToolNames.GROUPS.getValue(group)),
            GROUP_ICONS.getValue(group),
            specs.map { spec -> MenuTool(stringResource(ToolNames.TOOLS.getValue(spec.id)), TOOL_ICONS.getValue(spec.id)) { open(spec) } },
        )
    } + rasterGroup(open)

/**
 * The form of analysis tool [spec], over the open project's vector layers
 * ([layers], as project.current lists them, each with its fields read from
 * layer.info) and its DEMs ([rasters] of a single band whose file is
 * there). When the tool has made its layer, [onRan] gets the project as the
 * tool describes it; then [onTable] and [onZoom] get the layer whose table to
 * open or which to show in full, [onProfile] that of a profile whose chart to show, [onRaster] the raster a raster tool made, to show in full.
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
    onTable: (String) -> Unit,
    onZoom: (String) -> Unit,
    onProfile: (String) -> Unit = {},
    given: Map<String, JsonElement?> = emptyMap(),
    title: String? = null,
    onRaster: (String) -> Unit = {},
) {
    val raster = isRasterTool(spec)
    val makesRaster = raster && spec.id != RasterTools.POLYGONIZE
    var formLayers by remember(spec) { mutableStateOf<List<FormLayer>?>(null) }
    LaunchedEffect(spec, layers, rasters) {
        val vectors = layers.mapNotNull { layer ->
            val name = (layer["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val info = (graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", name) }) as? Outcome.Done)?.output as? JsonObject
            FormLayer.of(layer, info)
        }
        formLayers = vectors + rasters.filter { !it.missing }.map { FormLayer(it.name, if (it.single) FormLayer.Shape.DEM else FormLayer.Shape.IMAGE) }
    }
    val shown = formLayers ?: return
    ToolDialog(
        spec = spec,
        title = title ?: stringResource(ToolNames.TOOLS[spec.id] ?: RasterToolNames.TOOLS.getValue(spec.id)),
        layers = shown,
        run = { params ->
            graph.invoke(spec.id, params).also { if (it is Outcome.Done) onRan(it.output.jsonObject) }
        },
        onDismiss = onDismiss,
        label = { name -> (if (raster) RasterToolNames.param(spec.id, name) else ToolNames.param(spec.id, name))?.let { stringResource(it) } ?: name },
        option = { name, value -> (if (raster) RasterToolNames.option(name, value) else ToolNames.option(spec.id, name, value))?.let { stringResource(it) } ?: value },
        hint = { name -> if (raster) RasterToolNames.hint(spec.id, name)?.let { stringResource(it) } else null },
        below = { params -> if (raster) RasterSizeLine(graph, spec, params) },
        made = if (makesRaster) R.string.raster_made else R.string.tool_made,
        crsField = { label, srs, pick -> CrsField(graph, srs, pick, label = label) },
        next = { result ->
            // Each closes the dialog first: the map or the table it goes to is under it.
            fun closing(go: (String) -> Unit): (String) -> Unit = { layer -> onDismiss(); go(layer) }
            if (makesRaster) listOfNotNull(result.layer?.let { made -> ToolStep(R.string.zoom_to_layer) { onDismiss(); onRaster(made) } })
            else nextSteps(spec.id, result, closing(onProfile), closing(onTable), closing(onZoom))
        },
        given = given,
    )
}

/**
 * What to do with what tool [id] came to: a profile's chart, then the new
 * layer's table and its place on the map; nothing for one that made no layer.
 * Of several layers it is the first, the one the dialog names.
 */
internal fun nextSteps(id: String, result: ToolResult, profile: (String) -> Unit, table: (String) -> Unit, zoom: (String) -> Unit): List<ToolStep> {
    val layer = result.layer ?: return emptyList()
    return listOfNotNull(
        ToolStep(R.string.profile_show) { profile(layer) }.takeIf { id == AnalysisActions.PROFILE },
        ToolStep(R.string.tool_open_table) { table(layer) },
        ToolStep(R.string.zoom_to_layer) { zoom(layer) },
    )
}

/**
 * Features of layer [layer] saved as a new layer, those its [filter] shows or
 * those picked by hand ([fids]): the extract tool, which asks here only what
 * to call it. [onRan], [onTable] and [onZoom] are as [AnalysisDialog]'s.
 */
@Composable
fun ExtractDialog(graph: AppGraph, layer: String, filter: String? = null, fids: List<Long>? = null, onRan: suspend (JsonObject) -> Unit, onDismiss: () -> Unit, onTable: (String) -> Unit, onZoom: (String) -> Unit) {
    AnalysisDialog(
        graph, AnalysisActions.SPECS.first { it.id == AnalysisActions.EXTRACT }, layers = emptyList(), rasters = emptyList(), onRan = onRan, onDismiss = onDismiss,
        onTable = onTable, onZoom = onZoom,
        given = mapOf(
            "layer" to JsonPrimitive(layer),
            "filter" to filter?.let(::JsonPrimitive),
            "fids" to fids?.let { JsonArray(it.map(::JsonPrimitive)) },
        ),
        title = if (fids != null) pluralStringResource(R.plurals.extract_picked_title, fids.size, fids.size) else stringResource(R.string.extract_filtered),
    )
}
