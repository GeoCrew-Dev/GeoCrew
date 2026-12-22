package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Along
import org.geocrew.core.project.Climbs
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Shapes

/**
 * Adds to [project] a new layer [name]: a copy of each saved line of
 * [layer] with its values and, from raster [raster] (a single band of heights
 * in metres, such as a DEM, its scale and offset applied) read at its start,
 * every [metres] metres along it (flat on the map) and at its end, each part
 * of a multiline on its own and each height weighed from the four pixels round
 * the place (bilinear, so a line along a contour does not climb from pixel to
 * pixel): its height at the start and the end, the lowest and highest, how far
 * it climbs and falls in all, its length, its mean grade in percent and the
 * minutes to walk it there and back by Tobler's hiking function ([Climbs]).
 * A line with no height (off the raster, over no data) is kept with them all
 * empty and counted (off_raster); points, areas and features with no shape
 * are left out and counted. Refused ([NoLines]) for a layer with no lines,
 * ([NotHeights]) for a raster of colours and ([TooManyPoints]) for more than
 * [MAX_PROFILE_POINTS] places.
 */
fun climbLayer(project: Project, layer: String, raster: String, metres: Double, name: String): Made {
    require(metres > 0 && metres.isFinite()) { "metres is more than 0" }
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val frame = frameOf(project, layer)
    val isLine = frame.kept.map { Shapes.kind(it.geometry) == Shapes.LINE }
    if (isLine.none { it }) throw NoLines("$layer holds no lines")
    val parts = lineParts(frame)
    val totals = parts.map { (_, _, metric) -> Along.cumulative(metric).last() }
    val count = totals.sumOf { (it / metres).toLong() + 2 }
    if (count > MAX_PROFILE_POINTS) throw TooManyPoints(count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), MAX_PROFILE_POINTS)

    // The places along each part and the height at each.
    val places = parts.mapIndexed { k, (_, own, metric) ->
        LongWork.check()
        val marks = Along.every(totals[k], metres, MAX_PROFILE_POINTS.toLong()) ?: throw TooManyPoints(MAX_PROFILE_POINTS + 1, MAX_PROFILE_POINTS)
        marks.mapNotNull { d -> Along.at(own, metric, d)?.let { d to it } }
    }
    val grid = rasterGrid(found)
    val flat = places.flatten()
    val heightsAt = bilinearReads(found, grid, pixelsOf(grid, frame.srs, flat.map { (_, p) -> Shapes.Xy(p[0], p[1]) }))
    var at = 0
    val profiles = places.map { part -> part.map { (d, _) -> d to heightsAt[at++] } }
    val climbs = frame.kept.indices.map { i -> parts.indices.filter { parts[it].first == i }.map { profiles[it] } }
        .map { if (it.isEmpty()) null else Climbs.of(it) }

    val fields = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val taken = kept.toMutableSet()
    val zh = chinese()
    fun field(english: String, chinese: String) = Shapes.freeName(if (zh) chinese else english, taken).also { taken += it }
    val names = listOf(
        field("start_height", "起点高程"), field("end_height", "终点高程"), field("min_height", "最低高程"), field("max_height", "最高高程"),
        field("ascent_m", "累计爬升_米"), field("descent_m", "累计下降_米"), field("length_m", "长度_米"), field("grade_pct", "平均坡度_百分比"),
        field("there_min", "去程_分钟"), field("back_min", "返程_分钟"),
    )
    var none = 0
    val rows = ArrayList<Pair<JsonObject?, Map<String, JsonElement>>>()
    frame.kept.forEachIndexed { i, f ->
        if (!isLine[i]) return@forEachIndexed
        val c = climbs[i]
        if (c == null) none++
        val values = listOf(c?.start, c?.end, c?.lowest, c?.highest, c?.up, c?.down, c?.length, c?.grade, c?.there, c?.back)
        val figures: Map<String, JsonElement> = names.zip(values).associate { (n, v) -> n to (v?.let { JsonPrimitive(it) } ?: JsonNull) }
        rows += f.geometry to (f.properties.filterKeys { it in kept } + figures)
    }
    val counts = mapOf(ToolResult.OFF_RASTER to none, ToolResult.EMPTY to frame.leftOut, ToolResult.NOT_LINE to isLine.count { !it })
    val made = importRows(project, frame.own.geometry ?: "MULTILINESTRING", frame.srs, fields + names.map { Field(it, FieldType.REAL) }, rows, name)
    return Made(made, counts.values.sum(), counts.filterValues { it > 0 }.keys.firstOrNull())
}
