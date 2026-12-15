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
        AnalysisActions.CONTOUR to R.string.analysis_contour,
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
        "raster" to R.string.analysis_param_raster,
        "${AnalysisActions.CONTOUR}/interval" to R.string.analysis_param_contour_interval,
        "${AnalysisActions.CONTOUR}/field" to R.string.analysis_param_contour_field,
    )

    val OPTIONS: Map<String, Int> = emptyMap()

    /** The name of [tool]'s parameter [name]. */
    @StringRes
    fun param(tool: String, name: String): Int? = PARAMS["$tool/$name"] ?: PARAMS[name]

    /** The name of [value], one of the choices of [tool]'s parameter [name]. */
    @StringRes
    fun option(tool: String, name: String, value: String): Int? = OPTIONS["$tool/$name/$value"] ?: OPTIONS["$name/$value"]
}
