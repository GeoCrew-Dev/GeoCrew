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

/**
 * The edges of the areas of [geometry] (GeoJSON) as one multi-part line: each
 * ring, the holes' too, a part, with its points as they are. Null for what
 * holds no area, or rings of fewer than two points only.
 */
fun boundaryOf(geometry: JsonObject?): JsonObject? {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return null
    val coordinates = geometry["coordinates"] as? JsonArray ?: return null
    val rings = when (type) {
        "Polygon" -> coordinates.mapNotNull { it as? JsonArray }
        "MultiPolygon" -> coordinates.flatMap { p -> (p as? JsonArray).orEmpty().mapNotNull { it as? JsonArray } }
        else -> return null
    }.filter { it.size >= 2 }
    if (rings.isEmpty()) return null
    return buildJsonObject {
        put("type", "MultiLineString")
        put("coordinates", buildJsonArray { for (r in rings) add(r) })
    }
}

/**
 * Adds to [project] a new layer [name] of lines: the edges of each saved area
 * of [layer] ([boundaryOf]), with its values, in the layer's CRS: for drawing
 * contacts from a geological map, or measuring them. Like an imported layer it
 * is saved at once and not undone. Throws [NotAreas] for a layer that holds no
 * areas and [NothingToBuffer] for one with no area with a position.
 */
fun boundaryLayer(project: Project, layer: String, name: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    val store = project.target(layer).store
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val rows = store.features().mapNotNull { f -> boundaryOf(f.geometry)?.let { it to f.properties.filterKeys { k -> k in kept } } }
    if (rows.isEmpty()) throw NothingToBuffer("$layer has no area with a position")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, "MULTILINESTRING", srs, described, rows, name)
}

/** Whether the line through [points] (GeoJSON positions) closes on itself: four points or more, the last where the first is. */
private fun closes(points: JsonArray): Boolean {
    if (points.size < 4) return false
    fun xy(e: JsonElement) = (e as? JsonArray)?.take(2)?.map { (it as? JsonPrimitive)?.doubleOrNull }
    val first = xy(points.first())
    return first != null && null !in first && first == xy(points.last())
}

/**
 * The areas inside the closed lines of [geometry] (GeoJSON): each line that
 * ends where it starts ([closes]) an area of its own, as one multi-part area.
 * Lines that do not close are left out; null when none does.
 */
fun areaInside(geometry: JsonObject?): JsonObject? {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return null
    val coordinates = geometry["coordinates"] as? JsonArray ?: return null
    val lines = when (type) {
        "LineString" -> listOf(coordinates)
        "MultiLineString" -> coordinates.mapNotNull { it as? JsonArray }
        else -> return null
    }.filter { closes(it) }
    if (lines.isEmpty()) return null
    return buildJsonObject {
        put("type", "MultiPolygon")
        put("coordinates", buildJsonArray { for (l in lines) add(buildJsonArray { add(l) }) })
    }
}

/** A failure: no line of the layer ends where it starts. */
class NoClosedLine(message: String) : Exception(message)

/**
 * Adds to [project] a new layer [name] of areas: the area inside each saved
 * line of [layer] that ends where it starts ([areaInside]), with its values,
 * in the layer's CRS; lines that do not close are left out and counted.
 * Like an imported layer it is saved at once and not undone. Gives the layer
 * and how many lines with a position were left out. Throws [NotLines] for a
 * layer that holds no lines, [NothingToBuffer] for one with no line with a
 * position and [NoClosedLine] when no line closes.
 */
fun areaLayer(project: Project, layer: String, name: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("LINE" !in own.geometry?.uppercase().orEmpty()) throw NotLines("$layer holds no lines")
    val store = project.target(layer).store
    val lines = store.features().filter { it.geometry != null }
    if (lines.isEmpty()) throw NothingToBuffer("$layer has no line with a position")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val rows = lines.mapNotNull { f -> areaInside(f.geometry)?.let { it to f.properties.filterKeys { k -> k in kept } } }
    if (rows.isEmpty()) throw NoClosedLine("no line of $layer ends where it starts")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, "MULTIPOLYGON", srs, described, rows, name) to (lines.size - rows.size)
}

/** A failure: the layer holds no lines. */
class NotLines(message: String) : Exception(message)
