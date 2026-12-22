package org.geocrew.storage

import kotlin.math.floor
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.PixelRuns
import org.geocrew.core.project.Pixels
import org.geocrew.core.project.Shapes

/**
 * Adds to [project] a new layer [name] of points: each saved point of
 * [layer] (a multipoint by its first), with its values and, from raster
 * [raster] (a single band of heights in metres, such as a DEM, its scale and
 * offset applied), the lowest and highest height of the pixels whose middles
 * lie within [metres] of it ([Pixels.near]; the pixels' size on the ground
 * measured on the ellipsoid where it lies) and the difference, the local
 * relief, in fields min_height, max_height and relief or 最低高程, 最高高程
 * and 起伏度 by the phone's language. Pixels with no data are passed over.
 * Points off the raster (off_raster) or with no data round them (no_data)
 * are kept with all three empty and counted; lines and areas (not_point) and
 * features with no place (empty) are left out. Throws [NotPoints] for a
 * layer with no points, [NotHeights] for a raster of colours, [NoCrs] when
 * either does not say where it is and [TooManyPixels] past
 * [MAX_ZONE_PIXELS] pixels to look at in all.
 */
fun reliefLayer(project: Project, layer: String, raster: String, metres: Double, name: String): Made {
    require(metres > 0 && metres.isFinite()) { "metres is more than 0" }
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
    val grid = rasterGrid(found)
    val t = grid.transform
    val places = pixelsOf(grid, srs, points.map { Shapes.points(it.geometry).firstOrNull() })

    // The size on the ground of the pixel each point lies in: from its middle to the next one's across and down.
    val cells = places.map { p -> p?.let { floor(it.x).toInt() to floor(it.y).toInt() } }
    val wanted = cells.filterNotNull().distinct()
    val corners = wanted.flatMap { (c, l) -> listOf(c to l, c + 1 to l, c to l + 1) }
    val middles = DoubleArray(corners.size * 2)
    corners.forEachIndexed { k, (c, l) -> Pixels.centre(t, c, l).let { middles[2 * k] = it.x; middles[2 * k + 1] = it.y } }
    val ground = Crs.transform(grid.wkt, Crs.LONGITUDE_LATITUDE, middles)
    fun at(k: Int) = Shapes.Xy(ground[2 * k], ground[2 * k + 1])
    val size = wanted.indices.associate { i ->
        wanted[i] to (Geodesic.distance(at(3 * i), at(3 * i + 1)) to Geodesic.distance(at(3 * i), at(3 * i + 2)))
    }
    val looked = cells.sumOf { cell -> cell?.let { size.getValue(it).let { (dx, dy) -> Pixels.nearBox(metres, dx, dy) } } ?: 0L }
    if (looked > MAX_ZONE_PIXELS) throw TooManyPixels(looked)
    val runs = PixelRuns()
    places.forEachIndexed { i, p ->
        LongWork.check()
        val (dx, dy) = size[cells[i] ?: return@forEachIndexed]!!
        if (dx > 0 && dy > 0) Pixels.near(p!!.x, p.y, metres, dx, dy, grid.width, grid.height) { line, from, to -> runs.add(i, line, from, to) }
    }
    val lowest = DoubleArray(points.size) { Double.POSITIVE_INFINITY }
    val highest = DoubleArray(points.size) { Double.NEGATIVE_INFINITY }
    readRuns(found, grid, runs) { i, _, _, value ->
        if (!value.isNaN()) {
            lowest[i] = minOf(lowest[i], value)
            highest[i] = maxOf(highest[i], value)
        }
    }
    val ranges = points.indices.map { i -> if (lowest[i] <= highest[i]) lowest[i] to highest[i] else null }

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val taken = kept.toMutableSet()
    val zh = chinese()
    fun field(english: String, chinese: String) = Shapes.freeName(if (zh) chinese else english, taken).also { taken += it }
    val names = listOf(field("min_height", "最低高程"), field("max_height", "最高高程"), field("relief", "起伏度"))
    val rows = points.mapIndexed { i, f ->
        val r = ranges[i]
        val values = listOf(r?.first, r?.second, r?.let { it.second - it.first })
        val added: Map<String, JsonElement> = names.zip(values).associate { (n, v) -> n to (v?.let { JsonPrimitive(it) } ?: JsonNull) }
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val off = places.count { it == null }
    val counts = mapOf(
        ToolResult.OFF_RASTER to off,
        ToolResult.NO_DATA to ranges.count { it == null } - off,
        ToolResult.NOT_POINT to notPoint,
        ToolResult.EMPTY to empty,
    )
    return Made(
        importRows(project, own.geometry ?: "POINT", srs, fields + names.map { Field(it, FieldType.REAL) }, rows, name),
        counts.values.sum(),
        counts.filterValues { it > 0 }.keys.firstOrNull(),
    )
}
