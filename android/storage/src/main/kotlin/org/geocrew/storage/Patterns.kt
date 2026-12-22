package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Grid
import org.geocrew.core.project.Limits
import org.geocrew.core.project.Places
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.project.Voronoi

private fun ring(points: List<Xy>) =
    JsonObject(mapOf("type" to JsonPrimitive("Polygon"), "coordinates" to JsonArray(listOf(JsonArray(points.map { JsonArray(listOf(JsonPrimitive(it.x), JsonPrimitive(it.y))) })))))

/**
 * Adds to [project] a new layer [name] of areas: for each saved point of
 * [layer] the area nearer to it than to any other point ([Voronoi]), cut to
 * a box a tenth larger than the points' box, worked out in metres in a
 * projection centred on the layer, with its point's values. Left out and
 * counted: features with no position, lines and areas of a layer of mixed
 * shapes, and a point at the same spot as one before it. Refused
 * ([NotPoints]) for a layer with no points and ([TooManyVertices]) for more
 * than [Voronoi.MAX_POINTS] points.
 */
fun thiessenLayer(project: Project, layer: String, name: String): Made {
    val frame = frameOf(project, layer)
    val isPoint = frame.kept.map { Shapes.kind(it.geometry) == Shapes.POINT }
    if (isPoint.none { it }) throw NotPoints("$layer holds no points")
    val count = isPoint.count { it }
    if (count > Voronoi.MAX_POINTS) throw TooManyVertices(count.toLong())
    val metric = Crs.transform(frame.kept.map { it.geometry }, frame.srs, frame.metric)
    val at = frame.kept.indices.filter { isPoint[it] }
    // A point of several parts goes by its first.
    val points = at.map { i -> Places.positions(metric[i]).first().let { Xy(it.first, it.second) } }
    val box = Voronoi.frame(points) ?: throw NothingToMeasure("$layer has no point with a position")
    val cells = Voronoi.cells(points, box)
    val fields = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val drawn = at.indices.filter { cells[it] != null }
    val back = Crs.transform(drawn.map { ring(cells[it]!!) }, frame.metric, frame.srs)
    val rows = drawn.indices.filter { back[it] != null }.map { k -> back[k] to frame.kept[at[drawn[k]]].properties.filterKeys { it in names } }
    val added = importRows(project, "POLYGON", frame.srs, fields, rows, name)
    val counts = mapOf(
        ToolResult.EMPTY to frame.leftOut + (drawn.size - rows.size),
        ToolResult.NOT_POINT to isPoint.count { !it },
        ToolResult.SAME_SPOT to at.size - drawn.size,
    )
    return Made(added, counts.values.sum(), counts.filterValues { it > 0 }.keys.singleOrNull())
}

/**
 * Adds to [project] a new layer [name] of square cells of [metres] covering
 * the box round the saved features of [layer], from its lower left corner,
 * in a projection in metres centred on the layer, each with its row (from 1
 * at the top) and column (from 1 at the left) in fields row and column.
 * Refused ([TooManyVertices]) for more than [Limits.FEATURES] cells.
 */
fun gridLayer(project: Project, layer: String, metres: Double, name: String): Made {
    val frame = frameOf(project, layer)
    val metric = Crs.transform(frame.kept.map { it.geometry }, frame.srs, frame.metric)
    val box = Shapes.box(metric.flatMap { g -> Places.positions(g).map { Xy(it.first, it.second) } })
        ?: throw NothingToMeasure("$layer has no feature with a position")
    if (Grid.count(box, metres) > Limits.FEATURES) throw TooManyVertices(Grid.count(box, metres))
    val cells = Grid.cells(box, metres)!!
    val back = Crs.transform(cells.map { ring(it.ring) }, frame.metric, frame.srs)
    val (row, column) = if (chinese()) "行" to "列" else "row" to "column"
    val fields = listOf(Field(row, FieldType.INTEGER), Field(column, FieldType.INTEGER))
    val rows: List<Pair<JsonObject?, Map<String, JsonElement>>> = cells.indices.filter { back[it] != null }.map { i ->
        back[i] to mapOf(row to JsonPrimitive(cells[i].row), column to JsonPrimitive(cells[i].column))
    }
    val added = importRows(project, "POLYGON", frame.srs, fields, rows, name)
    return Made(added, 0, null)
}
