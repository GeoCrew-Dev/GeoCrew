package org.geocrew.storage

import kotlin.math.floor
import kotlin.math.hypot
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.PixelRuns
import org.geocrew.core.project.Pixels
import org.geocrew.core.project.Routes
import org.geocrew.core.project.Shapes

/**
 * Adds to [project] a new layer [name] of lines: the quickest way on foot
 * ([Routes]) over raster [raster] (a single band of heights in
 * metres, such as a DEM, its scale and offset applied) from each saved point
 * of [layer] (a multipoint by its first) to the next, in the layer's order,
 * through the middles of the pixels passed and ending on the points
 * themselves; each leg with its number from 1, its minutes and its length in
 * metres from pixel middle to pixel middle, in fields leg, minutes and
 * length_m or 段, 分钟 and 长度_米 by the phone's language. Pixels with no
 * data are not crossed. It looks only within the box round the points,
 * widened by half its size and at least 10 pixels each way, cut to the raster;
 * the pixels' size on the ground is taken at its middle. A leg with an end
 * off the raster (off_raster) or on no data, or cut off by no data (no_data),
 * is left out and counted, as are lines and areas (not_point) and features
 * with no place (empty). Throws [NotPoints] for a layer with no points,
 * [NothingToMeasure] for fewer than two, [NotHeights] for a raster of
 * colours, [NoCrs] when either does not say where it is and [TooManyPixels]
 * past [MAX_ZONE_PIXELS] pixels to look at, or more than a third of the
 * phone's memory for the app would hold.
 */
fun routeLayer(project: Project, layer: String, raster: String, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    if (features.none { Shapes.kind(it.geometry) == Shapes.POINT }) throw NotPoints("$layer holds no points").orNoShapes(own, features, "POINT")
    var empty = 0
    var notPoint = 0
    val points = features.filter { f ->
        when {
            Shapes.box(f.geometry) == null -> { empty++; false }
            Shapes.kind(f.geometry) != Shapes.POINT -> { notPoint++; false }
            else -> true
        }
    }
    if (points.size < 2) throw NothingToMeasure("$layer has fewer than two points to go between", AnalysisActions.TOO_FEW)
    val places = points.map { Shapes.points(it.geometry).first() }
    val grid = rasterGrid(found)
    val t = grid.transform
    val cells = pixelsOf(grid, srs, places).map { p -> p?.let { floor(it.x).toInt() to floor(it.y).toInt() } }

    // The window looked in: round the points on the raster, widened, cut to the raster.
    val on = cells.filterNotNull()
    val legs = points.indices.drop(1)
    var off = 0
    var noData = 0
    val rows = ArrayList<Pair<JsonObject?, Map<String, JsonElement>>>()
    val zh = chinese()
    val legName = if (zh) "段" else "leg"
    val minutesName = if (zh) "分钟" else "minutes"
    val lengthName = if (zh) "长度_米" else "length_m"
    if (on.isNotEmpty()) {
        val c0 = on.minOf { it.first }
        val c1 = on.maxOf { it.first }
        val l0 = on.minOf { it.second }
        val l1 = on.maxOf { it.second }
        val padC = maxOf(10, (c1 - c0 + 1) / 2)
        val padL = maxOf(10, (l1 - l0 + 1) / 2)
        val left = maxOf(0, c0 - padC)
        val right = minOf(grid.width - 1, c1 + padC)
        val topLine = maxOf(0, l0 - padL)
        val bottom = minOf(grid.height - 1, l1 + padL)
        val width = right - left + 1
        val count = width.toLong() * (bottom - topLine + 1)
        // Looking for a way goes back and forth over all of the window, so it is all held, though read a block at a time.
        if (count > MAX_ZONE_PIXELS || count * Routes.BYTES_A_PIXEL > Runtime.getRuntime().maxMemory() / 3) throw TooManyPixels(count)
        val heights = DoubleArray(count.toInt()) { Double.NaN }
        val runs = PixelRuns()
        for (l in topLine..bottom) runs.add(0, l, left, right)
        readRuns(found, grid, runs) { _, c, l, height -> heights[(l - topLine) * width + c - left] = height }

        // The pixels' size on the ground at the window's middle.
        val mc = (left + right) / 2
        val ml = (topLine + bottom) / 2
        val middles = DoubleArray(6)
        listOf(mc to ml, mc + 1 to ml, mc to ml + 1).forEachIndexed { k, (c, l) ->
            Pixels.centre(t, c, l).let { middles[2 * k] = it.x; middles[2 * k + 1] = it.y }
        }
        val ground = Crs.transform(grid.wkt, Crs.LONGITUDE_LATITUDE, middles)
        fun at(k: Int) = Shapes.Xy(ground[2 * k], ground[2 * k + 1])
        val dx = Geodesic.distance(at(0), at(1))
        val dy = Geodesic.distance(at(0), at(2))

        val degrees = Across180.geographic(srs)
        val routes = Routes(heights, width, dx, dy)
        for (k in legs) {
            LongWork.at(k - 1, legs.size)
            val a = cells[k - 1]
            val b = cells[k]
            if (a == null || b == null) { off++; continue }
            val route = routes.quickest((a.second - topLine) * width + a.first - left, (b.second - topLine) * width + b.first - left)
            if (route == null) { noData++; continue }
            val (path, minutes) = route
            var length = 0.0
            path.zipWithNext().forEach { (p, q) -> length += hypot((q % width - p % width) * dx, (q / width - p / width) * dy) }
            val inner = path.drop(1).dropLast(1)
            val xy = DoubleArray(inner.size * 2)
            inner.forEachIndexed { i, p -> Pixels.centre(t, p % width + left, p / width + topLine).let { xy[2 * i] = it.x; xy[2 * i + 1] = it.y } }
            // Written on the side of the 180th meridian the points are on, whichever the raster counts from.
            val back = Crs.transform(grid.wkt, srs, xy)
            val line = buildJsonObject {
                put("type", "LineString")
                put("coordinates", buildJsonArray {
                    add(buildJsonArray { add(places[k - 1].x); add(places[k - 1].y) })
                    for (i in inner.indices) add(buildJsonArray { add(back[2 * i] + if (degrees) Across180.turn(back[2 * i], places[k].x) else 0.0); add(back[2 * i + 1]) })
                    add(buildJsonArray { add(places[k].x); add(places[k].y) })
                })
            }
            rows += line to mapOf(legName to JsonPrimitive(k), minutesName to JsonPrimitive(minutes), lengthName to JsonPrimitive(length))
        }
    } else {
        off = legs.size
    }
    val counts = mapOf(
        ToolResult.OFF_RASTER to off,
        ToolResult.NO_DATA to noData,
        ToolResult.NOT_POINT to notPoint,
        ToolResult.EMPTY to empty,
    )
    val fields = listOf(Field(legName, FieldType.INTEGER), Field(minutesName, FieldType.REAL), Field(lengthName, FieldType.REAL))
    return Made(
        importRows(project, "LINESTRING", srs, fields, rows, name),
        counts.values.sum(),
        counts.filterValues { it > 0 }.keys.firstOrNull(),
    )
}
