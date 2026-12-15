package org.geocrew.android

import androidx.annotation.StringRes
import org.geocrew.storage.AnalysisActions

/**
 * The names the analysis tools, their parameters and their choices go by in
 * the app (ADR 0017): a tool is written once, as its action, and named here.
 * A parameter is named by tool and name ("analysis.buffer/metres") where one
 * tool means something of its own by it, else by its name alone; an option
 * by parameter and value ("ends/round").
 */
object ToolNames {
    val TOOLS: Map<String, Int> = mapOf(
        AnalysisActions.BUFFER to R.string.analysis_buffer,
        AnalysisActions.CLIP to R.string.analysis_clip,
        AnalysisActions.ERASE to R.string.analysis_erase,
        AnalysisActions.INTERSECT to R.string.analysis_intersect,
        AnalysisActions.UNION to R.string.analysis_union,
        AnalysisActions.MERGE to R.string.analysis_merge,
        AnalysisActions.LOCATION_JOIN to R.string.analysis_join_location,
        AnalysisActions.FIELD_JOIN to R.string.analysis_join_field,
        AnalysisActions.SIMPLIFY to R.string.analysis_simplify,
        AnalysisActions.SMOOTH to R.string.analysis_smooth,
        AnalysisActions.DENSIFY to R.string.analysis_densify,
        AnalysisActions.CENTRES to R.string.analysis_centres,
        AnalysisActions.AREA_TO_LINE to R.string.analysis_area_to_line,
        AnalysisActions.LINE_TO_AREA to R.string.analysis_line_to_area,
        AnalysisActions.POINTS_TO_LINE to R.string.analysis_points_to_line,
        AnalysisActions.VERTICES to R.string.analysis_vertices,
        AnalysisActions.SPLIT_LINES to R.string.analysis_split_lines,
        AnalysisActions.BOUNDS to R.string.analysis_bounds,
        AnalysisActions.MOVE to R.string.analysis_move,
        AnalysisActions.THIESSEN to R.string.analysis_thiessen,
        AnalysisActions.GRID to R.string.analysis_grid,
        AnalysisActions.SINGLE_PARTS to R.string.analysis_single_parts,
        AnalysisActions.SPLIT_BY_FIELD to R.string.analysis_split_by_field,
        AnalysisActions.REPROJECT to R.string.analysis_reproject,
        AnalysisActions.PARALLEL to R.string.analysis_parallel,
        AnalysisActions.CHECK_GEOMETRY to R.string.analysis_check_geometry,
        AnalysisActions.REPAIR_GEOMETRY to R.string.analysis_repair_geometry,
        AnalysisActions.FILL_HOLES to R.string.analysis_fill_holes,
        AnalysisActions.DROP_SMALL to R.string.analysis_drop_small,
        AnalysisActions.DEDUPE to R.string.analysis_dedupe,
        AnalysisActions.FIELD_STATS to R.string.analysis_field_stats,
        AnalysisActions.SUMMARIZE to R.string.analysis_summarize,
        AnalysisActions.MEASURE to R.string.analysis_measure,
        AnalysisActions.NEAREST to R.string.analysis_nearest,
        AnalysisActions.CLUSTER to R.string.analysis_cluster,
        AnalysisActions.ELLIPSE to R.string.analysis_ellipse,
        AnalysisActions.LINE_LENGTH to R.string.analysis_line_length,
        AnalysisActions.POINTS_ALONG to R.string.analysis_points_along,
        AnalysisActions.CHAINAGE to R.string.analysis_chainage,
        AnalysisActions.SNAP to R.string.analysis_snap,
        AnalysisActions.CROSSINGS to R.string.analysis_crossings,
        AnalysisActions.PUSH to R.string.analysis_push,
        AnalysisActions.CONTOUR to R.string.analysis_contour,
        AnalysisActions.SAMPLE to R.string.analysis_sample,
        AnalysisActions.SLOPE to R.string.analysis_slope,
        AnalysisActions.PROFILE to R.string.analysis_profile,
        AnalysisActions.ZONAL to R.string.analysis_zonal,
    )

    val GROUPS: Map<String, Int> = mapOf(
        AnalysisActions.OVERLAY to R.string.analysis_group_overlay,
        AnalysisActions.GEOMETRY to R.string.analysis_group_geometry,
        AnalysisActions.CHECK to R.string.analysis_group_check,
        AnalysisActions.STATISTICS to R.string.analysis_group_statistics,
        AnalysisActions.ELEVATION to R.string.analysis_group_elevation,
        AnalysisActions.GEOLOGY to R.string.analysis_group_geology,
    )

