package org.geocrew.storage

import kotlin.math.hypot
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.geology.Outcrops
import org.geocrew.core.geology.PlaneThrough
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Xy

/** How many points' planes are followed at once: each asks the DEM at thousands of places. */
const val MAX_OUTCROPS = 200

/** A failure: no group of points makes a plane, being too few or, with [inLine], nearly in a line. */
class NoPlanes(message: String, val inLine: Boolean) : Exception(message)

private fun rasterOf(project: Project, name: String): Project.Raster {
    val raster = project.rasters.firstOrNull { it.name == name } ?: throw IllegalArgumentException("there is no raster $name")
    if (!heights(raster.info)) throw NotHeights("$name is not a single band of heights")
    return raster
}

// The points among [features], and how many were none: with no place, and lines and areas.
private fun pointsOf(own: Project.Layer, features: List<Feature>): Triple<List<Pair<Feature, Xy>>, Int, Int> {
    if (features.none { Shapes.kind(it.geometry) == Shapes.POINT }) throw NotPoints("${own.name} holds no points").orNoShapes(own, features, "POINT")
    var empty = 0
    var notPoint = 0
    val points = features.mapNotNull { f ->
        val place = Shapes.points(f.geometry).firstOrNull()
        when {
            Shapes.box(f.geometry) == null -> null.also { empty++ }
            Shapes.kind(f.geometry) != Shapes.POINT || place == null -> null.also { notPoint++ }
            else -> f to place
        }
    }
    return Triple(points, empty, notPoint)
}

private fun flat(places: List<Xy>) = DoubleArray(places.size * 2) { i -> places[i / 2].let { if (i % 2 == 0) it.x else it.y } }
private fun pairs(xy: DoubleArray) = List(xy.size / 2) { Xy(xy[2 * it], xy[2 * it + 1]) }

/**
 * Adds to [project] a new layer [name] of lines: for each saved point of
 * [layer] whose fields [dipDirection] and [dip] make a plane, where that
 * plane, through the point on the ground, meets the ground of [raster] again
 * within [metres] ([Outcrops]), with the point's values. The heights are read
 * as far apart as the raster's pixels, or a little farther for a long reach.
 */
fun outcropLayer(project: Project, layer: String, dipDirection: String, dip: String, raster: String, metres: Double, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val found = rasterOf(project, raster)
    val store = project.target(layer).store
    needFields(store, layer, dipDirection, dip)
    val (points, empty, notPoint) = pointsOf(own, savedFeatures(project, layer))
    val planes = planesOf(points.map { it.first }, dipDirection, dip)
    val measured = points.indices.filter { planes[it] != null }
    if (measured.isEmpty()) throw NothingToMeasure("no point of $layer has a plane in $dipDirection and $dip", AnalysisActions.NO_VALUES)
    if (measured.size > MAX_OUTCROPS) throw TooManyPoints(measured.size, MAX_OUTCROPS)
    val grid = rasterGrid(found)
    val degrees = pairs(Crs.transform(srs, Crs.LONGITUDE_LATITUDE, flat(measured.map { points[it].second })))
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    var noData = 0
    val rows = measured.indices.mapNotNull { k ->
        LongWork.at(k, measured.size)
        val i = measured[k]
        val metric = localMetres(degrees[k].x, degrees[k].y)
        // What a pixel is on the ground here, by where 100 m east and north of the point lie.
        val marks = pixelsOf(grid, metric, listOf(Xy(0.0, 0.0), Xy(100.0, 0.0), Xy(0.0, 100.0)))
        val here = marks[0] ?: return@mapNotNull null.also { noData++ }
        val pixel = marks.drop(1).filterNotNull().maxOfOrNull { hypot(it.x - here.x, it.y - here.y) }?.let { 100 / it } ?: (metres / 50)
        val around = Outcrops.Around(metres, pixel)
        val read = bilinearReads(found, grid, pixelsOf(grid, metric, around.places))
        val height = read[read.size / 2] ?: return@mapNotNull null.also { noData++ }
        val lines = Outcrops.lines(planes[i]!!, height, around, DoubleArray(read.size) { read[it] ?: Double.NaN })
        if (lines.isEmpty()) return@mapNotNull null.also { noData++ }
        val shape: JsonObject = buildJsonObject {
            put("type", "MultiLineString")
            putJsonArray("coordinates") {
                for (line in lines) addJsonArray { for (p in pairs(Crs.transform(metric, srs, flat(line)))) addJsonArray { add(p.x); add(p.y) } }
            }
        }
        shape to points[i].first.properties.filterKeys { it in kept }
    }
    if (rows.isEmpty()) throw NothingToMeasure("$raster has no height at any of these points", AnalysisActions.NO_VALUES)
    val counts = mapOf(ToolResult.NO_VALUE to points.size - measured.size, ToolResult.NO_DATA to noData, ToolResult.NOT_POINT to notPoint, ToolResult.EMPTY to empty)
    return Made(importRows(project, "MULTILINESTRING", srs, fields, rows, name), counts.values.sum(), counts.filterValues { it > 0 }.keys.firstOrNull())
}

