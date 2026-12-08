package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The Delaunay triangles of [points] ((x, y), all different): no point lies
 * inside the circle through the corners of any of them. Each is three
 * indexes into [points], counterclockwise. None when the points span no area
 * (fewer than three, or all on a line). Bowyer–Watson, in time growing with
 * the square of the number of points.
 */
fun delaunay(points: List<DoubleArray>): List<IntArray> {
    if (points.size < 3) return emptyList()
    val minX = points.minOf { it[0] }
    val minY = points.minOf { it[1] }
    val span = maxOf(points.maxOf { it[0] } - minX, points.maxOf { it[1] } - minY).takeIf { it > 0 } ?: return emptyList()
    // Worked out in a square of side 1 from the lower left, so the tests need no tolerance of their own scale.
    val all = points.map { doubleArrayOf((it[0] - minX) / span, (it[1] - minY) / span) } +
        listOf(doubleArrayOf(-100.0, -100.0), doubleArrayOf(101.0, -100.0), doubleArrayOf(0.5, 101.0))
    val n = points.size
    fun cross(a: Int, b: Int, c: Int) =
        (all[b][0] - all[a][0]) * (all[c][1] - all[a][1]) - (all[b][1] - all[a][1]) * (all[c][0] - all[a][0])
    fun ccw(t: IntArray) = if (cross(t[0], t[1], t[2]) < 0) intArrayOf(t[0], t[2], t[1]) else t
    // Whether point p is inside the circle through the corners of t (counterclockwise).
    fun inCircle(t: IntArray, p: Int): Boolean {
        val (a, b, c) = t.map { all[it] }
        val d = all[p]
        val ax = a[0] - d[0]
        val ay = a[1] - d[1]
        val bx = b[0] - d[0]
        val by = b[1] - d[1]
        val cx = c[0] - d[0]
        val cy = c[1] - d[1]
        val det = (ax * ax + ay * ay) * (bx * cy - cx * by) - (bx * bx + by * by) * (ax * cy - cx * ay) + (cx * cx + cy * cy) * (ax * by - bx * ay)
        return det > 1e-12
    }
    var triangles = mutableListOf(intArrayOf(n, n + 1, n + 2))
    for (p in 0 until n) {
        val (bad, good) = triangles.partition { inCircle(it, p) }
        // The edges of the hole: those of one bad triangle only.
        val edges = HashMap<Pair<Int, Int>, Int>()
        for (t in bad) {
            for (i in 0..2) {
                val a = t[i]
                val b = t[(i + 1) % 3]
                val key = if (a < b) a to b else b to a
                edges[key] = (edges[key] ?: 0) + 1
            }
        }
        triangles = good.toMutableList()
        for (t in bad) {
            for (i in 0..2) {
                val a = t[i]
                val b = t[(i + 1) % 3]
                if (edges[if (a < b) a to b else b to a] == 1 && cross(a, b, p) != 0.0) triangles += ccw(intArrayOf(a, b, p))
            }
        }
    }
    return triangles.filter { t -> t.all { it < n } && kotlin.math.abs(cross(t[0], t[1], t[2])) > 1e-12 }
}

/**
 * Adds to [project] a new layer [name] of areas: the [delaunay] triangles
 * of the saved points of [layer], worked out in metres in a projection
 * centred on the layer, each with its number from 1 in a field named in
 * [language] (序号 for zh, number for en), in the layer's CRS. A point
 * feature of several points goes by its first; a point at the very place of
 * an earlier one is left out. Like an imported layer it is saved at once and
 * not undone. Gives the layer and how many points were left out. Throws
 * [NotPoints] for a layer of no points, [TooManyPoints] past
 * [MAX_VORONOI_POINTS] points and [NothingToBuffer] when the points span no
 * area.
 */
fun delaunayLayer(project: Project, layer: String, name: String, language: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    val store = project.target(layer).store
    val points = store.features().filter { pointsOf(it.geometry).isNotEmpty() }
    if (points.isEmpty()) throw NothingToBuffer("$layer has no point")
    if (points.size > MAX_VORONOI_POINTS) throw TooManyPoints(points.size.toLong(), MAX_VORONOI_POINTS)
    val (longitude, latitude) = middleOf(Crs.transform(points.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no point")
    val metric = localMetres(longitude, latitude)
    val placed = Crs.transform(points.map { it.geometry }, srs, metric).map { pointsOf(it).firstOrNull() }
    val seen = HashSet<Pair<Double, Double>>()
    val sites = points.indices.mapNotNull { i -> placed[i]?.takeIf { seen.add(it[0] to it[1]) } }
    val triangles = delaunay(sites)
    if (triangles.isEmpty()) throw NothingToBuffer("the points of $layer span no area")
    fun xy(p: DoubleArray) = buildJsonArray { add(JsonPrimitive(p[0])); add(JsonPrimitive(p[1])) }
    val shapes: List<JsonObject?> = triangles.map { t ->
        buildJsonObject {
            put("type", "Polygon")
            put("coordinates", JsonArray(listOf(JsonArray(t.map { xy(sites[it]) } + listOf(xy(sites[t[0]]))))))
        }
    }
    val back = Crs.transform(shapes, metric, srs)
    val number = if (language == "zh") "序号" else "number"
    val rows = back.withIndex().filter { it.value != null }.mapIndexed { k, (_, shape) ->
        shape to mapOf<String, JsonElement>(number to JsonPrimitive(k + 1))
    }
    val described = buildJsonArray { add(buildJsonObject { put("name", number); put("type", "integer") }) }.toString()
    return importRows(project, "POLYGON", srs, described, rows, name) to (points.size - sites.size)
}
