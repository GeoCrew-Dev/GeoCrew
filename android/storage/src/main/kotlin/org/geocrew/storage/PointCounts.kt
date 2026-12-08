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

private fun xy(e: JsonElement?): DoubleArray? {
    val a = e as? JsonArray ?: return null
    val x = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return null
    val y = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return null
    return doubleArrayOf(x, y)
}

/** The positions of the points of [geometry] (GeoJSON Point or MultiPoint, or a collection of them). */
fun pointsOf(geometry: JsonObject?): List<DoubleArray> {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return emptyList()
    return when (type) {
        "Point" -> listOfNotNull(xy(geometry["coordinates"]))
        "MultiPoint" -> (geometry["coordinates"] as? JsonArray).orEmpty().mapNotNull { xy(it) }
        "GeometryCollection" -> (geometry["geometries"] as? JsonArray).orEmpty().flatMap { pointsOf(it as? JsonObject) }
        else -> emptyList()
    }
}

/** The parts of the areas of [geometry] (GeoJSON), each as its rings. */
private fun partsOf(geometry: JsonObject?): List<List<List<DoubleArray>>> {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return emptyList()
    fun rings(e: JsonElement?) = (e as? JsonArray).orEmpty().map { r -> (r as? JsonArray).orEmpty().mapNotNull { xy(it) } }
    return when (type) {
        "Polygon" -> listOf(rings(geometry["coordinates"]))
        "MultiPolygon" -> (geometry["coordinates"] as? JsonArray).orEmpty().map { rings(it) }
        "GeometryCollection" -> (geometry["geometries"] as? JsonArray).orEmpty().flatMap { partsOf(it as? JsonObject) }
        else -> emptyList()
    }
}

/**
 * Whether [point] (x, y) lies within the area of [geometry] (GeoJSON, in the
 * same coordinates): inside an outer ring and not inside a hole of it, counted
 * by crossings, so a point right on an edge may fall either way.
 */
fun inArea(point: DoubleArray, geometry: JsonObject?): Boolean = partsOf(geometry).any { rings ->
    var inside = false
    for (ring in rings) {
        if (ring.size < 3) continue
        var j = ring.size - 1
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[j]
            if ((a[1] > point[1]) != (b[1] > point[1]) &&
                point[0] < (b[0] - a[0]) * (point[1] - a[1]) / (b[1] - a[1]) + a[0]
            ) {
                inside = !inside
            }
            j = i
        }
    }
    inside
}

/** The name of the field of counts in [language], numbered when [taken] has it. */
fun countField(language: String, taken: Collection<String>): String {
    val base = if (language == "zh") "点数" else "points"
    if (base !in taken) return base
    return generateSequence(2) { it + 1 }.map { "$base$it" }.first { it !in taken }
}

/**
 * Adds to [project] a new layer [name] of areas: each saved area of [layer],
 * with its values and a field of how many saved point features of [points]
 * lie within it (a point feature of more than one point counts once when any
 * of its points does), in the layer's CRS (the points are taken into it).
 * Like an imported layer it is saved at once and not undone. Throws
 * [NotAreas] for a layer that holds no areas, [NotPoints] for a
 * [points] layer that holds no points and [NothingToBuffer] for a layer
 * with no area with a position.
 */
fun countPointsLayer(project: Project, layer: String, points: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val by = project.layers.firstOrNull { it.name == points } ?: throw IllegalArgumentException("there is no layer $points")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val pointSrs = by.srs ?: throw NoCrs("$points does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    if ("POINT" !in by.geometry?.uppercase().orEmpty()) throw NotPoints("$points holds no points")
    val store = project.target(layer).store
    val areas = store.features().filter { it.geometry != null }
    if (areas.isEmpty()) throw NothingToBuffer("$layer has no area with a position")
    val located = Crs.transform(project.target(points).store.features().map { it.geometry }, pointSrs, srs)
        .map { pointsOf(it) }
        .filter { it.isNotEmpty() }
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val count = countField(language, fields.map { it.name })
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", count); put("type", "integer") })
    }.toString()
    val rows = areas.map { f ->
        val n = located.count { ps -> ps.any { inArea(it, f.geometry) } }
        f.geometry to (f.properties.filterKeys { it in kept } + (count to JsonPrimitive(n)))
    }
    return importRows(project, own.geometry ?: "MULTIPOLYGON", srs, described, rows, name)
}