/**
 * Adds to [project] a new layer [name] of points: the plane through the saved
 * points of [layer] ([PlaneThrough]), all of them or those of each value of
 * field [by], at the middle of them. Their heights are those of [raster]
 * where they are or the numbers in [heightField].
 */
fun planeThroughLayer(project: Project, layer: String, raster: String?, heightField: String?, by: String?, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val dem = raster?.let { rasterOf(project, it) }
    needFields(project.target(layer).store, layer, heightField, by)
    val (points, empty, notPoint) = pointsOf(own, savedFeatures(project, layer))
    val read: List<Double?> = if (dem != null) {
        val grid = rasterGrid(dem)
        bilinearReads(dem, grid, pixelsOf(grid, srs, points.map { it.second }))
    } else points.map { (f, _) -> numberOf(f.properties[heightField]) }
    val groups = points.indices.filter { read[it] != null }.groupBy { i -> by?.let { (points[i].first.properties[it] as? JsonPrimitive)?.takeUnless { p -> p is JsonNull }?.contentOrNull?.takeIf(String::isNotBlank) } }
    val zh = chinese()
    val taken = listOfNotNull(by).toMutableSet()
    fun field(english: String, chinese: String) = Shapes.freeName(if (zh) chinese else english, taken).also { taken += it }
    val names = listOf(field("count", "个数"), field("dip_direction", "倾向"), field("dip", "倾角"), field("off_m", "离面最远_米"))
    var few = 0
    var inLine = 0
    val rows = groups.mapNotNull { (key, members) ->
        LongWork.check()
        if (members.size < 3) return@mapNotNull null.also { few += members.size }
        val places = members.map { points[it].second }
        val middle = middleOf(places, srs)
        val at = pairs(Crs.transform(srs, Crs.LONGITUDE_LATITUDE, flat(places)))
        val metric = localMetres(at.sumOf { it.x } / at.size, at.sumOf { it.y } / at.size)
        val metres = pairs(Crs.transform(srs, metric, flat(places)))
        val through = PlaneThrough.of(members.mapIndexed { k, i -> doubleArrayOf(metres[k].x, metres[k].y, read[i]!!) }) ?: return@mapNotNull null.also { inLine += members.size }
        fun n(v: Double?): JsonElement = v?.let { JsonPrimitive(Math.round(it * 100) / 100.0) } ?: JsonNull
        val values = listOf(JsonPrimitive(members.size), n(through.plane.dipDirection), n(through.plane.dip), n(through.off))
        middle to ((if (by != null) mapOf(by to (key?.let { JsonPrimitive(it) } ?: JsonNull)) else emptyMap()) + names.zip(values).toMap())
    }
    if (rows.isEmpty()) throw NoPlanes("no group of points of $layer makes a plane", inLine = inLine > 0)
    val fields = listOfNotNull(by?.let { Field(it, FieldType.STRING) }, Field(names[0], FieldType.INTEGER)) + names.drop(1).map { Field(it, FieldType.REAL) }
    val counts = mapOf(ToolResult.TOO_FEW to few, ToolResult.IN_LINE to inLine, ToolResult.NO_VALUE to points.size - groups.values.sumOf { it.size }, ToolResult.NOT_POINT to notPoint, ToolResult.EMPTY to empty)
    return Made(importRows(project, "POINT", srs, fields, rows, name), counts.values.sum(), counts.filterValues { it > 0 }.keys.firstOrNull())
}
