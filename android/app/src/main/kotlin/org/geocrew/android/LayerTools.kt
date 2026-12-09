package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Architecture
import androidx.compose.material.icons.rounded.Adjust
import androidx.compose.material.icons.rounded.AutoAwesomeMosaic
import androidx.compose.material.icons.rounded.BorderOuter
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.CropDin
import androidx.compose.material.icons.rounded.DashboardCustomize
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileCopy
import androidx.compose.material.icons.rounded.FormatShapes
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.HorizontalRule
import androidx.compose.material.icons.rounded.Numbers
import androidx.compose.material.icons.rounded.LinearScale
import androidx.compose.material.icons.rounded.Pentagon
import androidx.compose.material.icons.rounded.SquareFoot
import androidx.compose.material.icons.rounded.PinDrop
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.ScatterPlot
import androidx.compose.material.icons.rounded.SwapCalls
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.Numbers
import org.geocrew.storage.MAX_GAP_METRES
import org.geocrew.storage.MAX_HOLE_AREA
import org.geocrew.storage.Workspace

/**
 * A layer's lines and areas made valid (the tool 修复几何 under 分析): the
 * layer and the new layer's name, named after the layer until the user types
 * their own. Made with the action layer.make_valid from what is saved;
 * [onDone] gets the project as it is then and the new layer's name.
 */
@Composable
fun MakeValidDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.MAKE_VALID, Icons.Rounded.Healing, R.string.tool_make_valid, R.string.valid_name, R.string.valid_body,
        R.string.simplify_no_layers, R.string.valid_failed, onDismiss, onDone,
    )

/**
 * A layer's multi-part features split into one feature a part (the tool
 * 拆成单部分 under 分析), with the action layer.explode; as [MakeValidDialog].
 */
@Composable
fun ExplodeDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.EXPLODE, Icons.Rounded.ScatterPlot, R.string.tool_explode, R.string.explode_name, R.string.explode_body,
        R.string.explode_no_layers, R.string.explode_failed, onDismiss, onDone,
    )

/**
 * A layer's features with the X and Y of every vertex swapped (the tool
 * 互换 XY under 分析), for data written with latitude and longitude the wrong
 * way round, with the action layer.swap_xy; as [MakeValidDialog].
 */
@Composable
fun SwapDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.SWAP_XY, Icons.Rounded.SwapHoriz, R.string.tool_swap, R.string.swap_name, R.string.swap_body,
        R.string.swap_no_layers, R.string.swap_failed, onDismiss, onDone,
    )

/**
 * What can be measured of each feature of a layer (the tool 计算几何属性 under
 * 分析): longitude and latitude, length, or area and perimeter, in fields
 * named in the app's language, in a new layer made with the action
 * layer.measure; as [MakeValidDialog].
 */
@Composable
fun MeasureFieldsDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.MEASURE, Icons.Rounded.Numbers, R.string.tool_measure_fields, R.string.measure_fields_name,
        R.string.measure_fields_body, R.string.swap_no_layers, R.string.measure_fields_failed, onDismiss, onDone,
        language = true,
    )

/**
 * A point at the centre of each line or area of a layer (the tool 转中心点
 * under 分析), with its values, in a new layer of points made with the action
 * layer.centroids; as [MakeValidDialog], for layers of lines and areas. A
 * switch, off at first, keeps each point within its area or on its line.
 */
@Composable
fun CentroidsDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.CENTROIDS, Icons.Rounded.CenterFocusStrong, R.string.tool_centroids, R.string.centroids_name,
        R.string.centroids_body, R.string.simplify_no_layers, R.string.centroids_failed, onDismiss, onDone,
        option = "inside", optionLabel = R.string.centroids_inside, optionHint = R.string.centroids_inside_hint,
    )

/** What [DedupeDialog] says for each failure of layer.dedupe that is not a fault. */
val dedupeProblems: Map<String, Int> = mapOf(
    Workspace.NO_DUPLICATES to R.string.dedupe_none,
    Workspace.NOTHING_TO_SIMPLIFY to R.string.dedupe_empty,
)