    val PARAMS: Map<String, Int> = mapOf(
        "layer" to R.string.analysis_param_layer,
        "name" to R.string.analysis_param_name,
        "${AnalysisActions.BUFFER}/metres" to R.string.analysis_param_buffer_metres,
        "area" to R.string.analysis_param_area,
        "${AnalysisActions.CLIP}/area" to R.string.analysis_param_clip_area,
        "${AnalysisActions.LOCATION_JOIN}/area" to R.string.analysis_param_join_area,
        "other" to R.string.analysis_param_other,
        "matched_only" to R.string.analysis_param_matched_only,
        "${AnalysisActions.FIELD_JOIN}/other" to R.string.analysis_param_join_other,
        "${AnalysisActions.FIELD_JOIN}/matched_only" to R.string.analysis_param_join_matched_only,
        "field" to R.string.analysis_param_field,
        "other_field" to R.string.analysis_param_other_field,
        "${AnalysisActions.SIMPLIFY}/metres" to R.string.analysis_param_simplify_metres,
        "${AnalysisActions.DENSIFY}/metres" to R.string.analysis_param_densify_metres,
        "times" to R.string.analysis_param_smooth_times,
        "on_feature" to R.string.analysis_param_on_feature,
        "order_by" to R.string.analysis_param_order_by,
        "group_by" to R.string.analysis_param_group_by,
        "ends_only" to R.string.analysis_param_ends_only,
        "how" to R.string.analysis_param_split_how,
        "${AnalysisActions.SPLIT_LINES}/metres" to R.string.analysis_param_split_metres,
        "points" to R.string.analysis_param_split_points,
        "within" to R.string.analysis_param_split_within,
        "${AnalysisActions.BOUNDS}/how" to R.string.analysis_param_bounds_how,
        "whole" to R.string.analysis_param_whole,
        "east" to R.string.analysis_param_east,
        "north" to R.string.analysis_param_north,
        "degrees" to R.string.analysis_param_degrees,
        "scale" to R.string.analysis_param_scale,
        "about_layer" to R.string.analysis_param_about_layer,
        "${AnalysisActions.GRID}/metres" to R.string.analysis_param_grid_metres,
        "${AnalysisActions.REPROJECT}/srs" to R.string.analysis_param_reproject_srs,
        "${AnalysisActions.PARALLEL}/metres" to R.string.analysis_param_parallel_metres,
        "${AnalysisActions.FILL_HOLES}/below" to R.string.analysis_param_fill_holes_below,
        "${AnalysisActions.DROP_SMALL}/below" to R.string.analysis_param_drop_small_below,
        "${AnalysisActions.DEDUPE}/same_values" to R.string.analysis_param_dedupe_same_values,
        "${AnalysisActions.SUMMARIZE}/how" to R.string.analysis_param_summarize_how,
        "${AnalysisActions.SUMMARIZE}/area" to R.string.analysis_param_summarize_area,
        "${AnalysisActions.SUMMARIZE}/group_by" to R.string.analysis_param_summarize_group_by,
        "${AnalysisActions.ELLIPSE}/group_by" to R.string.analysis_param_ellipse_group_by,
        "${AnalysisActions.LINE_LENGTH}/layer" to R.string.analysis_param_line_length_layer,
        "${AnalysisActions.POINTS_ALONG}/metres" to R.string.analysis_param_points_along_metres,
        "${AnalysisActions.CHAINAGE}/metres" to R.string.analysis_param_chainage_metres,
        "${AnalysisActions.SNAP}/other" to R.string.analysis_param_snap_other,
        "${AnalysisActions.CROSSINGS}/other" to R.string.analysis_param_crossings_other,
        "${AnalysisActions.PUSH}/bearing" to R.string.analysis_param_push_bearing,
        "${AnalysisActions.PUSH}/bearing_field" to R.string.analysis_param_push_bearing_field,
        "${AnalysisActions.PUSH}/distance" to R.string.analysis_param_push_distance,
        "${AnalysisActions.PUSH}/distance_field" to R.string.analysis_param_push_distance_field,
        "${AnalysisActions.PUSH}/as_line" to R.string.analysis_param_push_as_line,
        "${AnalysisActions.LINE_LENGTH}/area" to R.string.analysis_param_line_length_area,
        "sum" to R.string.analysis_param_sum,
        "${AnalysisActions.CLUSTER}/metres" to R.string.analysis_param_cluster_metres,
        "least" to R.string.analysis_param_cluster_least,
        "${AnalysisActions.NEAREST}/layer" to R.string.analysis_param_nearest_layer,
        "${AnalysisActions.NEAREST}/other" to R.string.analysis_param_nearest_other,
        "side" to R.string.analysis_param_side,
        "${AnalysisActions.SPLIT_BY_FIELD}/field" to R.string.analysis_param_split_field,
        "${AnalysisActions.SPLIT_BY_FIELD}/name" to R.string.analysis_param_split_name,
        "raster" to R.string.analysis_param_raster,
        "${AnalysisActions.CONTOUR}/interval" to R.string.analysis_param_contour_interval,
        "${AnalysisActions.CONTOUR}/field" to R.string.analysis_param_contour_field,
        "${AnalysisActions.SAMPLE}/field" to R.string.analysis_param_sample_field,
        "${AnalysisActions.PROFILE}/metres" to R.string.analysis_param_profile_metres,
        "${AnalysisActions.PROFILE}/field" to R.string.analysis_param_sample_field,
    )

