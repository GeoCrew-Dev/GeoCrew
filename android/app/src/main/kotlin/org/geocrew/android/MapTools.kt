package org.geocrew.android

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AddCircle
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Adjust
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Architecture
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesomeMosaic
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.BorderOuter
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.AltRoute
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.AddLocation
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.Texture
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.CropDin
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.DashboardCustomize
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Deselect
import androidx.compose.material.icons.rounded.Details
import androidx.compose.material.icons.rounded.TrackChanges
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material.icons.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FileCopy
import androidx.compose.material.icons.rounded.FilterCenterFocus
import androidx.compose.material.icons.rounded.FilterHdr
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FormatShapes
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.Height
import androidx.compose.material.icons.rounded.Hiking
import androidx.compose.material.icons.rounded.JoinLeft
import androidx.compose.material.icons.rounded.HorizontalRule
import androidx.compose.material.icons.rounded.HorizontalSplit
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.MultilineChart
import androidx.compose.material.icons.rounded.MultipleStop
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.LinearScale
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Numbers
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.Pentagon
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PinDrop
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Satellite
import androidx.compose.material.icons.rounded.SatelliteAlt
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.ScatterPlot
import androidx.compose.material.icons.rounded.ScreenLockRotation
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.ShareLocation
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SquareFoot
import androidx.compose.material.icons.rounded.Stairs
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.SwapCalls
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.TableRows
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerticalAlignCenter
import androidx.compose.material.icons.rounded.WhereToVote
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * A tool of the map: in the menu, under its [group] (a menu group's name;
 * null for the top level), and on the map's toolbar when the user puts it
 * there. [id] is what the toolbar keeps; it does not change.
 */
