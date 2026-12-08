package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The most points a layer of Thiessen polygons may be made from. */
const val MAX_VORONOI_POINTS = 2_000

/**
 * The part of [polygon] ((x, y) corners, not closed) nearer to [site] than
 * to [other], or as near: cut along the line halfway between them.
 */
private fun nearerTo(polygon: List<DoubleArray>, site: DoubleArray, other: DoubleArray): List<DoubleArray> {
    val mx = (site[0] + other[0]) / 2
    val my = (site[1] + other[1]) / 2
    val dx = other[0] - site[0]
    val dy = other[1] - site[1]
    // Above 0: nearer to other.
    fun side(p: DoubleArray) = (p[0] - mx) * dx + (p[1] - my) * dy
    val kept = mutableListOf<DoubleArray>()
    for (i in polygon.indices) {
        val a = polygon[i]
        val b = polygon[(i + 1) % polygon.size]
        val sa = side(a)
        val sb = side(b)
        if (sa <= 0) kept += a
        if ((sa < 0 && sb > 0) || (sa > 0 && sb < 0)) {
            val t = sa / (sa - sb)
            kept += doubleArrayOf(a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1]))
        }
    }
    return kept
}

/**
 * The Thiessen (Voronoi) cell of each of [sites] ((x, y), all different)
 * within the box [west], [south], [east], [north]: the place in the box
 * nearer to that site than to any other, as its corners, anticlockwise and
 * not closed. A cell can be empty only when its site is outside the box.
 */
fun voronoiCells(sites: List<DoubleArray>, west: Double, south: Double, east: Double, north: Double): List<List<DoubleArray>> {
    val box = listOf(doubleArrayOf(west, south), doubleArrayOf(east, south), doubleArrayOf(east, north), doubleArrayOf(west, north))
    return sites.mapIndexed { i, site ->
        // Nearer sites first, so the cell gets small soon and later cuts have few corners to go through.
        val others = sites.indices.filter { it != i }.sortedBy { j ->
            val dx = sites[j][0] - site[0]
            val dy = sites[j][1] - site[1]
            dx * dx + dy * dy
        }
        var cell = box
        for (j in others) {
            if (cell.isEmpty()) break
            cell = nearerTo(cell, site, sites[j])
        }
        cell
    }
}

/**
 * Adds to [project] a new layer [name] of areas: the Thiessen (Voronoi)
 * polygon of each saved point of [layer], the place nearer to it than to any
 * other point, with the point's values, worked out in metres in a projection
 * centred on the layer, within the box around the points with a margin of a
 * tenth of its larger side (at least 100 metres), and taken back into the
 * layer's CRS. A point feature of several points goes by its first; a point
 * at the very place of an earlier one is left out. Like an imported layer it
 * is saved at once and not undone. Gives the layer and how many points were
 * left out. Throws [NotPoints] for a layer of no points, [NothingToBuffer]
 * with no point and [TooManyPoints] past [MAX_VORONOI_POINTS].
 */
fun voronoiLayer(project: Project, layer: String, name: String): Pair<Project.Layer, Int> {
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
    val kept = points.indices.filter { i -> placed[i]?.let { seen.add(it[0] to it[1]) } == true }
    val sites = kept.map { placed[it]!! }
    val west = sites.minOf { it[0] }
    val east = sites.maxOf { it[0] }
    val south = sites.minOf { it[1] }
    val north = sites.maxOf { it[1] }
    val margin = maxOf(100.0, maxOf(east - west, north - south) / 10)
    val cells = voronoiCells(sites, west - margin, south - margin, east + margin, north + margin)
    fun xy(p: DoubleArray) = buildJsonArray { add(JsonPrimitive(p[0])); add(JsonPrimitive(p[1])) }
    val shapes: List<JsonObject?> = cells.map { cell ->
        if (cell.size < 3) return@map null
        buildJsonObject {
            put("type", "Polygon")
            put("coordinates", JsonArray(listOf(JsonArray(cell.map { xy(it) } + listOf(xy(cell.first()))))))
        }
    }
    val back = Crs.transform(shapes, metric, srs)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val rows = kept.indices.filter { back[it] != null }.map { k -> back[k] to points[kept[k]].properties.filterKeys { it in names } }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, "POLYGON", srs, described, rows, name) to (points.size - rows.size)
}
