package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.PixelRuns
import org.geocrew.core.project.Pixels
import org.geocrew.core.project.Places
import org.geocrew.core.project.Shapes

/** The most pixels a run of statistics in areas reads, over all the areas of a layer: read a block at a time, never held all at once. */
const val MAX_ZONE_PIXELS = 4_000_000

/** A failure: the tool would go through more than [MAX_ZONE_PIXELS] pixels of the raster ([pixels], or as many as it had counted). */
class TooManyPixels(val pixels: Long) : Exception("$pixels pixels, more than $MAX_ZONE_PIXELS")

/**
 * Adds to [project] a new layer [name] of areas: each saved area of [layer]
 * with its values and figures of raster [raster] (a single band, such as a
 * DEM, its scale and offset applied) over the pixels whose middles lie within
 * it (not in its holes): how many have a value, the lowest, the highest, the
 * difference between them and the mean, in fields pixels, min, max, range and
 * mean or 像元数, 最小值, 最大值, 高差 and 平均值 by the phone's language. An
 * area that holds no pixel middle with a value (off the raster, smaller than
 * a pixel, over no data) is kept with the count 0 and the rest empty and
 * counted (off_raster); points and lines (not_area) and features with no
 * shape (empty) are left out. In the layer's CRS; the raster's file is only
 * read. Throws [NotAreas] for a layer with no areas, [NotHeights] for a
 * raster of colours, [NoCrs] when either does not say where it is and
 * [TooManyPixels] past [MAX_ZONE_PIXELS] pixels.
 */
fun zonalLayer(project: Project, layer: String, raster: String, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    if (features.none { Shapes.kind(it.geometry) == Shapes.AREA && Shapes.box(it.geometry) != null }) throw NotAreas("$layer holds no areas").orNoShapes(own, features, "POLYGON")
    var empty = 0
    var notArea = 0
    val areas = features.filter { f ->
        when {
            Shapes.box(f.geometry) == null -> { empty++; false }
            Shapes.kind(f.geometry) != Shapes.AREA -> { notArea++; false }
            else -> true
        }
    }
    val grid = rasterGrid(found)

    // The pixels whose middles each area holds, on the raster's grid, and their figures as they are read.
    val runs = PixelRuns()
    Crs.transform(areas.map { it.geometry }, srs, grid.wkt).forEachIndexed { i, moved ->
        LongWork.check()
        Pixels.within(grid.transform, grid.width, grid.height, Shapes.areas(moved?.let { g -> Places.middle(g)?.let { (x, _) -> Across180.turned(g, grid.turn(x)) } })) { line, from, to ->
            runs.add(i, line, from, to)
            if (runs.size > MAX_ZONE_PIXELS) throw TooManyPixels(runs.size)
        }
    }
    val counted = IntArray(areas.size)
    val lowest = DoubleArray(areas.size) { Double.POSITIVE_INFINITY }
    val highest = DoubleArray(areas.size) { Double.NEGATIVE_INFINITY }
    val sums = DoubleArray(areas.size)
    readRuns(found, grid, runs) { i, _, _, value ->
        if (!value.isNaN()) {
            counted[i]++
            lowest[i] = minOf(lowest[i], value)
            highest[i] = maxOf(highest[i], value)
            sums[i] += value
        }
    }

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val taken = kept.toMutableSet()
    val zh = chinese()
    fun field(english: String, chinese: String) = Shapes.freeName(if (zh) chinese else english, taken).also { taken += it }
    val count = field("pixels", "像元数")
    val least = field("min", "最小值")
    val most = field("max", "最大值")
    val range = field("range", "高差")
    val mean = field("mean", "平均值")
    var none = 0
    val rows = areas.mapIndexed { i, f ->
        val figures: Map<String, JsonElement> = if (counted[i] == 0) {
            none++
            mapOf(count to JsonPrimitive(0), least to JsonNull, most to JsonNull, range to JsonNull, mean to JsonNull)
        } else {
            mapOf(
                count to JsonPrimitive(counted[i]),
                least to JsonPrimitive(lowest[i]),
                most to JsonPrimitive(highest[i]),
                range to JsonPrimitive(highest[i] - lowest[i]),
                mean to JsonPrimitive(sums[i] / counted[i]),
            )
        }
        f.geometry to (f.properties.filterKeys { it in kept } + figures)
    }
    val counts = mapOf(ToolResult.OFF_RASTER to none, ToolResult.NOT_AREA to notArea, ToolResult.EMPTY to empty)
    val added = listOf(Field(count, FieldType.INTEGER)) + listOf(least, most, range, mean).map { Field(it, FieldType.REAL) }
    return Made(
        importRows(project, own.geometry ?: "MULTIPOLYGON", srs, fields + added, rows, name),
        counts.values.sum(),
        counts.filterValues { it > 0 }.keys.firstOrNull(),
    )
}
