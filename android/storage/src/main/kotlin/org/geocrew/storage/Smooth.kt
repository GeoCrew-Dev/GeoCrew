package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The most times a line may be smoothed. */
const val MAX_SMOOTH_TIMES = 5

/**
 * [line] ((x, y)) cut at its corners [times] times (Chaikin): each segment
 * gives the points a quarter and three quarters along it. An open line keeps
 * its two ends; a [closed] one (its last point the same as its first) stays
 * closed. Lines of fewer than three points stay as they are.
 */
fun smoothed(line: List<DoubleArray>, times: Int, closed: Boolean): List<DoubleArray> {
    var points = if (closed) line.dropLast(1) else line
    if (points.size < 3) return line
    repeat(times) {
        val next = mutableListOf<DoubleArray>()
        if (!closed) next += points.first()
        val segments = if (closed) points.indices.map { points[it] to points[(it + 1) % points.size] } else points.zipWithNext()
        for ((a, b) in segments) {
            next += doubleArrayOf(0.75 * a[0] + 0.25 * b[0], 0.75 * a[1] + 0.25 * b[1])
            next += doubleArrayOf(0.25 * a[0] + 0.75 * b[0], 0.25 * a[1] + 0.75 * b[1])
        }
        if (!closed) next += points.last()
        points = next
    }
    return if (closed) points + doubleArrayOf(points.first()[0], points.first()[1]) else points
}

/**
 * [geometry] (GeoJSON) with each line and each ring of an area [smoothed]
 * [times] times, as (x, y) only (a third coordinate is left out). Anything
 * else, a point for one, stays as it is.
 */
fun smoothedGeometry(geometry: JsonObject?, times: Int): JsonObject? {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return geometry
    fun xy(e: JsonElement?): DoubleArray? {
        val a = e as? JsonArray ?: return null
        val x = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return null
        val y = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return null
        return doubleArrayOf(x, y)
    }
    fun line(e: JsonElement?, closed: Boolean): JsonArray {
        val points = (e as? JsonArray).orEmpty().mapNotNull { xy(it) }
        val ring = closed && points.size > 3 && points.first().contentEquals(points.last())
        return JsonArray(smoothed(points, times, ring).map { p -> buildJsonArray { add(JsonPrimitive(p[0])); add(JsonPrimitive(p[1])) } })
    }
    fun area(e: JsonElement?) = JsonArray((e as? JsonArray).orEmpty().map { line(it, closed = true) })
    val coordinates = geometry["coordinates"]
    val made: JsonElement = when (type) {
        "LineString" -> line(coordinates, closed = false)
        "MultiLineString" -> JsonArray((coordinates as? JsonArray).orEmpty().map { line(it, closed = false) })
        "Polygon" -> area(coordinates)
        "MultiPolygon" -> JsonArray((coordinates as? JsonArray).orEmpty().map { area(it) })
        "GeometryCollection" -> return JsonObject(
            geometry + ("geometries" to JsonArray((geometry["geometries"] as? JsonArray).orEmpty().map { smoothedGeometry(it as? JsonObject, times) ?: it })),
        )
        else -> return geometry
    }
    return JsonObject(geometry + ("coordinates" to made))
}

/**
 * Adds to [project] a new layer [name] of the saved lines or areas of
 * [layer], each [smoothedGeometry] [times] times (1 to [MAX_SMOOTH_TIMES]),
 * with their values, in the layer's CRS. Like an imported layer it is saved
 * at once and not undone. Throws [OnlyPoints] for a layer of points and
 * [NothingToBuffer] for one with no feature with a position.
 */
fun smoothLayer(project: Project, layer: String, times: Int, name: String): Project.Layer {
    require(times in 1..MAX_SMOOTH_TIMES) { "smoothed 1 to $MAX_SMOOTH_TIMES times" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" in own.geometry?.uppercase().orEmpty()) throw OnlyPoints("$layer holds points")
    val store = project.target(layer).store
    val features = store.features().filter { it.geometry != null }
    if (features.isEmpty()) throw NothingToBuffer("$layer has no feature with a position")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val rows = features.map { f -> smoothedGeometry(f.geometry, times) to f.properties.filterKeys { it in kept } }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, own.geometry ?: "LINESTRING", srs, described, rows, name)
}
