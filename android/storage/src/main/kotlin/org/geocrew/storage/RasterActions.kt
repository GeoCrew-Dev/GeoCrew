package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability

/**
 * Rasters under the open project's layers (GeoTIFF and the like, ADR 0006):
 * add one by its path, show or hide it and set its opacity, take it out. A
 * file is probed in a process of its own before it is added ([probe], ADR
 * 0003), and refused unless it is a raster that knows where it is. The AI,
 * plugins and MCP only add files in the GeoCrew folder ([geocrew], ADR 0011).
 * Each action gives the project as project.current describes it.
 */
class RasterActions(private val workspace: Workspace, private val geocrew: File, private val probe: suspend (File) -> JsonObject) {
    val actions: List<Action> = listOf(
        RasterAction(
            ADD, "Add raster",
            "Adds the raster file at [path] (GeoTIFF, JPEG 2000, MBTiles and others GDAL reads) under the open project's layers, " +
                "as [name] or else the file's own name; the file stays where it is. Refused unless it is a raster with a CRS",
            Risk.EDIT, ADD_PARAMS, """{"path": "/storage/emulated/0/Download/影像.tif"}""",
        ) { caller, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val path = p.text("path")?.takeIf { it.isNotBlank() } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "no path given")
            val file = File(path).canonicalFile
            if (caller != Caller.USER && !within(file, geocrew.canonicalFile)) {
                return@RasterAction ActionResult.Failed(OUTSIDE, "${file.path} is outside ${geocrew.path}")
            }
            if (!file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${file.path} is not there")
            val info = try {
                probe(file)
            } catch (e: Exception) {
                return@RasterAction ActionResult.Failed(UNREADABLE, e.message ?: "the file cannot be read")
            }
            refusal(info, file)?.let { return@RasterAction it }
            project.addRaster(file, withVersion(info, file), p.text("name"))
            ActionResult.Done(workspace.about())
        },
        RasterAction(
            REFRESH, "Read raster again",
            "Probes raster [name]'s file again, as when a file of the same name took its place, and keeps what it now is; " +
                "refused, keeping what was known, when the file is gone or no longer a raster with a CRS",
            Risk.EDIT, NAME_PARAMS, """{"name": "影像"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            val raster = project.rasters.firstOrNull { it.name == name } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "there is no raster $name")
            val file = raster.file
            if (!file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${file.path} is not there")
            val info = try {
                probe(file)
            } catch (e: Exception) {
                return@RasterAction ActionResult.Failed(UNREADABLE, e.message ?: "the file cannot be read")
            }
            refusal(info, file)?.let { return@RasterAction it }
            project.setRasterInfo(name, withVersion(info, file))
            ActionResult.Done(workspace.about())
        },
        RasterAction(
            DISPLAY, "Raster display",
            "Shows or hides raster [name] of the open project, sets its opacity (0 to 1) and, for a single band such as a DEM, how it is " +
                "drawn (render: default, hillshade, relief) and where a hillshade is lit from (light: all directions, or n, ne … nw) and the colours a relief runs through " +
                "(ramp: terrain, blue_red, earth) and the heights it is broken into bands at (breaks: rising, at most 12; [] for a smooth run of colours) and whether a relief is shaded too, lit as light says (shade); " +
                "saved at once, not undone",
            Risk.EDIT, DISPLAY_PARAMS, """{"name": "影像", "opacity": 0.6}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            project.setDisplay(
                raster = name,
                visible = (p["visible"] as? JsonPrimitive)?.booleanOrNull,
                opacity = (p["opacity"] as? JsonPrimitive)?.doubleOrNull,
            )
            val breaks = (p["breaks"] as? JsonArray)?.map { it.jsonPrimitive.double }
            val shade = (p["shade"] as? JsonPrimitive)?.booleanOrNull
            if (p.text("render") != null || p.text("light") != null || p.text("ramp") != null || breaks != null || shade != null) {
                project.setRasterLook(name, render = p.text("render"), light = p.text("light"), ramp = p.text("ramp"), breaks = breaks, shade = shade)
            }
            ActionResult.Done(workspace.about())
        },
        RasterAction(
            MOVE, "Move raster", "Moves raster [name] of the open project to place [to] among the rasters, 0 on top (drawn over the others); " +
                "the others keep their order. Saved at once, not undone",
            Risk.EDIT, MOVE_PARAMS, """{"name": "影像", "to": 0}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            project.moveRaster(p.text("name").orEmpty(), (p["to"] as? JsonPrimitive)?.intOrNull ?: -1)
            ActionResult.Done(workspace.about())
        },
        RasterAction(
            CONTOUR, "Contours",
            "Adds a layer of lines to the open project: the contours of raster [name], a single band of heights such as a DEM, " +
                "at every multiple of [interval] (in the raster's values, metres for most DEMs), each with its height in field [field] " +
                "(elevation unless given), named [layer] (numbered when taken; the raster's name and _contours unless given). " +
                "With [index] ($MIN_INDEX_EVERY to $MAX_INDEX_EVERY), every [index]th level, height 0 among them, is marked 1 in a field " +
                "计曲线 (index_contour unless [language] is zh; numbered when taken) and the others 0, to draw index contours thicker. " +
                "Refused for a raster of colours, for index out of range (contour_index) and when the interval makes no level or more than $MAX_CONTOUR_LEVELS; " +
                "the raster's file is only read. Saved at once, not undone",
            Risk.EDIT, CONTOUR_PARAMS, """{"name": "高程", "interval": 20, "field": "高程", "layer": "等高线20米", "index": 5, "language": "zh"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            val raster = project.rasters.firstOrNull { it.name == name } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "there is no raster $name")
            if (!raster.file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${raster.file.path} is not there")
            val interval = p.getValue("interval").jsonPrimitive.double
            if (!(interval > 0 && interval.isFinite())) return@RasterAction ActionResult.Failed(CONTOUR_INTERVAL, "the interval is more than 0")
            val field = p.text("field")?.trim()?.takeIf { it.isNotEmpty() } ?: "elevation"
            val layer = p.text("layer")?.trim()?.takeIf { it.isNotEmpty() } ?: "${name}_contours"
            try {
                val index = (p["index"] as? JsonPrimitive)?.intOrNull
                if (index != null && index !in MIN_INDEX_EVERY..MAX_INDEX_EVERY) {
                    return@RasterAction ActionResult.Failed(CONTOUR_INDEX, "index contours come every $MIN_INDEX_EVERY to $MAX_INDEX_EVERY levels")
                }
                contourLayer(project, name, interval, field, layer, index, p.text("language") ?: "en")
            } catch (e: NotHeights) {
                return@RasterAction ActionResult.Failed(NOT_HEIGHTS, e.message ?: "not heights")
            } catch (e: TooManyContours) {
                return@RasterAction ActionResult.Failed(TOO_MANY_CONTOURS, e.message ?: "too many contours")
            } catch (e: NoContours) {
                return@RasterAction ActionResult.Failed(NO_CONTOURS, e.message ?: "no contours")
            }
            ActionResult.Done(workspace.about())
        },
        RasterAction(
            SAMPLE, "Raster values to points",
            "Adds a layer of points to the open project: each saved point feature of layer [layer], with its values and the value " +
                "of raster [name] (a single band, such as a DEM's heights) at its place, from the pixel it lies in, in field [field] " +
                "(the raster's name unless given; numbered when the layer has it), empty for a point off the raster or where it has " +
                "no data, in the layer's CRS, named [new_layer] (numbered when taken; the layer's name and _values unless given). " +
                "left_out says how many points got no value. Only for a layer of points without unsaved edits; refused for a raster " +
                "of colours; the raster's file is only read. Saved at once, not undone",
            Risk.EDIT, SAMPLE_PARAMS, """{"name": "高程", "layer": "采样点", "field": "高程", "new_layer": "采样点_高程"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            val raster = project.rasters.firstOrNull { it.name == name } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "there is no raster $name")
            if (!raster.file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${raster.file.path} is not there")
            val layer = p.text("layer").orEmpty()
            if (project.layers.none { it.name == layer }) return@RasterAction ActionResult.Failed(NO_LAYER, "there is no layer $layer")
            if (workspace.editing.isModified(layer)) return@RasterAction ActionResult.Failed(UNSAVED, "save or discard the edits of $layer first")
            val field = p.text("field")?.trim()?.takeIf { it.isNotEmpty() } ?: name
            val made = p.text("new_layer")?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_values"
            val leftOut = try {
                sampleLayer(project, layer, name, field, made).second
            } catch (e: NotPoints) {
                return@RasterAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NotHeights) {
                return@RasterAction ActionResult.Failed(NOT_HEIGHTS, e.message ?: "not heights")
            } catch (e: NoCrs) {
                return@RasterAction ActionResult.Failed(NO_CRS, e.message ?: "no crs")
            }
            ActionResult.Done(JsonObject(workspace.about() + ("left_out" to JsonPrimitive(leftOut))))
        },
        RasterAction(
            PROFILE, "Profile along lines",
            "Adds a layer of points to the open project: a profile of raster [name] (a single band, such as a DEM's heights) along " +
                "each saved line of layer [layer] (each part on its own), a point at its start, one every [metres] (at least 1, at most " +
                "100000) on and one at its end, with the feature's values, the distance in metres from the start of its line in a " +
                "field named in [language] (距离_米 for zh, distance_m for en) and the raster's value there (the pixel the point lies " +
                "in; empty off the raster or where it has no data) in field [field] (the raster's name unless given; numbered when " +
                "taken), measured in a projection centred on the layer and taken back into its CRS, named [new_layer] (numbered when " +
                "taken; the layer's name and _profile unless given). left_out says how many points got no value. Fails with " +
                "too_many_points past 10000 points. Only for a layer of lines without unsaved edits; refused for a raster of colours; " +
                "the raster's file is only read. Saved at once, not undone",
            Risk.EDIT, PROFILE_PARAMS, """{"name": "高程", "layer": "剖面线", "metres": 20, "language": "zh"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            val raster = project.rasters.firstOrNull { it.name == name } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "there is no raster $name")
            if (!raster.file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${raster.file.path} is not there")
            val layer = p.text("layer").orEmpty()
            if (project.layers.none { it.name == layer }) return@RasterAction ActionResult.Failed(NO_LAYER, "there is no layer $layer")
            if (workspace.editing.isModified(layer)) return@RasterAction ActionResult.Failed(UNSAVED, "save or discard the edits of $layer first")
            val metres = p.getValue("metres").jsonPrimitive.double
            val field = p.text("field")?.trim()?.takeIf { it.isNotEmpty() } ?: name
            val made = p.text("new_layer")?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_profile"
            val language = p.text("language") ?: "en"
            val leftOut = try {
                profileLayer(project, layer, name, metres, field, made, language).second
            } catch (e: NotLines) {
                return@RasterAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NotHeights) {
                return@RasterAction ActionResult.Failed(NOT_HEIGHTS, e.message ?: "not heights")
            } catch (e: NoCrs) {
                return@RasterAction ActionResult.Failed(NO_CRS, e.message ?: "no crs")
            } catch (e: NothingToBuffer) {
                return@RasterAction ActionResult.Failed(NO_LINE, e.message ?: "no line")
            } catch (e: TooManyPoints) {
                return@RasterAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(JsonObject(workspace.about() + ("left_out" to JsonPrimitive(leftOut))))
        },
        RasterAction(
            ZONAL, "Raster statistics in areas",
            "Adds a layer of areas to the open project: each saved area of layer [layer], with its values and statistics of " +
                "raster [name] (a single band, such as a DEM's heights) over the pixels whose centres lie within it: how many have a " +
                "value, the least, the most and the mean, in fields named in [language] (像元数, 最小值, 最大值, 平均值 for zh; pixels, " +
                "min, max, mean for en; numbered when taken), empty for an area off the raster, smaller than a pixel or over no data, " +
                "in the layer's CRS, named [new_layer] (numbered when taken; the layer's name and _stats unless given). left_out says " +
                "how many areas got no value. Fails with too_many_pixels past 50000 pixels in all. Only for a layer of areas without " +
                "unsaved edits; refused for a raster of colours; the raster's file is only read. Saved at once, not undone",
            Risk.EDIT, ZONAL_PARAMS, """{"name": "高程", "layer": "地质单元", "language": "zh"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            val raster = project.rasters.firstOrNull { it.name == name } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "there is no raster $name")
            if (!raster.file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${raster.file.path} is not there")
            val layer = p.text("layer").orEmpty()
            if (project.layers.none { it.name == layer }) return@RasterAction ActionResult.Failed(NO_LAYER, "there is no layer $layer")
            if (workspace.editing.isModified(layer)) return@RasterAction ActionResult.Failed(UNSAVED, "save or discard the edits of $layer first")
            val made = p.text("new_layer")?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_stats"
            val language = p.text("language") ?: "en"
            val leftOut = try {
                zonalLayer(project, layer, name, made, language).second
            } catch (e: NotAreas) {
                return@RasterAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NotHeights) {
                return@RasterAction ActionResult.Failed(NOT_HEIGHTS, e.message ?: "not heights")
            } catch (e: NoCrs) {
                return@RasterAction ActionResult.Failed(NO_CRS, e.message ?: "no crs")
            } catch (e: TooManyPixels) {
                return@RasterAction ActionResult.Failed(TOO_MANY_PIXELS, e.message ?: "too many pixels")
            }
            ActionResult.Done(JsonObject(workspace.about() + ("left_out" to JsonPrimitive(leftOut))))
        },
        RasterAction(
            SLOPE, "Slope and aspect to points",
            "Adds a layer of points to the open project: each saved point feature of layer [layer], with its values and the slope " +
                "and aspect of raster [name] (a single band of heights in metres, such as a DEM) at the pixel it lies in, from that " +
                "pixel and the eight round it by Horn's method, in fields named in [language] (坡度, 坡向 for zh; slope, aspect for " +
                "en; numbered when taken): the slope in degrees, the aspect in degrees clockwise from north the slope faces (as the " +
                "raster's grid runs; empty on the flat). Both are empty for a point off the raster, on its edge or by a pixel with no " +
                "data. In the layer's CRS, named [new_layer] (numbered when taken; the layer's name and _slope unless given). left_out " +
                "says how many points got no slope. Fails with too_many_points past 10000 points. Only for a layer of points without " +
                "unsaved edits; refused for a raster of colours; the raster's file is only read. Saved at once, not undone",
            Risk.EDIT, SLOPE_PARAMS, """{"name": "高程", "layer": "采样点", "language": "zh"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            val raster = project.rasters.firstOrNull { it.name == name } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "there is no raster $name")
            if (!raster.file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${raster.file.path} is not there")
            val layer = p.text("layer").orEmpty()
            if (project.layers.none { it.name == layer }) return@RasterAction ActionResult.Failed(NO_LAYER, "there is no layer $layer")
            if (workspace.editing.isModified(layer)) return@RasterAction ActionResult.Failed(UNSAVED, "save or discard the edits of $layer first")
            val made = p.text("new_layer")?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_slope"
            val language = p.text("language") ?: "en"
            val leftOut = try {
                slopeLayer(project, layer, name, made, language).second
            } catch (e: NotPoints) {
                return@RasterAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NotHeights) {
                return@RasterAction ActionResult.Failed(NOT_HEIGHTS, e.message ?: "not heights")
            } catch (e: NoCrs) {
                return@RasterAction ActionResult.Failed(NO_CRS, e.message ?: "no crs")
            } catch (e: TooManyPoints) {
                return@RasterAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(JsonObject(workspace.about() + ("left_out" to JsonPrimitive(leftOut))))
        },
        RasterAction(
            GRADIENT, "Gradient of lines",
            "Adds a layer of lines to the open project: a copy of each saved line feature of layer [layer], with its values and, " +
                "from raster [name] (a single band of heights in metres, such as a DEM), the height at its start and at its end (the " +
                "first point of its first part, the last of its last; the pixel each lies in), the rise from start to end (below 0 " +
                "when it falls), its length in metres and its mean grade (rise over length, in percent), in fields named in " +
                "[language] (起点高程, 终点高程, 高差, 长度_米, 平均坡度_百分比 for zh; start_height, end_height, rise, length_m, " +
                "grade_pct for en; numbered when taken). A height off the raster or on no data is empty, and so are the rise and " +
                "grade then. Named [new_layer] (numbered when taken; the layer's name and _gradient unless given). left_out says how " +
                "many lines got no rise. Only for a layer of lines without unsaved edits; refused for a raster of colours; the " +
                "raster's file is only read. Saved at once, not undone",
            Risk.EDIT, GRADIENT_PARAMS, """{"name": "高程", "layer": "路线", "language": "zh"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            val raster = project.rasters.firstOrNull { it.name == name } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "there is no raster $name")
            if (!raster.file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${raster.file.path} is not there")
            val layer = p.text("layer").orEmpty()
            if (project.layers.none { it.name == layer }) return@RasterAction ActionResult.Failed(NO_LAYER, "there is no layer $layer")
            if (workspace.editing.isModified(layer)) return@RasterAction ActionResult.Failed(UNSAVED, "save or discard the edits of $layer first")
            val made = p.text("new_layer")?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_gradient"
            val language = p.text("language") ?: "en"
            val leftOut = try {
                gradientLayer(project, layer, name, made, language).second
            } catch (e: NotLines) {
                return@RasterAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NotHeights) {
                return@RasterAction ActionResult.Failed(NOT_HEIGHTS, e.message ?: "not heights")
            } catch (e: NoCrs) {
                return@RasterAction ActionResult.Failed(NO_CRS, e.message ?: "no crs")
            } catch (e: NothingToBuffer) {
                return@RasterAction ActionResult.Failed(NO_LINE, e.message ?: "no line")
            }
            ActionResult.Done(JsonObject(workspace.about() + ("left_out" to JsonPrimitive(leftOut))))
        },
        RasterAction(
            CLIMB, "Climb along lines",
            "Adds a layer of lines to the open project: a copy of each saved line feature of layer [layer], with its values and, " +
                "from raster [name] (a single band of heights in metres, such as a DEM) read at its start, every [metres] along it " +
                "(at least 1, at most 100000) and at its end (each part on its own; the pixel each place lies in), its lowest and " +
                "highest height and how far it climbs and descends in all, in fields named in [language] (最低高程, 最高高程, " +
                "累计爬升, 累计下降 for zh; min_height, max_height, ascent, descent for en; numbered when taken), all empty for a line " +
                "with no height, measured in a projection centred on the layer, named [new_layer] (numbered when taken; the layer's " +
                "name and _climb unless given). left_out says how many lines got no height. Fails with too_many_points past 10000 " +
                "places. Only for a layer of lines without unsaved edits; refused for a raster of colours; the raster's file is only " +
                "read. Saved at once, not undone",
            Risk.EDIT, CLIMB_PARAMS, """{"name": "高程", "layer": "路线", "metres": 20, "language": "zh"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            val raster = project.rasters.firstOrNull { it.name == name } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "there is no raster $name")
            if (!raster.file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${raster.file.path} is not there")
            val layer = p.text("layer").orEmpty()
            if (project.layers.none { it.name == layer }) return@RasterAction ActionResult.Failed(NO_LAYER, "there is no layer $layer")
            if (workspace.editing.isModified(layer)) return@RasterAction ActionResult.Failed(UNSAVED, "save or discard the edits of $layer first")
            val metres = p.getValue("metres").jsonPrimitive.double
            val made = p.text("new_layer")?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_climb"
            val language = p.text("language") ?: "en"
            val leftOut = try {
                climbLayer(project, layer, name, metres, made, language).second
            } catch (e: NotLines) {
                return@RasterAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NotHeights) {
                return@RasterAction ActionResult.Failed(NOT_HEIGHTS, e.message ?: "not heights")
            } catch (e: NoCrs) {
                return@RasterAction ActionResult.Failed(NO_CRS, e.message ?: "no crs")
            } catch (e: NothingToBuffer) {
                return@RasterAction ActionResult.Failed(NO_LINE, e.message ?: "no line")
            } catch (e: TooManyPoints) {
                return@RasterAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(JsonObject(workspace.about() + ("left_out" to JsonPrimitive(leftOut))))
        },
        RasterAction(
            HIKE, "Walking time along lines",
            "Adds a layer of lines to the open project: a copy of each saved line feature of layer [layer], with its values and how " +
                "many minutes it takes to walk it from its start to its end and back by Tobler's hiking function (6 km/h at most, a " +
                "little downhill), with heights from raster [name] (a single band of heights in metres, such as a DEM) read at its " +
                "start, every [metres] along it (at least 1, at most 100000) and at its end (each part on its own; the pixel each place " +
                "lies in), the slope between each known height and the next and the rest as on the flat, to a tenth of a minute, in " +
                "fields named in [language] (去程_分钟, 返程_分钟 for zh; there_min, back_min for en; numbered when taken), both empty " +
                "for a line with no height, measured in a projection centred on the layer, named [new_layer] (numbered when taken; the " +
                "layer's name and _hike unless given). left_out says how many lines got no height. Fails with too_many_points past " +
                "10000 places. Only for a layer of lines without unsaved edits; refused for a raster of colours; the raster's file is " +
                "only read. Saved at once, not undone",
            Risk.EDIT, CLIMB_PARAMS, """{"name": "高程", "layer": "计划路线", "metres": 20, "language": "zh"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            val raster = project.rasters.firstOrNull { it.name == name } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "there is no raster $name")
            if (!raster.file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${raster.file.path} is not there")
            val layer = p.text("layer").orEmpty()
            if (project.layers.none { it.name == layer }) return@RasterAction ActionResult.Failed(NO_LAYER, "there is no layer $layer")
            if (workspace.editing.isModified(layer)) return@RasterAction ActionResult.Failed(UNSAVED, "save or discard the edits of $layer first")
            val metres = p.getValue("metres").jsonPrimitive.double
            val made = p.text("new_layer")?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_hike"
            val language = p.text("language") ?: "en"
            val leftOut = try {
                hikeLayer(project, layer, name, metres, made, language).second
            } catch (e: NotLines) {
                return@RasterAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NotHeights) {
                return@RasterAction ActionResult.Failed(NOT_HEIGHTS, e.message ?: "not heights")
            } catch (e: NoCrs) {
                return@RasterAction ActionResult.Failed(NO_CRS, e.message ?: "no crs")
            } catch (e: NothingToBuffer) {
                return@RasterAction ActionResult.Failed(NO_LINE, e.message ?: "no line")
            } catch (e: TooManyPoints) {
                return@RasterAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(JsonObject(workspace.about() + ("left_out" to JsonPrimitive(leftOut))))
        },
        RasterAction(
            RELIEF, "Relief round points",
            "Adds a layer of points to the open project: each saved point feature of layer [layer], with its values and the lowest " +
                "and highest height of raster [name] (a single band of heights in metres, such as a DEM) in the pixels within [metres] " +
                "(above 0, at most 100000) of the pixel it lies in, centre to centre, and the difference, the local relief, in fields " +
                "named in [language] (最低高程, 最高高程, 起伏度 for zh; min_height, max_height, relief for en; numbered when taken); " +
                "empty for a point off the raster or with no data round it. In the layer's CRS, named [new_layer] (numbered when " +
                "taken; the layer's name and _relief unless given). left_out says how many points got no relief. Fails with " +
                "too_many_pixels past 50000 pixels in all. Only for a layer of points without unsaved edits; refused for a raster of " +
                "colours; the raster's file is only read. Saved at once, not undone",
            Risk.EDIT, RELIEF_PARAMS, """{"name": "高程", "layer": "采样点", "metres": 100, "language": "zh"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            val raster = project.rasters.firstOrNull { it.name == name } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "there is no raster $name")
            if (!raster.file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${raster.file.path} is not there")
            val layer = p.text("layer").orEmpty()
            if (project.layers.none { it.name == layer }) return@RasterAction ActionResult.Failed(NO_LAYER, "there is no layer $layer")
            if (workspace.editing.isModified(layer)) return@RasterAction ActionResult.Failed(UNSAVED, "save or discard the edits of $layer first")
            val metres = p.getValue("metres").jsonPrimitive.double
            val made = p.text("new_layer")?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_relief"
            val language = p.text("language") ?: "en"
            val leftOut = try {
                reliefLayer(project, layer, name, metres, made, language).second
            } catch (e: NotPoints) {
                return@RasterAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NotHeights) {
                return@RasterAction ActionResult.Failed(NOT_HEIGHTS, e.message ?: "not heights")
            } catch (e: NoCrs) {
                return@RasterAction ActionResult.Failed(NO_CRS, e.message ?: "no crs")
            } catch (e: TooManyPixels) {
                return@RasterAction ActionResult.Failed(TOO_MANY_PIXELS, e.message ?: "too many pixels")
            }
            ActionResult.Done(JsonObject(workspace.about() + ("left_out" to JsonPrimitive(leftOut))))
        },
        RasterAction(
            ROUTE, "Quickest route on foot",
            "Adds a layer of lines to the open project: the quickest way on foot over raster [name] (a single band of heights in " +
                "metres, such as a DEM) from each saved point feature of layer [layer] to the next, in the order they were added, " +
                "stepping from pixel to pixel (to any of the eight round each), each step as slow as Tobler's hiking function says on " +
                "its slope (6 km/h × e^(−3.5 × |slope + 0.05|)), going round steep ground, across no pixel with no data, through the " +
                "centres of the pixels passed and ending on the points, such as the way to walk between planned stops; each leg a " +
                "line with its number from 1, its minutes (to a tenth) and its length in metres from pixel centre to pixel centre in " +
                "fields named in [language] (段号, 用时_分钟, 长度_米 for zh; leg, minutes, length_m for en). It looks only within the " +
                "box round the points widened by half its size (at least 10 pixels), cut to the raster and to 50000 pixels. In the " +
                "layer's CRS, named [new_layer] (numbered when taken; the layer's name and _route unless given). Fails with " +
                "too_few_points for fewer than two points, off_raster for a point off the raster or on no data, too_many_pixels " +
                "when the points are too far apart for that, and no_route when no data cuts them off. Only for a layer of points " +
                "without unsaved edits; refused for a raster of colours; the raster's file is only read. Saved at once, not undone",
            Risk.EDIT, ROUTE_PARAMS, """{"name": "高程", "layer": "计划停留点", "language": "zh"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            val raster = project.rasters.firstOrNull { it.name == name } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "there is no raster $name")
            if (!raster.file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${raster.file.path} is not there")
            val layer = p.text("layer").orEmpty()
            if (project.layers.none { it.name == layer }) return@RasterAction ActionResult.Failed(NO_LAYER, "there is no layer $layer")
            if (workspace.editing.isModified(layer)) return@RasterAction ActionResult.Failed(UNSAVED, "save or discard the edits of $layer first")
            val made = p.text("new_layer")?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_route"
            val language = p.text("language") ?: "en"
            try {
                routeLayer(project, layer, name, made, language)
            } catch (e: NotPoints) {
                return@RasterAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: TooFewPoints) {
                return@RasterAction ActionResult.Failed(TOO_FEW_POINTS, e.message ?: "too few points")
            } catch (e: NotHeights) {
                return@RasterAction ActionResult.Failed(NOT_HEIGHTS, e.message ?: "not heights")
            } catch (e: NoCrs) {
                return@RasterAction ActionResult.Failed(NO_CRS, e.message ?: "no crs")
            } catch (e: OffRaster) {
                return@RasterAction ActionResult.Failed(OFF_RASTER, e.message ?: "off the raster")
            } catch (e: TooManyPixels) {
                return@RasterAction ActionResult.Failed(TOO_MANY_PIXELS, e.message ?: "too many pixels")
            } catch (e: NoRoute) {
                return@RasterAction ActionResult.Failed(NO_ROUTE, e.message ?: "no route")
            }
            ActionResult.Done(workspace.about())
        },
        RasterAction(
            REMOVE, "Remove raster", "Takes raster [name] out of the open project; its file stays where it is",
            Risk.EDIT, NAME_PARAMS, """{"name": "影像"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            project.removeRaster(p.text("name").orEmpty())
            ActionResult.Done(workspace.about())
        },
    )

    // Why the probe's [info] of [file] is no raster to show, or null when it is one.
    private fun refusal(info: JsonObject, file: File): ActionResult.Failed? = when {
        (info["kind"] as? JsonPrimitive)?.contentOrNull != "raster" -> ActionResult.Failed(NOT_RASTER, "${file.name} is not a raster")
        // Without a CRS and an extent there is no knowing where on the map it goes.
        info["crs"] !is JsonObject || (info["extent"] as? JsonArray)?.size != 4 -> ActionResult.Failed(NO_CRS, "${file.name} does not say where it is")
        else -> null
    }

    // What the probe said, with the version of the file it read, so that a file put in its place is seen.
    private fun withVersion(info: JsonObject, file: File) = JsonObject(info + (FILE_VERSION to JsonPrimitive(fileVersion(file))))

    private fun within(file: File, folder: File) = file == folder || file.path.startsWith(folder.path.trimEnd(File.separatorChar) + File.separator)

    private class RasterAction(
        id: String,
        name: String,
        description: String,
        risk: Risk,
        params: JsonObject,
        example: String,
        private val body: suspend (Caller, JsonObject) -> ActionResult,
    ) : Action {
        override val spec = ActionSpec(id, name, description, params, risk, Stability.PREVIEW, examples = listOf(schema(example)))

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body(caller, params)
    }

    companion object {
        const val ADD = "raster.add"
        const val DISPLAY = "raster.display"
        const val REMOVE = "raster.remove"
        const val REFRESH = "raster.refresh"
        const val MOVE = "raster.move"
        const val CONTOUR = "raster.contour"

        /** Adds a layer of the points of a layer, each with the raster's value where it lies. */
        const val SAMPLE = "raster.sample"

        /** The key in a raster's info of the version of the file the probe read ([fileVersion]). */
        const val FILE_VERSION = "file_version"

        /** Failure codes: no project open, a file outside the GeoCrew folder (for the AI), and what is wrong with the file. */
        const val NO_PROJECT = "no_project"
        const val OUTSIDE = "outside"
        const val NOT_FOUND = "not_found"
        const val UNREADABLE = "unreadable"
        const val NOT_RASTER = "not_raster"
        const val NO_CRS = "no_crs"

        /** Contour failures: a raster of colours, an interval not above 0, one that makes more levels than allowed or none. */
        const val NOT_HEIGHTS = "not_heights"
        const val CONTOUR_INTERVAL = "contour_interval"
        const val TOO_MANY_CONTOURS = "too_many_contours"
        const val NO_CONTOURS = "no_contours"

        /** A contour failure: index contours asked for every fewer than 2 or more than 10 levels. */
        const val CONTOUR_INDEX = "contour_index"

        /** raster.sample failures: no such layer, one with unsaved edits, one of lines or areas. */
        const val NO_LAYER = "no_layer"
        const val UNSAVED = "unsaved"
        const val NOT_POINTS = "not_points"

        /** Adds a layer of points along the lines of a layer, each with how far along and the raster's value there. */
        const val PROFILE = "raster.profile"

        /** raster.profile failures: a layer of points or areas, one with no line, too many points. */
        const val NOT_LINES = "not_lines"
        const val NO_LINE = "no_line"
        const val TOO_MANY_POINTS = "too_many_points"

        /** Adds a copy of a layer of areas, each with statistics of the raster's pixels inside it. */
        const val ZONAL = "raster.zonal"

        /** raster.zonal failures: a layer of points or lines, areas over too many pixels. */
        const val NOT_AREAS = "not_areas"
        const val TOO_MANY_PIXELS = "too_many_pixels"

        /** Adds a layer of the quickest way on foot over a raster of heights between the points of a layer. */
        const val ROUTE = "raster.route"

        /** raster.route failures: fewer than two points, a point off the raster or on no data, no way round no data. */
        const val TOO_FEW_POINTS = "too_few_points"
        const val OFF_RASTER = "off_raster"
        const val NO_ROUTE = "no_route"

        /** Adds a layer of the points of a layer, each with the raster's slope and aspect where it lies. */
        const val SLOPE = "raster.slope"

        /** Adds a copy of a layer of lines, each with the raster's heights at its ends, the rise, length and grade. */
        const val GRADIENT = "raster.gradient"

        /** Adds a copy of a layer of lines, each with its lowest and highest height on the raster and how far it climbs and descends. */
        const val CLIMB = "raster.climb"

        /** Adds a copy of a layer of lines, each with how long it takes to walk there and back over the raster's heights. */
        const val HIKE = "raster.hike"

        /** Adds a layer of the points of a layer, each with the raster's lowest and highest height round it and their difference. */
        const val RELIEF = "raster.relief"

        private fun schema(s: String) = Json.parseToJsonElement(s).jsonObject

        private val ADD_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["path"], "properties": {"path": {"type": "string"}, "name": {"type": "string"}}}""",
        )
        private val DISPLAY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name"],
                "properties": {"name": {"type": "string"}, "visible": {"type": "boolean"}, "opacity": {"type": "number"},
                "render": {"enum": ["default", "hillshade", "relief"]},
                "light": {"enum": ["all", "n", "ne", "e", "se", "s", "sw", "w", "nw"]},
                "ramp": {"enum": ["terrain", "blue_red", "earth"]},
                "breaks": {"type": "array", "items": {"type": "number"}},
                "shade": {"type": "boolean"}}}""",
        )
        private val MOVE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name", "to"],
                "properties": {"name": {"type": "string"}, "to": {"type": "integer"}}}""",
        )
        private val CONTOUR_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name", "interval"],
                "properties": {"name": {"type": "string"}, "interval": {"type": "number"}, "field": {"type": "string"}, "layer": {"type": "string"},
                    "index": {"type": "integer", "minimum": $MIN_INDEX_EVERY, "maximum": $MAX_INDEX_EVERY}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val SAMPLE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name", "layer"],
                "properties": {"name": {"type": "string"}, "layer": {"type": "string"}, "field": {"type": "string"}, "new_layer": {"type": "string"}}}""",
        )
        private val PROFILE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name", "layer", "metres"],
                "properties": {"name": {"type": "string"}, "layer": {"type": "string"}, "metres": {"type": "number", "minimum": 1, "maximum": 100000},
                "field": {"type": "string"}, "new_layer": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val ZONAL_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name", "layer"],
                "properties": {"name": {"type": "string"}, "layer": {"type": "string"}, "new_layer": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val SLOPE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name", "layer"],
                "properties": {"name": {"type": "string"}, "layer": {"type": "string"}, "new_layer": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val RELIEF_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name", "layer", "metres"],
                "properties": {"name": {"type": "string"}, "layer": {"type": "string"}, "metres": {"type": "number", "minimum": 0.01, "maximum": 100000},
                "new_layer": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val CLIMB_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name", "layer", "metres"],
                "properties": {"name": {"type": "string"}, "layer": {"type": "string"}, "metres": {"type": "number", "minimum": 1, "maximum": 100000},
                "new_layer": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val GRADIENT_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name", "layer"],
                "properties": {"name": {"type": "string"}, "layer": {"type": "string"}, "new_layer": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val ROUTE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name", "layer"],
                "properties": {"name": {"type": "string"}, "layer": {"type": "string"}, "new_layer": {"type": "string"},
                "language": {"enum": ["zh", "en"]}}}""",
        )
        private val NAME_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name"], "properties": {"name": {"type": "string"}}}""",
        )
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** The version of [file]: its size and when it last changed. Another version means another file in its place. */
fun fileVersion(file: File): String = "${file.length().toString(36)}-${file.lastModified().toString(36)}"
