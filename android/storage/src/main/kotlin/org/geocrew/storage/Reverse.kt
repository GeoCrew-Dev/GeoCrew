package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.edit.FieldType

/**
 * [geometry] (GeoJSON) with its lines running the other way: a line's
 * positions from its end to its start, and a multi-line's lines last first,
 * each turned, so that it is walked back from where it ended. Anything else
 * stays as it is.
 */
fun reversedLines(geometry: JsonObject?): JsonObject? {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return geometry
    fun turned(e: Any?) = JsonArray((e as? JsonArray).orEmpty().reversed())
    return when (type) {
        "LineString" -> JsonObject(geometry + ("coordinates" to turned(geometry["coordinates"])))
        "MultiLineString" -> JsonObject(
            geometry + ("coordinates" to JsonArray((geometry["coordinates"] as? JsonArray).orEmpty().reversed().map { turned(it) })),
        )
        "GeometryCollection" -> JsonObject(
            geometry + ("geometries" to JsonArray((geometry["geometries"] as? JsonArray).orEmpty().reversed().map { reversedLines(it as? JsonObject) ?: it })),
        )
        else -> geometry
    }
}

/**
 * Adds to [project] a new layer [name] of the saved lines of [layer], each
 * running the other way ([reversedLines]), with their values, in the layer's
 * CRS. Like an imported layer it is saved at once and not undone. Throws
 * [NotLines] for a layer that holds no lines and [NothingToBuffer] for one
 * with no line with a position.
 */
fun reverseLayer(project: Project, layer: String, name: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("LINE" !in own.geometry?.uppercase().orEmpty()) throw NotLines("$layer holds no lines")
    val store = project.target(layer).store
    val lines = store.features().filter { it.geometry != null }
    if (lines.isEmpty()) throw NothingToBuffer("$layer has no line with a position")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val rows = lines.map { f -> reversedLines(f.geometry) to f.properties.filterKeys { it in kept } }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", JsonPrimitive(f.name)); put("type", JsonPrimitive(f.type.name.lowercase())) })
    }.toString()
    return importRows(project, own.geometry ?: "LINESTRING", srs, described, rows, name)
}
