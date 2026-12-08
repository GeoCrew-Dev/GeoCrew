package org.geocrew.storage

import kotlin.math.abs
import kotlin.math.hypot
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

/**
 * The centre of [geometry] (GeoJSON) in its own coordinates, as (x, y): of
 * areas the centre of their area (holes taken away), of lines the centre of
 * their length, of points their mean. It may lie outside a curved or
 * hollow shape. Null for no geometry or no position; areas with no area
 * fall back to the centre of their edges, lines with no length to the mean
 * of their points.
 */
fun centreOf(geometry: JsonObject?): DoubleArray? {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return null
    if (type == "GeometryCollection") {
        val parts = (geometry["geometries"] as? JsonArray).orEmpty().mapNotNull { centreOf(it as? JsonObject) }
        return mean(parts)
    }
    val coordinates = geometry["coordinates"] as? JsonArray ?: return null
    fun position(e: JsonElement?): DoubleArray? {
        val a = e as? JsonArray ?: return null
        val x = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return null
        val y = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return null
        return doubleArrayOf(x, y)
    }
    fun line(e: JsonElement?): List<DoubleArray> = (e as? JsonArray).orEmpty().mapNotNull { position(it) }
    return when (type) {
        "Point" -> position(coordinates)
        "MultiPoint" -> mean(coordinates.mapNotNull { position(it) })
        "LineString" -> alongLines(listOf(line(coordinates)))
        "MultiLineString" -> alongLines(coordinates.map { line(it) })
        "Polygon" -> ofAreas(listOf(coordinates.map { line(it) }))
        "MultiPolygon" -> ofAreas(coordinates.map { p -> (p as? JsonArray).orEmpty().map { line(it) } })
        else -> null
    }
}

private fun mean(points: List<DoubleArray>): DoubleArray? =
    if (points.isEmpty()) null else doubleArrayOf(points.sumOf { it[0] } / points.size, points.sumOf { it[1] } / points.size)

// The centre of the length of [lines]: each segment's middle, weighted by its length.
private fun alongLines(lines: List<List<DoubleArray>>): DoubleArray? {
    var length = 0.0
    var x = 0.0
    var y = 0.0
    for (line in lines) {
        for ((a, b) in line.zipWithNext()) {
            val d = hypot(b[0] - a[0], b[1] - a[1])
            length += d
            x += d * (a[0] + b[0]) / 2
            y += d * (a[1] + b[1]) / 2
        }
    }
    return if (length > 0) doubleArrayOf(x / length, y / length) else mean(lines.flatten())
}

// The centre of the area of [polygons] (rings, the first the outer one): each ring's signed area and centre, holes taken away.
private fun ofAreas(polygons: List<List<List<DoubleArray>>>): DoubleArray? {
    // Taken from the first point, so the sums stay small for projected coordinates of millions of metres.
    val origin = polygons.firstOrNull()?.firstOrNull()?.firstOrNull() ?: return null
    var area = 0.0
    var x = 0.0
    var y = 0.0
    for (rings in polygons) {
        for ((i, ring) in rings.withIndex()) {
            var a = 0.0
            var cx = 0.0
            var cy = 0.0
            val closed = if (ring.isNotEmpty() && !ring.first().contentEquals(ring.last())) ring + listOf(ring.first()) else ring
            for ((p, q) in closed.zipWithNext()) {
                val px = p[0] - origin[0]
                val py = p[1] - origin[1]
                val qx = q[0] - origin[0]
                val qy = q[1] - origin[1]
                val cross = px * qy - qx * py
                a += cross
                cx += (px + qx) * cross
                cy += (py + qy) * cross
            }
            // Outer rings add, holes take away, whichever way round they were drawn.
            val sign = if (i == 0) 1.0 else -1.0
            area += sign * abs(a) / 2
            if (a != 0.0) {
                x += sign * abs(a) / 2 * (cx / (3 * a))
                y += sign * abs(a) / 2 * (cy / (3 * a))
            }
        }
    }
    if (abs(area) < 1e-18) return alongLines(polygons.flatten())
    return doubleArrayOf(origin[0] + x / area, origin[1] + y / area)
}

/**
 * A place that lies on [geometry] (GeoJSON) in its own coordinates, as (x, y),
 * near its centre: of areas the centre ([centreOf]) when it lies within them,
 * and else the middle of the widest stretch within them across the centre's
 * height (or across the middle of the height of one of their parts); of lines
 * the place on them nearest the centre; of points the one nearest their mean.
 * Null for no geometry or no position.
 */
fun placeOn(geometry: JsonObject?): DoubleArray? {
    val centre = centreOf(geometry) ?: return null
    val parts = partsOf(geometry)
    if (parts.isEmpty()) return closestOn(centre, geometry)
    if (inArea(centre, geometry)) return centre
    val heights = listOf(centre[1]) + parts.mapNotNull { rings ->
        val ys = rings.firstOrNull().orEmpty().map { it[1] }
        if (ys.isEmpty()) null else (ys.min() + ys.max()) / 2
    }
    for (y in heights) {
        // Where the edges cross the height, counted as inArea counts them, so between each pair of crossings is within.
        val xs = mutableListOf<Double>()
        for (rings in parts) for (ring in rings) {
            if (ring.size < 3) continue
            var j = ring.size - 1
            for (i in ring.indices) {
                val a = ring[i]
                val b = ring[j]
                if ((a[1] > y) != (b[1] > y)) xs += (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1]) + a[0]
                j = i
            }
        }
        xs.sort()
        val widest = xs.chunked(2).filter { it.size == 2 && it[1] > it[0] }.maxByOrNull { it[1] - it[0] } ?: continue
        return doubleArrayOf((widest[0] + widest[1]) / 2, y)
    }
    return closestOn(centre, geometry)
}

/**
 * Adds to [project] a new layer [name] of points: the centre ([centreOf]) of
 * each saved line or area of [layer], with its values, in the layer's CRS (the
 * centre is taken in the layer's own coordinates); with [inside] a place on
 * each one near its centre ([placeOn]) instead. Like an imported layer it
 * is saved at once and not undone. Throws [OnlyPoints] for a layer of points
 * and [NothingToBuffer] for one with no feature with a position.
 */
fun centroidLayer(project: Project, layer: String, name: String, inside: Boolean = false): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" in own.geometry?.uppercase().orEmpty()) throw OnlyPoints("$layer holds points")
    val store = project.target(layer).store
    val rows = store.features().mapNotNull { f ->
        val c = (if (inside) placeOn(f.geometry) else centreOf(f.geometry)) ?: return@mapNotNull null
        val point = buildJsonObject {
            put("type", "Point")
            put("coordinates", buildJsonArray { add(JsonPrimitive(c[0])); add(JsonPrimitive(c[1])) })
        }
        point to f.properties
    }
    if (rows.isEmpty()) throw NothingToBuffer("$layer has no feature with a position")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, "POINT", srs, described, rows.map { (g, p) -> g to p.filterKeys { it in kept } }, name)
}