/**
 * A layer less the features that repeat one before them (the tool 去掉重复要素
 * under 分析), in a new layer made with the action layer.dedupe; as
 * [MakeValidDialog], for layers of any kind. A switch, off at first, counts
 * the same place as a repeat whatever the values.
 */
@Composable
fun DedupeDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.DEDUPE, Icons.Rounded.FileCopy, R.string.tool_dedupe, R.string.dedupe_name,
        R.string.dedupe_body, R.string.swap_no_layers, R.string.dedupe_failed, onDismiss, onDone,
        problems = dedupeProblems, option = "shape_only", optionLabel = R.string.dedupe_shape_only, optionHint = R.string.dedupe_shape_only_hint,
    )

/** What [FillHolesDialog] says for each failure of layer.fill_holes that is not a fault. */
val fillHolesProblems: Map<String, Int> = mapOf(
    Workspace.NO_HOLES to R.string.fill_holes_none,
    Workspace.NOT_AREAS to R.string.boundaries_no_layers,
    Workspace.NOTHING_TO_SIMPLIFY to R.string.fill_holes_empty,
)

/**
 * The area typed for 填孔 in square metres: null when nothing is typed (every
 * hole is filled), NaN for what is not a number more than 0 and at most
 * [MAX_HOLE_AREA].
 */
fun holeArea(text: String): Double? =
    if (text.isBlank()) null else Numbers.double(text)?.takeIf { it > 0 && it <= MAX_HOLE_AREA } ?: Double.NaN

/**
 * The areas of a layer with their holes filled (the tool 填孔 under 分析),
 * all of them or only those smaller than the area typed, in a new layer made
 * with the action layer.fill_holes; as [MakeValidDialog], for layers of areas.
 */
@Composable
fun FillHolesDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.FILL_HOLES, Icons.Rounded.Pentagon, R.string.tool_fill_holes, R.string.fill_holes_name,
        R.string.fill_holes_body, R.string.boundaries_no_layers, R.string.fill_holes_failed, onDismiss, onDone,
        problems = fillHolesProblems, holes = true,
    )

/** What [DropSmallDialog] says for each failure of layer.drop_small that is not a fault. */
val dropSmallProblems: Map<String, Int> = mapOf(
    Workspace.NO_SMALL_AREAS to R.string.drop_small_none,
    Workspace.NOT_AREAS to R.string.boundaries_no_layers,
    Workspace.NOTHING_TO_SIMPLIFY to R.string.fill_holes_empty,
)

/**
 * A layer of areas less those under an area typed in square metres (the tool
 * 去掉小面 under 分析), in a new layer made with the action layer.drop_small;
 * as [FillHolesDialog], but the area must be given.
 */
@Composable
fun DropSmallDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.DROP_SMALL, Icons.Rounded.DeleteSweep, R.string.tool_drop_small, R.string.drop_small_name,
        R.string.drop_small_body, R.string.boundaries_no_layers, R.string.drop_small_failed, onDismiss, onDone,
        problems = dropSmallProblems, smallAreas = true,
    )

/** What [ReprojectDialog] says for each failure of layer.reproject that is not a fault. */
val reprojectProblems: Map<String, Int> = mapOf(
    Workspace.SAME_CRS to R.string.reproject_same,
    Workspace.UNKNOWN_CRS to R.string.reproject_unknown,
    Workspace.NOTHING_TO_SIMPLIFY to R.string.reproject_empty,
)

/**
 * A layer with its features moved into another CRS (the tool 转换坐标系
 * under 分析), in a new layer made with the action layer.reproject; as
 * [MakeValidDialog], for layers of any kind, with a CRS to pick before it can
 * be made.
 */
