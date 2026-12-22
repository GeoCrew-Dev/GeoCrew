package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Along
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Shapes

/** The most points a profile reads at once: each reads up to four pixels. */
const val MAX_PROFILE_POINTS = 20_000

/**
 * Adds to [project] a new layer [name] of points: a profile of raster
 * [raster] (a single band, such as a DEM, its scale and offset applied) along
 * each saved line of [layer] (each part of a multiline from its own start), a
 * point at its start, one every [metres] metres (flat on the map) and one at
 * its end, each with its line's values, how far along it lies in field
 * chainage_m or 里程_米 by the phone's language and the raster's value there in
 * field [field] (numbered when taken), weighed from the four pixels round it
 * as [sampleLayer] does. Measured and placed as [pointsAlongLayer]. Points
 * off the raster (off_raster) or on a pixel with no data (no_data) are kept
 * with the value empty and counted; points, areas and features with no
 * position are left out and counted. Refused ([NoLines]) for a layer with no
 * lines, ([NotHeights]) for a raster of colours and ([TooManyPoints]) for
 * more than [MAX_PROFILE_POINTS] points.
 */
fun profileLayer(project: Project, layer: String, raster: String, metres: Double, field: String, name: String): Made {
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

    val fields = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val taken = names.toMutableSet()
    val chainage = Shapes.freeName(if (chinese()) "里程_米" else "chainage_m", taken).also { taken += it }
    val added = Shapes.freeName(field.ifBlank { raster }, taken)
    val places = ArrayList<Triple<Int, DoubleArray, Double>>()
    parts.forEachIndexed { k, (i, own, metric) ->
        LongWork.check()
        val marks = Along.every(totals[k], metres, MAX_PROFILE_POINTS.toLong()) ?: throw TooManyPoints(MAX_PROFILE_POINTS + 1, MAX_PROFILE_POINTS)
        for (d in marks) Along.at(own, metric, d)?.let { places += Triple(i, it, d) }
    }
    if (places.isEmpty()) throw NoLines("$layer holds no line with two positions")
    val grid = rasterGrid(found)
    val pixels = pixelsOf(grid, frame.srs, places.map { (_, p, _) -> Shapes.Xy(p[0], p[1]) })
    val values = bilinearReads(found, grid, pixels)
    val rows = places.mapIndexed { j, (i, p, d) ->
        val value: JsonElement = values[j]?.let { JsonPrimitive(it) } ?: JsonNull
        val row: Map<String, JsonElement> = frame.kept[i].properties.filterKeys { it in names } + mapOf(chainage to JsonPrimitive(d), added to value)
        (pointAt(p) as JsonObject?) to row
    }
    val off = pixels.count { it == null }
    val counts = mapOf(
        ToolResult.OFF_RASTER to off,
        ToolResult.NO_DATA to values.indices.count { pixels[it] != null && values[it] == null },
        ToolResult.EMPTY to frame.leftOut,
        ToolResult.NOT_LINE to isLine.count { !it },
    )
    val made = importRows(project, "POINT", frame.srs, fields + Field(chainage, FieldType.REAL) + Field(added, FieldType.REAL), rows, name)
    return Made(made, counts.values.sum(), counts.filterValues { it > 0 }.keys.firstOrNull())
}
