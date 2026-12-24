package org.geocrew.android

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.CropRotate
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.FilterBAndW
import androidx.compose.material.icons.rounded.FilterHdr
import androidx.compose.material.icons.rounded.FlipToFront
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Texture
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Outcome
import org.geocrew.storage.RasterActions
import org.geocrew.storage.RasterTools

/** What the raster tools ([RasterTools]), their parameters and choices are called, as [ToolNames] has the analysis tools'. */
object RasterToolNames {
    val TOOLS: Map<String, Int> = mapOf(
        RasterTools.CLIP to R.string.raster_clip,
        RasterTools.MOSAIC to R.string.raster_mosaic,
        RasterTools.REPROJECT to R.string.raster_reproject,
        RasterTools.RESIZE to R.string.raster_resize,
        RasterTools.CALC to R.string.raster_calc,
        RasterTools.POLYGONIZE to R.string.raster_polygonize,
        RasterTools.RASTERIZE to R.string.raster_rasterize,
        RasterTools.FILL to R.string.raster_fill,
        RasterTools.SIEVE to R.string.raster_sieve,
        RasterTools.VIEWSHED to R.string.raster_viewshed,
        RasterTools.SLOPE to R.string.raster_slope,
        RasterTools.ASPECT to R.string.raster_aspect,
        RasterTools.ROUGHNESS to R.string.raster_roughness,
        RasterTools.TPI to R.string.raster_tpi,
        RasterTools.TRI to R.string.raster_tri,
        RasterTools.HILLSHADE to R.string.raster_hillshade_map,
    )

    internal val ICONS: Map<String, ImageVector> = mapOf(
        RasterTools.CLIP to Icons.Rounded.CropRotate,
        RasterTools.MOSAIC to Icons.Rounded.Dashboard,
        RasterTools.REPROJECT to Icons.Rounded.Translate,
        RasterTools.RESIZE to Icons.Rounded.AspectRatio,
        RasterTools.CALC to Icons.Rounded.Calculate,
        RasterTools.POLYGONIZE to Icons.Rounded.FlipToFront,
        RasterTools.RASTERIZE to Icons.Rounded.GridView,
        RasterTools.FILL to Icons.Rounded.Healing,
        RasterTools.SIEVE to Icons.Rounded.BlurOn,
        RasterTools.VIEWSHED to Icons.Rounded.Visibility,
        RasterTools.SLOPE to Icons.Rounded.SignalCellularAlt,
        RasterTools.ASPECT to Icons.Rounded.Navigation,
        RasterTools.ROUGHNESS to Icons.Rounded.FilterHdr,
        RasterTools.TPI to Icons.Rounded.Compress,
        RasterTools.TRI to Icons.Rounded.Texture,
        RasterTools.HILLSHADE to Icons.Rounded.FilterBAndW,
    )

    private val PARAMS: Map<String, Int> = mapOf(
        "raster" to R.string.raster_param_raster,
        "${RasterTools.CALC}/raster" to R.string.raster_param_a,
        "b" to R.string.raster_param_b,
        "c" to R.string.raster_param_c,
        "formula" to R.string.raster_param_formula,
        "rasters" to R.string.raster_param_rasters,
        "area" to R.string.raster_param_area,
        "only_box" to R.string.raster_param_only_box,
        "srs" to R.string.raster_param_srs,
        "method" to R.string.raster_param_method,
        "metres" to R.string.raster_param_metres,
        "every" to R.string.raster_param_every,
        "diagonal" to R.string.raster_param_diagonal,
        "layer" to R.string.raster_param_layer,
        "${RasterTools.VIEWSHED}/layer" to R.string.raster_param_eyes,
        "field" to R.string.raster_param_field,
        "all_touched" to R.string.raster_param_all_touched,
        "cells" to R.string.raster_param_cells,
        "smooth" to R.string.raster_param_smooth,
        "size" to R.string.raster_param_size,
        "eye" to R.string.raster_param_eye,
        "far" to R.string.raster_param_far,
        "target" to R.string.raster_param_target,
        "unit" to R.string.raster_param_unit,
        "algorithm" to R.string.raster_param_algorithm,
        "azimuth" to R.string.raster_param_azimuth,
        "altitude" to R.string.raster_param_altitude,
        "exaggeration" to R.string.raster_param_exaggeration,
        "name" to R.string.raster_param_name,
        "${RasterTools.POLYGONIZE}/name" to R.string.analysis_param_name,
    )

    private val OPTIONS: Map<String, Int> = mapOf(
        "method/${RasterTools.AUTO}" to R.string.raster_method_auto,
        "method/nearest" to R.string.raster_method_nearest,
        "method/bilinear" to R.string.raster_method_bilinear,
        "method/cubic" to R.string.raster_method_cubic,
        "method/average" to R.string.raster_method_average,
        "method/mode" to R.string.raster_method_mode,
        "unit/degree" to R.string.raster_unit_degree,
        "unit/percent" to R.string.raster_unit_percent,
        "algorithm/Riley" to R.string.raster_algorithm_riley,
        "algorithm/Wilson" to R.string.raster_algorithm_wilson,
    )