@Composable
fun ReprojectDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.REPROJECT, Icons.Rounded.Public, R.string.tool_reproject, R.string.reproject_name,
        R.string.reproject_body, R.string.swap_no_layers, R.string.reproject_failed, onDismiss, onDone,
        problems = reprojectProblems, crs = true,
    )

/** What [CoordinateFieldsDialog] says for each failure of layer.coordinate_fields that is not a fault. */
val coordinateFieldsProblems: Map<String, Int> = mapOf(
    Workspace.UNKNOWN_CRS to R.string.reproject_unknown,
    Workspace.NOTHING_TO_SIMPLIFY to R.string.reproject_empty,
    Workspace.NOT_POINTS to R.string.coordinate_fields_not_points,
)

/**
 * A copy of a point layer with each point's coordinates in a CRS picked as
 * two more fields (the tool 添加坐标字段 under 分析), such as Gauss-Krüger
 * coordinates for points kept in longitude and latitude, made with the action
 * layer.coordinate_fields; as [ReprojectDialog], for layers of points.
 */
@Composable
fun CoordinateFieldsDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.COORDINATE_FIELDS, Icons.Rounded.PinDrop, R.string.tool_coordinate_fields,
        R.string.coordinate_fields_name, R.string.coordinate_fields_body, R.string.point_lines_no_layers,
        R.string.coordinate_fields_failed, onDismiss, onDone,
        language = true, problems = coordinateFieldsProblems, crs = true, crsLabel = R.string.coordinate_fields_crs,
    )

/**
 * A point at each vertex of the lines or areas of a layer (the tool 折点转点
 * under 分析), with its values and its place along the feature, in a new
 * layer of points made with the action layer.vertices; as [MakeValidDialog],
 * for layers of lines and areas, the field named in the app's language.
 */
@Composable
fun VerticesDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.VERTICES, Icons.Rounded.Grain, R.string.tool_vertices, R.string.vertices_name,
        R.string.vertices_body, R.string.simplify_no_layers, R.string.vertices_failed, onDismiss, onDone,
        language = true,
    )

/**
 * The edges of each area of a layer as lines (the tool 面转线 under 分析),
 * with its values, in a new layer of lines made with the action
 * layer.boundaries; as [MakeValidDialog], for layers of areas.
 */
@Composable
fun BoundariesDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.BOUNDARIES, Icons.Rounded.BorderOuter, R.string.tool_boundaries, R.string.boundaries_name,
        R.string.boundaries_body, R.string.boundaries_no_layers, R.string.boundaries_failed, onDismiss, onDone,
    )

/**
 * The Thiessen polygon of each point of a layer (the tool 泰森多边形 under
 * 分析), with its values, in a new layer of areas made with the action
 * layer.voronoi; as [MakeValidDialog], for layers of points. [onDone] gets
 * what the action gave, with how many points were left out ([leftOut]).
 */
@Composable
fun VoronoiDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.VORONOI, Icons.Rounded.AutoAwesomeMosaic, R.string.tool_voronoi, R.string.voronoi_name,
        R.string.voronoi_body, R.string.nearest_no_layers, R.string.voronoi_failed, onDismiss, onDone,
        problems = mapOf(Workspace.TOO_MANY_POINTS to R.string.voronoi_too_many),
    )

/** What [ShapeDialog] says for each failure of layer.shape that is not a fault. */
val shapeProblems: Map<String, Int> = mapOf(
    Workspace.NOT_AREAS to R.string.boundaries_no_layers,
    Workspace.NOTHING_TO_SIMPLIFY to R.string.shape_none,
)

/**
 * A copy of a layer of areas with how round and how long each is and which
 * way it runs (the tool 形状指标 under 分析), made with the action
 * layer.shape; as [MakeValidDialog], for layers of areas, the fields named in
 * the app's language.
 */
@Composable
fun ShapeDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.SHAPE, Icons.Rounded.SquareFoot, R.string.tool_shape, R.string.shape_name,
        R.string.shape_body, R.string.boundaries_no_layers, R.string.shape_failed, onDismiss, onDone,
        language = true, problems = shapeProblems,
    )