    val OPTIONS: Map<String, Int> = mapOf(
        "how/length" to R.string.analysis_option_split_length,
        "how/points" to R.string.analysis_option_split_points,
        "how/segments" to R.string.analysis_option_split_segments,
        "${AnalysisActions.BOUNDS}/how/box" to R.string.analysis_option_bounds_box,
        "${AnalysisActions.BOUNDS}/how/rotated" to R.string.analysis_option_bounds_rotated,
        "${AnalysisActions.BOUNDS}/how/hull" to R.string.analysis_option_bounds_hull,
        "${AnalysisActions.BOUNDS}/how/circle" to R.string.analysis_option_bounds_circle,
        "${AnalysisActions.SUMMARIZE}/how/${AnalysisActions.BY_AREA}" to R.string.analysis_option_summarize_area,
        "${AnalysisActions.SUMMARIZE}/how/${AnalysisActions.BY_FIELD}" to R.string.analysis_option_summarize_field,
        "side/both" to R.string.analysis_option_side_both,
        "side/left" to R.string.analysis_option_side_left,
        "side/right" to R.string.analysis_option_side_right,
    )

    /** Why a tool did not run, in words, by failure code; too_wide's words take the layer's name. */
    val FAILURES: Map<String, Int> = mapOf(
        AnalysisActions.UNSAVED to R.string.tool_failed_unsaved,
        AnalysisActions.OUT_OF_RANGE to R.string.tool_failed_out_of_range,
        AnalysisActions.NOTHING to R.string.tool_failed_nothing,
        AnalysisActions.TOO_WIDE to R.string.tool_failed_too_wide,
        AnalysisActions.NO_CRS to R.string.tool_failed_no_crs,
        AnalysisActions.NOT_AREAS to R.string.tool_failed_not_areas,
        AnalysisActions.NOTHING_INSIDE to R.string.tool_failed_nothing_inside,
        AnalysisActions.NOTHING_OUTSIDE to R.string.tool_failed_nothing_outside,
        AnalysisActions.NOT_HEIGHTS to R.string.tool_failed_not_heights,
        AnalysisActions.NO_CONTOURS to R.string.tool_failed_no_contours,
        AnalysisActions.TOO_MANY to R.string.tool_failed_too_many,
        AnalysisActions.TOO_MANY_LAYERS to R.string.tool_failed_too_many_layers,
        AnalysisActions.SAME_CRS to R.string.tool_failed_same_crs,
        AnalysisActions.UNKNOWN_CRS to R.string.tool_failed_unknown_crs,
        AnalysisActions.SAME_LAYER to R.string.tool_failed_same_layer,
        AnalysisActions.NOT_SAME_KIND to R.string.tool_failed_not_same_kind,
        AnalysisActions.NOT_POINTS to R.string.tool_failed_not_points,
        AnalysisActions.NO_MATCH to R.string.tool_failed_no_match,
        AnalysisActions.NO_FIELD to R.string.tool_failed_no_field,
        AnalysisActions.NOT_LINES to R.string.tool_failed_not_lines,
        AnalysisActions.NO_LINES to R.string.tool_failed_no_lines,
        AnalysisActions.FLAT to R.string.tool_failed_flat,
        AnalysisActions.ALL_VALID to R.string.tool_failed_all_valid,
        AnalysisActions.NO_HOLES to R.string.tool_failed_no_holes,
        AnalysisActions.NO_SMALL to R.string.tool_failed_no_small,
        AnalysisActions.NO_DUPLICATES to R.string.tool_failed_no_duplicates,
    )

    /** The names of the figures a tool gives with no layer ([org.geocrew.core.action.ToolResult.figures]). */
    val FIGURES: Map<String, Int> = mapOf(
        "features" to R.string.tool_figure_features,
        "empty" to R.string.tool_figure_empty,
        "numbers" to R.string.tool_figure_numbers,
        "not_numbers" to R.string.tool_figure_not_numbers,
        "min" to R.string.tool_figure_min,
        "max" to R.string.tool_figure_max,
        "sum" to R.string.tool_figure_sum,
        "mean" to R.string.tool_figure_mean,
        "median" to R.string.tool_figure_median,
        "sd" to R.string.tool_figure_sd,
        "distinct" to R.string.tool_figure_distinct,
        "clusters" to R.string.tool_figure_clusters,
    )

    /** The name of [tool]'s parameter [name]. */
    @StringRes
    fun param(tool: String, name: String): Int? = PARAMS["$tool/$name"] ?: PARAMS[name]

    /** The name of [value], one of the choices of [tool]'s parameter [name]. */
    @StringRes
    fun option(tool: String, name: String, value: String): Int? = OPTIONS["$tool/$name/$value"] ?: OPTIONS["$name/$value"]
}