    /** A line under a parameter that its name alone does not explain. */
    private val HINTS: Map<String, Int> = mapOf(
        "formula" to R.string.raster_hint_formula,
        "method" to R.string.raster_hint_method,
        "rasters" to R.string.raster_hint_rasters,
        "every" to R.string.raster_hint_every,
        "${RasterTools.RASTERIZE}/field" to R.string.raster_hint_field,
        "cells" to R.string.raster_hint_cells,
        "${RasterTools.VIEWSHED}/layer" to R.string.raster_hint_eyes,
        "target" to R.string.raster_hint_target,
        "size" to R.string.raster_hint_size,
        "exaggeration" to R.string.raster_hint_exaggeration,
    )

    val FAILURES: Map<String, Int> = mapOf(
        RasterTools.GONE to R.string.raster_failed_gone,
        RasterTools.CLOSED to R.string.raster_failed_closed,
        RasterTools.FAILED to R.string.raster_failed_other,
        RasterTools.OUT_OF_MEMORY to R.string.raster_failed_out_of_memory,
        RasterTools.APART to R.string.raster_failed_apart,
        RasterTools.NOT_ALIKE to R.string.raster_failed_not_alike,
        RasterTools.NO_GAPS to R.string.raster_failed_no_gaps,
        RasterTools.NOT_CLASSES to R.string.raster_failed_not_classes,
        RasterTools.TOO_MANY_KINDS to R.string.raster_failed_too_many_kinds,
        RasterTools.TOO_MANY_EYES to R.string.raster_failed_too_many_eyes,
        RasterTools.SAME_CRS to R.string.raster_failed_same_crs,
        RasterTools.ALL_EMPTY to R.string.raster_failed_all_empty,
        RasterTools.NO_RASTER_IN_IT to R.string.raster_failed_no_raster_in_it,
        RasterTools.RASTER_NOT_GIVEN to R.string.raster_failed_raster_not_given,
        RasterActions.NO_SPACE to R.string.raster_failed_no_space,
        RasterActions.NO_WRITING to R.string.raster_failed_no_writing,
        "formula_empty" to R.string.raster_failed_formula_empty,
        "formula_unknown_name" to R.string.raster_failed_formula_name,
        "formula_unexpected" to R.string.raster_failed_formula_unexpected,
        "formula_arguments" to R.string.raster_failed_formula_arguments,
    )

    @StringRes
    fun param(tool: String, name: String): Int? = PARAMS["$tool/$name"] ?: PARAMS[name]

    @StringRes
    fun option(name: String, value: String): Int? = OPTIONS["$name/$value"]

    @StringRes
    fun hint(tool: String, name: String): Int? = HINTS["$tool/$name"] ?: HINTS[name].takeIf { name != "field" }
}

/** Whether [spec] is one of the raster tools. */
internal fun isRasterTool(spec: ActionSpec): Boolean = spec.id in RasterToolNames.TOOLS

/** The raster tools as the menu lists them, a group of their own. */
@Composable
internal fun rasterGroup(open: (ActionSpec) -> Unit): MenuGroup = MenuGroup(
    stringResource(R.string.raster_tools), Icons.Rounded.Layers,
    RasterTools.SPECS.map { spec -> MenuTool(stringResource(RasterToolNames.TOOLS.getValue(spec.id)), RasterToolNames.ICONS.getValue(spec.id)) { open(spec) } },
)

/** How big the raster tool [spec] would make with [params] (null while the form is not filled in) is, and whether the phone has room for it; worked out a moment after the last change. */
@Composable
internal fun RasterSizeLine(graph: AppGraph, spec: ActionSpec, params: JsonObject?) {
    var said by remember(spec) { mutableStateOf<JsonObject?>(null) }
    LaunchedEffect(spec, params) {
        said = null
        if (params == null) return@LaunchedEffect
        delay(600)
        // What would refuse the run says so when it is run.
        said = (graph.invoke(RasterTools.SIZE, buildJsonObject { put("tool", spec.id); put("params", params) }) as? Outcome.Done)?.output as? JsonObject
    }
    val size = said ?: return
    fun number(key: String) = (size[key] as? JsonPrimitive)?.longOrNull ?: 0L
    val context = LocalContext.current
    fun room(bytes: Long) = Formatter.formatFileSize(context, bytes)
    val (bytes, free) = number("bytes") to number("free")
    if ((size["makes_areas"] as? JsonPrimitive)?.booleanOrNull == true) return
    val fits = bytes <= free
    Text(
        stringResource(if (fits) R.string.raster_size else R.string.raster_size_too_big, number("width"), number("height"), room(bytes), room(free)),
        style = MaterialTheme.typography.bodySmall, color = if (fits) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
    )
}