/** What [ChordsDialog] says for each failure of layer.chords that is not a fault. */
val chordsProblems: Map<String, Int> = mapOf(
    Workspace.NOT_LINES to R.string.lines_to_areas_no_layers,
    Workspace.NOTHING_TO_SIMPLIFY to R.string.chords_none,
)

/**
 * A straight line from the start to the end of each line of a layer (the
 * tool 首尾连线 under 分析), with its values, the straight distance, the
 * length, the sinuosity and the bearing, in a new layer of lines made with
 * the action layer.chords; as [MakeValidDialog], for layers of lines, the
 * fields named in the app's language.
 */
@Composable
fun ChordsDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.CHORDS, Icons.Rounded.HorizontalRule, R.string.tool_chords, R.string.chords_name,
        R.string.chords_body, R.string.lines_to_areas_no_layers, R.string.chords_failed, onDismiss, onDone,
        language = true, problems = chordsProblems,
    )

/** What [InscribedDialog] says for each failure of layer.inscribed that is not a fault. */
val inscribedProblems: Map<String, Int> = mapOf(
    Workspace.NOT_AREAS to R.string.boundaries_no_layers,
    Workspace.NOTHING_TO_SIMPLIFY to R.string.inscribed_none,
)

/**
 * The largest circle inside each area of a layer (the tool 最大内切圆 under
 * 分析), with its values and its radius in metres, in a new layer of areas
 * made with the action layer.inscribed; as [MakeValidDialog], for layers of
 * areas, the field named in the app's language.
 */
@Composable
fun InscribedDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.INSCRIBED, Icons.Rounded.Adjust, R.string.tool_inscribed, R.string.inscribed_name,
        R.string.inscribed_body, R.string.boundaries_no_layers, R.string.inscribed_failed, onDismiss, onDone,
        language = true, problems = inscribedProblems,
    )

/** What [EndpointsDialog] says for each failure of layer.endpoints that is not a fault. */
val endpointsProblems: Map<String, Int> = mapOf(
    Workspace.NOTHING_TO_SIMPLIFY to R.string.endpoints_none,
)

/**
 * The start and end of each line of a layer as points (the tool 线端点转点
 * under 分析), with its values and which end, in a new layer of points made
 * with the action layer.endpoints; as [MakeValidDialog], for layers of
 * lines, the field named in the app's language.
 */
@Composable
fun EndpointsDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.ENDPOINTS, Icons.Rounded.LinearScale, R.string.tool_endpoints, R.string.endpoints_name,
        R.string.endpoints_body, R.string.lines_to_areas_no_layers, R.string.endpoints_failed, onDismiss, onDone,
        language = true, problems = endpointsProblems,
    )

/** What [OrientedBoxDialog] says for each failure of layer.oriented_box that is not a fault. */
val orientedBoxProblems: Map<String, Int> = mapOf(
    Workspace.NOTHING_TO_SIMPLIFY to R.string.oriented_box_none,
)

/**
 * The smallest turned rectangle around each line or area of a layer (the
 * tool 最小外接矩形 under 分析), with its values, length, width and azimuth,
 * in a new layer of areas made with the action layer.oriented_box; as
 * [MakeValidDialog], for layers of lines and areas, the fields named in the
 * app's language. [onDone] gets what the action gave, with how many features
 * were left out ([leftOut]).
 */
@Composable
fun OrientedBoxDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.ORIENTED_BOX, Icons.Rounded.CropDin, R.string.tool_oriented_box, R.string.oriented_box_name,
        R.string.oriented_box_body, R.string.simplify_no_layers, R.string.oriented_box_failed, onDismiss, onDone,
        language = true, problems = orientedBoxProblems,
        option = "whole", optionLabel = R.string.oriented_box_whole, optionHint = R.string.oriented_box_whole_hint,
    )

