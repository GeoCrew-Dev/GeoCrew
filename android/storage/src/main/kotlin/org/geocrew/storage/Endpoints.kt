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
 * The ends of the lines of [geometry] (GeoJSON), part after part: the first
 * and the last position of each line of two positions or more, each as a
 * GeoJSON position as it was (a third coordinate kept), with true for a
 * start. Empty for no lines.
 */
fun endsOf(geometry: JsonObject?): List<Pair<JsonArray, Boolean>> {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return emptyList()
    fun position(e: JsonElement?): JsonArray? {
        val a = e as? JsonArray ?: return null
        if ((a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull == null || (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull == null) return null
        return a
    }
    fun line(e: JsonElement?): List<Pair<JsonArray, Boolean>> {
        val points = (e as? JsonArray).orEmpty().mapNotNull { position(it) }
        return if (points.size < 2) emptyList() else listOf(points.first() to true, points.last() to false)
    }
    val coordinates = geometry["coordinates"] as? JsonArray
    return when (type) {
        "LineString" -> line(coordinates)
        "MultiLineString" -> coordinates.orEmpty().flatMap { line(it) }
        "GeometryCollection" -> (geometry["geometries"] as? JsonArray).orEmpty().flatMap { endsOf(it as? JsonObject) }
        else -> emptyList()
    }
}

/**
 * Adds to [project] a new layer [name] of points: the start and the end of
 * each saved line of [layer] ([endsOf]), with the line's values and which
 * end it is in a field named in [language] (端点 holding 起点 or 终点 for
 * zh, end holding start or end for en; numbered when taken), in the layer's
 * CRS. Like an imported layer it is saved at once and not undone. Throws
 * [NotLines] for a layer that holds no lines and [NothingToBuffer] for one
 * with no line with two positions or more.
 */
fun endpointsLayer(project: Project, layer: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("LINE" !in own.geometry?.uppercase().orEmpty()) throw NotLines("$layer holds no lines")
    val store = project.target(layer).store
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val zh = language == "zh"
    val which = freeField(if (zh) "端点" else "end", kept)
    val rows = store.features().flatMap { f ->
        endsOf(f.geometry).map { (position, start) ->
            val point = buildJsonObject {
                put("type", "Point")
                put("coordinates", position)
            }
            val label = if (start) (if (zh) "起点" else "start") else (if (zh) "终点" else "end")
            point to (f.properties.filterKeys { it in kept } + (which to JsonPrimitive(label)))
        }
    }
    if (rows.isEmpty()) throw NothingToBuffer("$layer has no line of two points or more")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", which); put("type", "string") })
    }.toString()
    return importRows(project, "POINT", srs, described, rows, name)
}