enum class MapTool(val id: String, val group: Int?, val label: Int, val icon: ImageVector) {
    LAYERS("layers", null, R.string.map_layers, Icons.Rounded.Layers),
    UNDO("undo", R.string.menu_edit, R.string.map_undo, Icons.AutoMirrored.Rounded.Undo),
    REDO("redo", R.string.menu_edit, R.string.map_redo, Icons.AutoMirrored.Rounded.Redo),
    ADD_FEATURE("add_feature", R.string.menu_edit, R.string.tool_add_feature, Icons.Rounded.AddCircleOutline),
    SNAP("snap", R.string.menu_edit, R.string.tool_snap, Icons.Rounded.FilterCenterFocus),
    SHOW_ALL("show_all", R.string.menu_map, R.string.tool_show_all, Icons.Rounded.ZoomOutMap),
    GO_TO("go_to", R.string.menu_map, R.string.tool_go_to, Icons.Rounded.NearMe),
    NORTH_UP("north_up", R.string.menu_map, R.string.tool_north_up, Icons.Rounded.Explore),
    BASEMAP("basemap", R.string.menu_map, R.string.tool_basemap, Icons.Rounded.Satellite),
    SCREENSHOT("screenshot", R.string.menu_map, R.string.tool_screenshot, Icons.Rounded.PhotoCamera),
    BOOKMARKS("bookmarks", R.string.menu_map, R.string.tool_bookmarks, Icons.Rounded.Bookmarks),
    LOCK_ROTATION("lock_rotation", R.string.menu_map, R.string.tool_lock_rotation, Icons.Rounded.ScreenLockRotation),
    EDITORS("editors", R.string.menu_map, R.string.tool_editors, Icons.Rounded.Badge),
    MEASURE_DISTANCE("measure_distance", R.string.menu_measure, R.string.tool_measure_distance, Icons.Rounded.Straighten),
    MEASURE_AREA("measure_area", R.string.menu_measure, R.string.tool_measure_area, Icons.Rounded.SquareFoot),
    AZIMUTH("azimuth", R.string.menu_measure, R.string.tool_azimuth, Icons.Rounded.Explore),
    PICK("pick", R.string.menu_measure, R.string.tool_pick, Icons.Rounded.PinDrop),
    CLINOMETER("clinometer", R.string.menu_measure, R.string.clino_title, Icons.Rounded.Terrain),
    LINEATION("lineation", R.string.menu_measure, R.string.clino_line_title, Icons.Rounded.Straighten),
    MY_LOCATION("my_location", R.string.menu_location, R.string.my_position, Icons.Rounded.MyLocation),
    TRACK("track", R.string.menu_location, R.string.tool_track, Icons.Rounded.Route),
    SHARE_POSITION("share_position", R.string.menu_location, R.string.tool_share_position, Icons.Rounded.ShareLocation),
    GNSS("gnss", R.string.menu_location, R.string.gnss_title, Icons.Rounded.SatelliteAlt),
    CONVERT("convert", R.string.menu_analysis, R.string.tool_convert, Icons.Rounded.Transform),
    STATISTICS("statistics", R.string.menu_analysis, R.string.tool_statistics, Icons.Rounded.BarChart),
    BUFFER("buffer", R.string.menu_analysis, R.string.tool_buffer, Icons.Rounded.Adjust),
    CONTOUR("contour", R.string.menu_analysis, R.string.tool_contour, Icons.Rounded.Terrain),
    SIMPLIFY("simplify", R.string.menu_analysis, R.string.tool_simplify, Icons.Rounded.Timeline),
    DENSIFY("densify", R.string.menu_analysis, R.string.tool_densify, Icons.Rounded.LinearScale),
    CLIP("clip", R.string.menu_analysis, R.string.tool_clip, Icons.Rounded.ContentCut),
    ERASE("erase", R.string.menu_analysis, R.string.tool_erase, Icons.Rounded.CropFree),
    INTERSECT("intersect", R.string.menu_analysis, R.string.tool_intersect, Icons.Rounded.Pentagon),
    IDENTITY("identity", R.string.menu_analysis, R.string.tool_identity, Icons.Rounded.GridOn),
    UNION("union", R.string.menu_analysis, R.string.tool_union, Icons.Rounded.Contrast),
    SYM_DIFFERENCE("sym-difference", R.string.menu_analysis, R.string.tool_sym_difference, Icons.Rounded.Deselect),
    MERGE("merge", R.string.menu_analysis, R.string.tool_merge, Icons.Rounded.LibraryAdd),
    COVERAGE("coverage", R.string.menu_analysis, R.string.tool_coverage, Icons.Rounded.DashboardCustomize),
    CLEAN_COVERAGE("clean-coverage", R.string.menu_analysis, R.string.tool_clean_coverage, Icons.Rounded.Architecture),
    CHECK("check", R.string.menu_analysis, R.string.tool_check, Icons.Rounded.ErrorOutline),
    MAKE_VALID("make-valid", R.string.menu_analysis, R.string.tool_make_valid, Icons.Rounded.Healing),
    EXPLODE("explode", R.string.menu_analysis, R.string.tool_explode, Icons.Rounded.ScatterPlot),
    SWAP_XY("swap-xy", R.string.menu_analysis, R.string.tool_swap, Icons.Rounded.SwapHoriz),
    SPLIT("split", R.string.menu_analysis, R.string.tool_split, Icons.Rounded.TableRows),
    MEASURE_FIELDS("measure-fields", R.string.menu_analysis, R.string.tool_measure_fields, Icons.Rounded.Numbers),
    CENTROIDS("centroids", R.string.menu_analysis, R.string.tool_centroids, Icons.Rounded.CenterFocusStrong),
    BOUNDARIES("boundaries", R.string.menu_analysis, R.string.tool_boundaries, Icons.Rounded.BorderOuter),
    POINT_LINES("point-lines", R.string.menu_analysis, R.string.tool_point_lines, Icons.AutoMirrored.Rounded.ShowChart),
    LINES_TO_AREAS("lines-to-areas", R.string.menu_analysis, R.string.tool_lines_to_areas, Icons.Rounded.FormatShapes),
    COUNT_POINTS("count-points", R.string.menu_analysis, R.string.tool_count_points, Icons.Rounded.Calculate),
    VERTICES("vertices", R.string.menu_analysis, R.string.tool_vertices, Icons.Rounded.Grain),
    HULL("hull", R.string.menu_analysis, R.string.tool_hull, Icons.Rounded.BubbleChart),
    GRID("grid", R.string.menu_analysis, R.string.tool_grid, Icons.Rounded.Apps),
    NEAREST("nearest", R.string.menu_analysis, R.string.tool_nearest, Icons.Rounded.Radar),
    ALONG("along", R.string.menu_analysis, R.string.tool_along, Icons.Rounded.MoreHoriz),
    REVERSE("reverse", R.string.menu_analysis, R.string.tool_reverse, Icons.Rounded.SwapCalls),
    ENVELOPE("envelope", R.string.menu_analysis, R.string.tool_envelope, Icons.Rounded.CropDin),
    VORONOI("voronoi", R.string.menu_analysis, R.string.tool_voronoi, Icons.Rounded.AutoAwesomeMosaic),
    SMOOTH("smooth", R.string.menu_analysis, R.string.tool_smooth, Icons.Rounded.Gesture),
    CROSSINGS("crossings", R.string.menu_analysis, R.string.tool_crossings, Icons.Rounded.Shuffle),
    SEGMENTS("segments", R.string.menu_analysis, R.string.tool_segments, Icons.Rounded.HorizontalRule),
    ONTO_LINE("onto_line", R.string.menu_analysis, R.string.tool_onto_line, Icons.Rounded.VerticalAlignCenter),
    CUT_AT_POINTS("cut_at_points", R.string.menu_analysis, R.string.tool_cut, Icons.Rounded.HorizontalSplit),
    RANDOM_POINTS("random_points", R.string.menu_analysis, R.string.tool_random, Icons.Rounded.Casino),
    SUMMARIZE("summarize", R.string.menu_analysis, R.string.tool_summary, Icons.Rounded.TableChart),
    THIN("thin", R.string.menu_analysis, R.string.tool_thin, Icons.Rounded.DeleteSweep),
    CLUSTER("cluster", R.string.menu_analysis, R.string.tool_cluster, Icons.Rounded.BubbleChart),
    LINE_LENGTH("line_length", R.string.menu_analysis, R.string.tool_line_length, Icons.Rounded.Straighten),
    DEDUPE("dedupe", R.string.menu_analysis, R.string.tool_dedupe, Icons.Rounded.FileCopy),
    REPROJECT("reproject", R.string.menu_analysis, R.string.tool_reproject, Icons.Rounded.Public),
    FILL_HOLES("fill_holes", R.string.menu_analysis, R.string.tool_fill_holes, Icons.Rounded.Pentagon),
    COLLECT("collect", R.string.menu_analysis, R.string.tool_collect, Icons.Rounded.Hub),
    DROP_SMALL("drop_small", R.string.menu_analysis, R.string.tool_drop_small, Icons.Rounded.DeleteSweep),
    DELAUNAY("delaunay", R.string.menu_analysis, R.string.tool_delaunay, Icons.Rounded.AutoAwesomeMosaic),
    MIN_CIRCLE("min_circle", R.string.menu_analysis, R.string.tool_min_circle, Icons.Rounded.Adjust),
    MEAN_CENTRE("mean_centre", R.string.menu_analysis, R.string.tool_mean_centre, Icons.Rounded.CenterFocusStrong),
    ORIENTED_BOX("oriented_box", R.string.menu_analysis, R.string.tool_oriented_box, Icons.Rounded.CropDin),
    ELLIPSE("ellipse", R.string.menu_analysis, R.string.tool_ellipse, Icons.Rounded.Explore),
    ENDPOINTS("endpoints", R.string.menu_analysis, R.string.tool_endpoints, Icons.Rounded.LinearScale),
    INSCRIBED("inscribed", R.string.menu_analysis, R.string.tool_inscribed, Icons.Rounded.Adjust),
    JOIN_LINES("join_lines", R.string.menu_analysis, R.string.tool_join_lines, Icons.Rounded.Route),
    CHORDS("chords", R.string.menu_analysis, R.string.tool_chords, Icons.Rounded.HorizontalRule),
    SHAPE("shape", R.string.menu_analysis, R.string.tool_shape, Icons.Rounded.SquareFoot),
    SAMPLE("sample", R.string.menu_analysis, R.string.tool_sample, Icons.Rounded.Colorize),
    SHIFT("shift", R.string.menu_analysis, R.string.tool_shift, Icons.Rounded.OpenWith),
    CUT_LENGTHS("cut_lengths", R.string.menu_analysis, R.string.tool_cut_lengths, Icons.Rounded.ContentCut),
    ROTATE("rotate", R.string.menu_analysis, R.string.tool_rotate, Icons.Rounded.ScreenRotation),
    OFFSET("offset", R.string.menu_analysis, R.string.tool_offset, Icons.Rounded.DragHandle),
    SCALE("scale", R.string.menu_analysis, R.string.tool_scale, Icons.Rounded.Transform),
    PROFILE("profile", R.string.menu_analysis, R.string.tool_profile, Icons.Rounded.Landscape),
    ZONAL("zonal", R.string.menu_analysis, R.string.tool_zonal, Icons.Rounded.Equalizer),
    SLOPE("slope", R.string.menu_analysis, R.string.tool_slope, Icons.Rounded.Height),
    BEARING_LINES("bearing_lines", R.string.menu_analysis, R.string.tool_bearing_lines, Icons.Rounded.NorthEast),
    GRADIENT("gradient", R.string.menu_analysis, R.string.tool_gradient, Icons.Rounded.Hiking),
    JOIN_FIELDS("join_fields", R.string.menu_analysis, R.string.tool_join_fields, Icons.Rounded.JoinLeft),
    CLIMB("climb", R.string.menu_analysis, R.string.tool_climb, Icons.Rounded.Stairs),
    RELIEF("relief", R.string.menu_analysis, R.string.tool_relief, Icons.Rounded.FilterHdr),
    NUMBER("number", R.string.menu_analysis, R.string.tool_number, Icons.Rounded.FormatListNumbered),
    JOIN_LOCATION("join_location", R.string.menu_analysis, R.string.tool_join_location, Icons.Rounded.WhereToVote),
    HIKE("hike", R.string.menu_analysis, R.string.tool_hike, Icons.Rounded.DirectionsWalk),
    APPARENT_DIP("apparent_dip", R.string.menu_analysis, R.string.tool_apparent_dip, Icons.Rounded.Details),
    ATTITUDE_MEAN("attitude_mean", R.string.menu_analysis, R.string.tool_attitude_mean, Icons.Rounded.TrackChanges),
    FOLD_AXIS("fold_axis", R.string.menu_analysis, R.string.tool_fold_axis, Icons.Rounded.Waves),
    COUNT_BY("count_by", R.string.menu_analysis, R.string.tool_count_by, Icons.Rounded.Category),
    DENSITY("density", R.string.menu_analysis, R.string.tool_density, Icons.Rounded.BlurOn),
    ROUTE("route", R.string.menu_analysis, R.string.tool_route, Icons.Rounded.AltRoute),
    IDW("idw", R.string.menu_analysis, R.string.tool_idw, Icons.Rounded.Gradient),
    KERNEL_DENSITY("kernel_density", R.string.menu_analysis, R.string.tool_kernel, Icons.Rounded.Texture),
    THIESSEN_MEAN("thiessen_mean", R.string.menu_analysis, R.string.tool_thiessen_mean, Icons.Rounded.PieChart),
    NEAREST_NEIGHBOUR("nearest_neighbour", R.string.menu_analysis, R.string.tool_nearest_neighbour, Icons.Rounded.Insights),
    LINE_DENSITY("line_density", R.string.menu_analysis, R.string.tool_line_density, Icons.Rounded.MultilineChart),
    POINT_STEPS("point_steps", R.string.menu_analysis, R.string.tool_point_steps, Icons.Rounded.MultipleStop),
    HUB_LINES("hub_lines", R.string.menu_analysis, R.string.tool_hub_lines, Icons.Rounded.Cable),
    RANDOM_SUBSET("random_subset", R.string.menu_analysis, R.string.tool_subset, Icons.Rounded.Science),
    BEARING_POINTS("bearing_points", R.string.menu_analysis, R.string.tool_bearing_points, Icons.Rounded.AddLocation),
    LOCATE_ALONG("locate_along", R.string.menu_analysis, R.string.tool_locate_along, Icons.Rounded.Straighten),
    COORDINATE_FIELDS("coordinate-fields", R.string.menu_analysis, R.string.tool_coordinate_fields, Icons.Rounded.PinDrop),
    SYNC("sync", R.string.menu_data, R.string.tool_sync, Icons.Rounded.Sync),
    EXPORT("export", R.string.menu_data, R.string.layer_export, Icons.Rounded.SaveAlt),
    FILES("files", R.string.menu_data, R.string.files, Icons.Rounded.FolderOpen),
    CHAT("chat", R.string.project_section, R.string.chat_title, Icons.Rounded.Forum),
    TEAM("team", R.string.project_section, R.string.team_section, Icons.Rounded.Groups),
    WEB_LOGIN("web_login", R.string.project_section, R.string.web_login_title, Icons.Rounded.Computer),
    LAN("lan", R.string.project_section, R.string.lan_title, Icons.Rounded.Hub),
    PROJECT_SETTINGS("project_settings", R.string.project_section, R.string.project_settings, Icons.Rounded.Tune),
    CLOSE_PROJECT("close_project", R.string.project_section, R.string.project_close, Icons.AutoMirrored.Rounded.Logout),
    ;