/** What [MinCircleDialog] says for each failure of layer.min_circle that is not a fault. */
val minCircleProblems: Map<String, Int> = mapOf(
    Workspace.NOTHING_TO_SIMPLIFY to R.string.min_circle_none,
)

/**
 * The smallest circle around each line or area of a layer (the tool 最小外接圆
 * under 分析), with its values and radius, in a new layer of areas made with
 * the action layer.min_circle; as [MakeValidDialog], for layers of lines and
 * areas, the field named in the app's language. [onDone] gets what the action
 * gave, with how many features were left out ([leftOut]).
 */
@Composable
fun MinCircleDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.MIN_CIRCLE, Icons.Rounded.Adjust, R.string.tool_min_circle, R.string.min_circle_name,
        R.string.min_circle_body, R.string.simplify_no_layers, R.string.min_circle_failed, onDismiss, onDone,
        language = true, problems = minCircleProblems,
        option = "whole", optionLabel = R.string.min_circle_whole, optionHint = R.string.min_circle_whole_hint,
    )

/** What [DelaunayDialog] says for each failure of layer.delaunay that is not a fault. */
val delaunayProblems: Map<String, Int> = mapOf(
    Workspace.TOO_MANY_POINTS to R.string.voronoi_too_many,
    Workspace.NOTHING_TO_SIMPLIFY to R.string.delaunay_no_area,
)

/**
 * The Delaunay triangles between the points of a layer (the tool Delaunay
 * 三角网 under 分析), numbered, in a new layer of areas made with the action
 * layer.delaunay; as [MakeValidDialog], for layers of points, the field
 * named in the app's language. [onDone] gets what the action gave, with how
 * many points were left out ([leftOut]).
 */
@Composable
fun DelaunayDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.DELAUNAY, Icons.Rounded.AutoAwesomeMosaic, R.string.tool_delaunay, R.string.delaunay_name,
        R.string.delaunay_body, R.string.nearest_no_layers, R.string.delaunay_failed, onDismiss, onDone,
        language = true, problems = delaunayProblems,
    )

/**
 * The box around each line or area of a layer (the tool 外接矩形 under 分析),
 * with its values, in a new layer of areas made with the action
 * layer.envelope; as [MakeValidDialog]. [onDone] gets what the action gave,
 * with how many features were left out ([leftOut]); a switch makes one box
 * around the whole layer instead.
 */
@Composable
fun EnvelopeDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.ENVELOPE, Icons.Rounded.CropDin, R.string.tool_envelope, R.string.envelope_name,
        R.string.envelope_body, R.string.simplify_no_layers, R.string.envelope_failed, onDismiss, onDone,
        option = "whole", optionLabel = R.string.envelope_whole, optionHint = R.string.envelope_whole_hint,
    )

/**
 * The lines of a layer each running the other way (the tool 反转线方向 under
 * 分析), with their values, in a new layer of lines made with the action
 * layer.reverse; as [MakeValidDialog], for layers of lines.
 */
@Composable
fun ReverseDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.REVERSE, Icons.Rounded.SwapCalls, R.string.tool_reverse, R.string.reverse_name,
        R.string.reverse_body, R.string.lines_to_areas_no_layers, R.string.reverse_failed, onDismiss, onDone,
    )

/**
 * Each segment of the lines and areas of a layer as a line of its own (the
 * tool 拆成线段 under 分析), with its values, its place along the feature, its
 * bearing and its length in fields named in the app's language, in a new
 * layer of lines made with the action layer.segments; as [MakeValidDialog].
 */
@Composable
fun SegmentsDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.SEGMENTS, Icons.Rounded.HorizontalRule, R.string.tool_segments, R.string.segments_name,
        R.string.segments_body, R.string.simplify_no_layers, R.string.segments_failed, onDismiss, onDone,
        language = true,
        problems = mapOf(Workspace.TOO_MANY_POINTS to R.string.segments_too_many),
    )

