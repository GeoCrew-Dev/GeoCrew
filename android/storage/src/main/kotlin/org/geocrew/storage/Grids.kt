package org.geocrew.storage

import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The most cells a grid may have. */
const val MAX_GRID_CELLS = 10_000

/** A failure: the grid would have more than [MAX_GRID_CELLS] cells. */
class TooManyCells(val cells: Long) : Exception("the grid would have $cells cells, more than $MAX_GRID_CELLS")

/**
 * The cells of a grid of squares of [size] that covers the box [west],
 * [south], [east], [north]: lined up on whole multiples of [size], as (row,
 * column, west, south) with rows counted from the north and both from 1.
 * Throws [TooManyCells] past [MAX_GRID_CELLS].
 */
fun gridCells(west: Double, south: Double, east: Double, north: Double, size: Double): List<DoubleArray> {
    val x0 = floor(west / size) * size
    val y1 = ceil(north / size) * size
    // A box with no width or height still gets one cell.
    val columns = maxOf(1L, ceil((east - x0) / size).toLong())
    val rows = maxOf(1L, ceil((y1 - south) / size).toLong())
    if (columns * rows > MAX_GRID_CELLS) throw TooManyCells(columns * rows)
    return buildList {
        for (r in 0 until rows) for (c in 0 until columns) {
            add(doubleArrayOf(r + 1.0, c + 1.0, x0 + c * size, y1 - (r + 1) * size))
        }
    }
}

/**
 * Which of [cells] (as [gridCells] gives them: row, column, west, south),
 * squares of [size], touch one of [shapes] (GeoJSON in the same plane): a
 * point or vertex inside the square or on its edge, a line or the edge of an
 * area crossing the square's edge, or a corner of the square inside an area
 * (so a square wholly inside an area touches it, and one wholly in a hole
 * does not).
 */
fun touchingCells(cells: List<DoubleArray>, size: Double, shapes: List<JsonObject?>): List<Boolean> {
    class Shape(val geometry: JsonObject, val vertices: List<DoubleArray>, val lines: List<List<DoubleArray>>, val box: List<Double>, val area: Boolean)
    val known = shapes.mapNotNull { g ->
        g ?: return@mapNotNull null
        val lines = linesOf(g)
        val vertices = pointsOf(g) + lines.flatten()
        if (vertices.isEmpty()) return@mapNotNull null
        val box = listOf(vertices.minOf { it[0] }, vertices.minOf { it[1] }, vertices.maxOf { it[0] }, vertices.maxOf { it[1] })
        Shape(g, vertices, lines, box, partsOf(g).isNotEmpty())
    }
    return cells.map { (_, _, west, south) ->
        val east = west + size
        val north = south + size
        val corners = listOf(doubleArrayOf(west, south), doubleArrayOf(east, south), doubleArrayOf(east, north), doubleArrayOf(west, north))
        known.any { shape ->
            if (shape.box[0] > east || shape.box[2] < west || shape.box[1] > north || shape.box[3] < south) return@any false
            shape.vertices.any { it[0] in west..east && it[1] in south..north } ||
                shape.lines.any { line ->
                    line.zipWithNext().any { (a, b) -> (0..3).any { k -> crossing(a, b, corners[k], corners[(k + 1) % 4]) != null } }
                } ||
                shape.area && corners.any { inArea(it, shape.geometry) }
        }
    }
}

/**
 * Adds to [project] a new layer [name] of a grid of squares of [metres] (or,
 * with [points], the points at their centres) over the box around the saved
 * features of [layer], laid out in metres in a projection centred on the
 * layer and taken back into the layer's CRS, with the row (from the north) and
 * column (from the west) of each in fields named in [language] (行 and 列 for
 * zh, row and column for en). With [touching], only the squares that touch
 * a feature ([touchingCells]; with [points], their centres). Like an imported
 * layer it is saved at once and not undone. Throws [NothingToBuffer] for a layer with no feature with a
 * position and [TooManyCells] past [MAX_GRID_CELLS].
 */
fun gridLayer(
    project: Project,
    layer: String,
    metres: Double,
    points: Boolean,
    name: String,
    language: String,
    touching: Boolean = false,
): Project.Layer {
    require(metres >= 1 && metres <= MAX_BUFFER_METRES) { "the size is at least 1 and at most ${MAX_BUFFER_METRES.toInt()} metres" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val geometries = project.target(layer).store.features().map { it.geometry }
    val (longitude, latitude) = middleOf(Crs.transform(geometries, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no feature with a position")
    val metric = localMetres(longitude, latitude)
    val measured = Crs.transform(geometries, srs, metric)
    val (west, south, east, north) = boxOf(measured) ?: throw NothingToBuffer("$layer has no feature with a position")
    val all = gridCells(west, south, east, north, metres)
    val cells = if (touching) all.zip(touchingCells(all, metres, measured)).filter { it.second }.map { it.first } else all
    fun xy(x: Double, y: Double) = buildJsonArray { add(JsonPrimitive(x)); add(JsonPrimitive(y)) }
    val shapes: List<JsonObject?> = cells.map { (_, _, x, y) ->
        if (points) {
            buildJsonObject { put("type", "Point"); put("coordinates", xy(x + metres / 2, y + metres / 2)) }
        } else {
            buildJsonObject {
                put("type", "Polygon")
                put(
                    "coordinates",
                    buildJsonArray {
                        add(buildJsonArray { add(xy(x, y)); add(xy(x + metres, y)); add(xy(x + metres, y + metres)); add(xy(x, y + metres)); add(xy(x, y)) })
                    },
                )
            }
        }
    }
    val back = Crs.transform(shapes, metric, srs)
    val (row, column) = if (language == "zh") "行" to "列" else "row" to "column"
    val described = buildJsonArray {
        add(buildJsonObject { put("name", row); put("type", "integer") })
        add(buildJsonObject { put("name", column); put("type", "integer") })
    }.toString()
    val rows = cells.mapIndexed { i, (r, c) -> back[i] to mapOf(row to JsonPrimitive(r.toInt()), column to JsonPrimitive(c.toInt())) }
    return importRows(project, if (points) "POINT" else "POLYGON", srs, described, rows, name)
}