    companion object {
        /** The toolbar a new install starts with: what the map had before the toolbar could change. */
        val DEFAULT = listOf(LAYERS, UNDO, REDO, MY_LOCATION)

        /** The menu's groups, in order. */
        val GROUPS = listOf(R.string.menu_edit, R.string.menu_map, R.string.menu_measure, R.string.menu_location, R.string.menu_analysis, R.string.menu_data, R.string.project_section)

        // The export of one format each (export_gpkg, export_kml, export_kmz) became one export with a list of formats.
        fun of(id: String): MapTool? = entries.firstOrNull { it.id == id } ?: EXPORT.takeIf { id.startsWith("export_") }
    }
}

/**
 * How a tool shows now: what it is called and its icon (some change, as
 * recording a track becomes finishing it), whether it can be used, and
 * whether it is on, as a measuring tool being used.
 */
data class ToolState(val label: String, val icon: ImageVector, val enabled: Boolean = true, val on: Boolean = false)

/**
 * The map's toolbar to put together: the tools on it, in order, to move up
 * or down or take off; and every other tool, by menu group, to put on. The
 * default comes back with one tap.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolbarEditor(tools: List<MapTool>, onChange: (List<MapTool>) -> Unit, onDismiss: () -> Unit) {
    val clear = ListItemDefaults.colors(containerColor = Color.Transparent)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.toolbar_title)) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                    actions = {
                        TextButton(onClick = { onChange(MapTool.DEFAULT) }, enabled = tools != MapTool.DEFAULT) { Text(stringResource(R.string.toolbar_default)) }
                    },
                )
            },
        ) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                item { SectionHeader(stringResource(R.string.toolbar_on)) }
                if (tools.isEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.toolbar_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
                for ((at, tool) in tools.withIndex()) {
                    item(key = "on:${tool.id}") {
                        ListItem(
                            headlineContent = { Text(stringResource(tool.label)) },
                            leadingContent = { Icon(tool.icon, null) },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { onChange(tools.toMutableList().apply { add(at - 1, removeAt(at)) }) }, enabled = at > 0) {
                                        Icon(Icons.Rounded.ArrowUpward, stringResource(R.string.move_up))
                                    }
                                    IconButton(onClick = { onChange(tools.toMutableList().apply { add(at + 1, removeAt(at)) }) }, enabled = at < tools.size - 1) {
                                        Icon(Icons.Rounded.ArrowDownward, stringResource(R.string.move_down))
                                    }
                                    IconButton(onClick = { onChange(tools - tool) }) {
                                        Icon(Icons.Rounded.RemoveCircleOutline, stringResource(R.string.toolbar_remove), tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                            },
                            colors = clear,
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
                // What is not on it yet, under the menu's groups.
                for (group in listOf<Int?>(null) + MapTool.GROUPS) {
                    val off = MapTool.entries.filter { it.group == group && it !in tools }
                    if (off.isEmpty()) continue
                    item(key = "group:$group") { SectionHeader(stringResource(group ?: R.string.toolbar_more)) }
                    for (tool in off) {
                        item(key = "off:${tool.id}") {
                            ListItem(
                                headlineContent = { Text(stringResource(tool.label)) },
                                leadingContent = { Icon(tool.icon, null) },
                                trailingContent = {
                                    IconButton(onClick = { onChange(tools + tool) }) {
                                        Icon(Icons.Rounded.AddCircle, stringResource(R.string.toolbar_add), tint = MaterialTheme.colorScheme.primary)
                                    }
                                },
                                colors = clear,
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}