/**
 * The area inside each closed line of a layer (the tool 线转面 under 分析),
 * with its values, in a new layer of areas made with the action
 * layer.lines_to_areas; as [MakeValidDialog], for layers of lines. [onDone]
 * gets what the action gave, with how many lines were left out.
 */
@Composable
fun LinesToAreasDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.LINES_TO_AREAS, Icons.Rounded.FormatShapes, R.string.tool_lines_to_areas, R.string.lines_to_areas_name,
        R.string.lines_to_areas_body, R.string.lines_to_areas_no_layers, R.string.lines_to_areas_failed, onDismiss, onDone,
        problems = mapOf(Workspace.NO_CLOSED_LINE to R.string.lines_to_areas_none_closed),
    )

/** How many lines turning lines into areas left out, from what the action layer.lines_to_areas gave. */
fun leftOut(output: JsonObject): Int = (output["left_out"] as? JsonPrimitive)?.intOrNull ?: 0

/**
 * Where a layer's lines and areas are not valid (the tool 检查几何 under 分析):
 * a new layer of points, each with the feature's values and the reason in the
 * app's language, made with the action layer.check; as [MakeValidDialog], and
 * saying so when nothing is wrong.
 */
@Composable
fun CheckDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.CHECK, Icons.Rounded.ErrorOutline, R.string.tool_check, R.string.check_name, R.string.check_body,
        R.string.simplify_no_layers, R.string.check_failed, onDismiss, onDone,
        language = true, problems = checkProblems,
    )

/**
 * Where the areas of a layer do not fit together (the tool 检查缝隙和重叠
 * under 分析): overlaps, edges that nearly meet, and gaps narrower than the
 * width typed, as a new layer of lines, with the action layer.check_coverage.
 */
@Composable
fun CoverageDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.COVERAGE, Icons.Rounded.DashboardCustomize, R.string.tool_coverage, R.string.coverage_name, R.string.coverage_body,
        R.string.coverage_no_layers, R.string.coverage_failed, onDismiss, onDone,
        problems = mapOf(Workspace.ALL_VALID to R.string.coverage_all_valid), gap = true,
    )

/**
 * The areas of a layer made to fit together (the tool 修复缝隙和重叠 under
 * 分析): overlaps given to a neighbour, gaps narrower than the width typed
 * filled, as a new layer, with the action layer.clean_coverage.
 */
@Composable
fun CleanCoverageDialog(graph: AppGraph, layers: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) =
    NewLayerDialog(
        graph, layers, Workspace.CLEAN_COVERAGE, Icons.Rounded.Architecture, R.string.tool_clean_coverage, R.string.clean_name, R.string.clean_body,
        R.string.coverage_no_layers, R.string.clean_failed, onDismiss, onDone,
        gap = true, gapHint = R.string.clean_gap_hint,
    )

/** A gap width as typed, in metres: from 0 to [MAX_GAP_METRES]; null for anything else. */
fun gapMetres(text: String): Double? = Numbers.double(text)?.takeIf { it >= 0 && it <= MAX_GAP_METRES }

/** What [CheckDialog] says for each failure of layer.check that is not a fault. */
val checkProblems: Map<String, Int> = mapOf(Workspace.ALL_VALID to R.string.check_all_valid)

