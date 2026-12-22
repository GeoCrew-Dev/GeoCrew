package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Centres
import org.geocrew.core.project.Hulls
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Move
import org.geocrew.core.project.Places
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.project.mapCounted

/** A failure: the features lie all on one line or one spot, and no area goes round them; or, with [AnalysisActions.FLAT_EACH], round none by itself. */
class Flat(message: String, val code: String = AnalysisActions.FLAT) : Exception(message)

/** How [boundsLayer] draws round: the box along north and east. */
const val BOUNDS_BOX = "box"

/** How [boundsLayer] draws round: the smallest rectangle at any angle. */
const val BOUNDS_ROTATED = "rotated"

/** How [boundsLayer] draws round: the convex hull. */
const val BOUNDS_HULL = "hull"

/** How [boundsLayer] draws round: the smallest circle. */
const val BOUNDS_CIRCLE = "circle"

/** The sides of a circle drawn as an area. */
const val CIRCLE_SIDES = 72

private fun polygon(ring: List<Xy>) =
    JsonObject(mapOf("type" to JsonPrimitive("Polygon"), "coordinates" to JsonArray(listOf(JsonArray(ring.map { JsonArray(listOf(JsonPrimitive(it.x), JsonPrimitive(it.y))) })))))

private fun around(points: List<Xy>, how: String): List<Xy>? = when (how) {
    BOUNDS_ROTATED -> Hulls.rotated(points)
    BOUNDS_HULL -> Hulls.convex(points)
    BOUNDS_CIRCLE -> Hulls.smallestCircle(points)?.let { Hulls.ring(it, CIRCLE_SIDES) }
    else -> Hulls.box(points)
}

/**
 * Adds to [project] a new layer [name] of areas drawn [how] round each saved
 * feature of [layer] (a [BOUNDS_BOX] along north and east, the smallest
 * [BOUNDS_ROTATED] rectangle, the convex [BOUNDS_HULL] or the smallest
 * [BOUNDS_CIRCLE] as [CIRCLE_SIDES] sides), each keeping its values, or with
 * [whole] one round them all; worked out in metres in a projection centred
 * on the layer. A feature on one line or one spot (a single point, a
 * straight line) is left out and counted; refused ([Flat]) when [whole]
 * goes round no area.
 */
fun boundsLayer(project: Project, layer: String, how: String, whole: Boolean, name: String): Made {
    val frame = frameOf(project, layer)
    val metric = Crs.transform(frame.kept.map { it.geometry }, frame.srs, frame.metric)
    val points = metric.map { g -> Places.positions(g).map { Xy(it.first, it.second) } }
    val fields = if (whole) emptyList() else project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val drawn: List<Pair<JsonObject?, Map<String, JsonElement>>> = if (whole) {
        val ring = around(points.flatten(), how) ?: throw Flat("$layer lies on one line or one spot")
        listOf(polygon(ring) to emptyMap())
    } else {
        frame.kept.indices.mapNotNull { i -> LongWork.at(i, points.size); around(points[i], how)?.let { polygon(it) to frame.kept[i].properties.filterKeys { k -> k in names } } }
    }
    val back = Crs.transform(drawn.map { it.first }, frame.metric, frame.srs)
    val rows = drawn.indices.filter { back[it] != null }.map { back[it] to drawn[it].second }
    if (rows.isEmpty()) throw Flat("$layer has no feature that an area goes round", AnalysisActions.FLAT_EACH)
    val added = importRows(project, "POLYGON", frame.srs, fields, rows, name)
    if (whole) return Made(added, frame.leftOut, if (frame.leftOut > 0) ToolResult.EMPTY else null)
    val flat = frame.kept.size - rows.size
    val counts = mapOf(ToolResult.EMPTY to frame.leftOut, ToolResult.FLAT to flat)
    return Made(added, counts.values.sum(), counts.filterValues { it > 0 }.keys.singleOrNull())
}

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] turned
 * [degrees] clockwise and made [scale] times as large about the middle of
 * each ([Centres.centre]), or with [aboutLayer] about the middle of the box
 * round them all, then moved [east] and [north] metres, worked out in metres
 * in a projection centred on the layer, heights as they were, values kept.
 * Features with no position are left out and counted.
 */
fun moveLayer(project: Project, layer: String, east: Double, north: Double, degrees: Double, scale: Double, aboutLayer: Boolean, name: String): Made {
    val frame = frameOf(project, layer)
    val metric = Crs.transform(frame.kept.map { it.geometry }, frame.srs, frame.metric)
    val box = Shapes.box(metric.flatMap { g -> Places.positions(g).map { Xy(it.first, it.second) } })
    val middle = box?.let { Xy((it.minX + it.maxX) / 2, (it.minY + it.maxY) / 2) } ?: Xy(0.0, 0.0)
    val moved = metric.mapCounted { _, g ->
        val about = if (aboutLayer) middle else Centres.centre(g) ?: middle
        Move(east, north, degrees, scale, about).of(g)
    }
    val back = Crs.transform(moved, frame.metric, frame.srs)
    val fields = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val rows = frame.kept.indices.filter { back[it] != null }.map { i -> back[i] to frame.kept[i].properties.filterKeys { it in names } }
    if (rows.isEmpty()) throw NothingToMeasure("$layer has nothing that could be moved")
    val added = importRows(project, frame.own.geometry ?: "GEOMETRY", frame.srs, fields, rows, name)
    val leftOut = frame.features.size - rows.size
    return Made(added, leftOut, if (leftOut > 0) ToolResult.EMPTY else null)
}
