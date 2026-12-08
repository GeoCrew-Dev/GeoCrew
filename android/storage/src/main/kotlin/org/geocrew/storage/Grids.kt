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
 * Adds to [project] a new layer [name] of a grid of squares of [metres] (or,
 * with [points], the points at their centres) over the box around the saved
 * features of [layer], laid out in metres in a projection centred on the
 * layer and taken back into the layer's CRS, with the row (from the north) and
 * column (from the west) of each in fields named in [language] (行 and 列 for
 * zh, row and column for en). Like an imported layer it is saved at once and
 * not undone. Throws [NothingToBuffer] for a layer with no feature with a
 * position and [TooManyCells] past [MAX_GRID_CELLS].
 */
fun gridLayer(project: Project, layer: String, metres: Double, points: Boolean, name: String, language: String): Project.Layer {
    require(metres >= 1 && metres <= MAX_BUFFER_METRES) { "the size is at least 1 and at most ${MAX_BUFFER_METRES.toInt()} metres" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val geometries = project.target(layer).store.features().map { it.geometry }
    val (longitude, latitude) = middleOf(Crs.transform(geometries, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no feature with a position")
    val metric = localMetres(longitude, latitude)
    val (west, south, east, north) = boxOf(Crs.transform(geometries, srs, metric)) ?: throw NothingToBuffer("$layer has no feature with a position")
    val cells = gridCells(west, south, east, north, metres)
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