/**
 * A tool under 分析 that makes a new layer from one of [layers] with [action]
 * ({layer, name}): the layer and the new layer's name, [named] after the layer
 * until the user types their own, and [body] saying what it does. With
 * [language] the action is given the app's language too; [problems] says
 * what to show for a failure code of its own. With [gap] the action is given
 * a gap width in metres too, typed by the user, with [gapHint] under it.
 * With [option] a switch, [optionLabel] with [optionHint] under it, off at
 * first, gives the action that boolean parameter when on.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewLayerDialog(
    graph: AppGraph,
    layers: List<String>,
    action: String,
    icon: ImageVector,
    title: Int,
    named: Int,
    body: Int,
    none: Int,
    failed: Int,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String) -> Unit,
    language: Boolean = false,
    problems: Map<String, Int> = emptyMap(),
    gap: Boolean = false,
    gapHint: Int = R.string.coverage_gap_hint,
    option: String? = null,
    optionLabel: Int = 0,
    optionHint: Int = 0,
    crs: Boolean = false,
    crsLabel: Int = R.string.reproject_to,
    holes: Boolean = false,
    smallAreas: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var width by remember { mutableStateOf("0") }
    var on by remember { mutableStateOf(false) }
    var srs by remember { mutableStateOf<String?>(null) }
    var pickingCrs by remember { mutableStateOf(false) }
    var area by remember { mutableStateOf("") }
    val below = if (holes || smallAreas) holeArea(area) else null
    val areaWrong = below?.isNaN() == true
    val metres = if (gap) gapMetres(width) else 0.0
    val defaultName = stringResource(named, layer.orEmpty())
    val name = typedName ?: defaultName
    val valid = layer != null && metres != null && name.isNotBlank() && !running && (!crs || srs != null) && !areaWrong && (!smallAreas || below != null)
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(icon, null) },
        title = { Text(stringResource(title)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            action,
                            buildJsonObject {
                                put("layer", l)
                                put("name", name.trim())
                                if (language) put("language", AppLanguage.speaking(context))
                                if (gap && metres != null) put("gap", metres)
                                if (option != null && on) put(option, true)
                                if (crs) srs?.let { put("srs", it) }
                                if (below != null) put("below", below)
                            },
                        )
                        running = false
                        when {
                            made is Outcome.Done -> onDone(made.output.jsonObject, name.trim())
                            made is Outcome.Failed && made.code in problems -> problem = problems.getValue(made.code)
                            made is Outcome.Failed && made.code == "unsaved" -> problem = R.string.buffer_unsaved
                            made is Outcome.Failed && made.code == Workspace.NOTHING_TO_SIMPLIFY -> problem = R.string.simplify_nothing
                            else -> problem = failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) Text(stringResource(none))
                if (layers.isNotEmpty()) Text(stringResource(R.string.stats_layer), style = MaterialTheme.typography.labelLarge)
                if (layers.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (l in layers) {
                        FilterChip(
                            selected = l == layer,
                            onClick = { layer = l; problem = null },
                            label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
                if (gap) OutlinedTextField(
                    value = width,
                    onValueChange = { width = it; problem = null },
                    label = { Text(stringResource(R.string.coverage_gap)) },
                    singleLine = true,
                    isError = metres == null,
                    supportingText = {
                        Text(if (metres == null) stringResource(R.string.coverage_gap_wrong, MAX_GAP_METRES.toInt()) else stringResource(gapHint))
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (holes || smallAreas) OutlinedTextField(
                    value = area,
                    onValueChange = { area = it; problem = null },
                    label = { Text(stringResource(if (smallAreas) R.string.drop_small_below else R.string.fill_holes_below)) },
                    singleLine = true,
                    isError = areaWrong,
                    supportingText = {
                        Text(
                            stringResource(
                                when {
                                    areaWrong && smallAreas -> R.string.drop_small_below_wrong
                                    areaWrong -> R.string.fill_holes_below_wrong
                                    smallAreas -> R.string.drop_small_below_hint
                                    else -> R.string.fill_holes_below_hint
                                },
                            ),
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (crs) {
                    val to = srs
                    if (to == null) {
                        OutlinedButton(onClick = { pickingCrs = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.reproject_pick)) }
                    } else {
                        CrsField(graph, to, onPick = { srs = it; problem = null }, label = stringResource(crsLabel))
                    }
                }
                if (option != null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(optionLabel), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(optionHint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = on, onCheckedChange = { on = it; problem = null })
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
    if (pickingCrs) {
        CrsPickerDialog(
            graph = graph,
            current = null,
            near = null,
            onPick = {
                pickingCrs = false
                graph.settings.usedCrs(it)
                srs = it
                problem = null
            },
            onDismiss = { pickingCrs = false },
        )
    }
}
