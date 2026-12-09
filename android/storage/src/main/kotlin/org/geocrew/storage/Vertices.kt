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
 * The vertices of the lines and areas of [geometry] (GeoJSON), part after
 * part and ring after ring, each as a GeoJSON position as it was (a third
 * coordinate kept). The point that closes a ring, where it starts again, is
 * left out. Empty for points or no geometry.
 */
fun verticesOf(geometry: JsonObject?): List<JsonArray> {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return emptyList()
    fun position(e: JsonElement?): JsonArray? {
        val a = e as? JsonArray ?: return null
        if ((a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull == null || (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull == null) return null
        return a
    }
    fun line(e: JsonElement?) = (e as? JsonArray).orEmpty().mapNotNull { position(it) }
    fun ring(e: JsonElement?): List<JsonArray> {
        val points = line(e)
        return if (points.size > 1 && points.first() == points.last()) points.dropLast(1) else points
    }
    val coordinates = geometry["coordinates"] as? JsonArray
    return when (type) {
        "LineString" -> line(coordinates)
        "MultiLineString" -> coordinates.orEmpty().flatMap { line(it) }
        "Polygon" -> coordinates.orEmpty().flatMap { ring(it) }
        "MultiPolygon" -> coordinates.orEmpty().flatMap { p -> (p as? JsonArray).orEmpty().flatMap { ring(it) } }
        "GeometryCollection" -> (geometry["geometries"] as? JsonArray).orEmpty().flatMap { verticesOf(it as? JsonObject) }
        else -> emptyList()
    }
}

/** [base], or the first of base2, base3 and on that [taken] does not have, whatever the case of its letters. */
fun freeField(base: String, taken: Collection<String>): String {
    fun free(name: String) = taken.none { it.equals(name, ignoreCase = true) }
    return if (free(base)) base else generateSequence(2) { it + 1 }.map { "$base$it" }.first { free(it) }
}

/**
 * Adds to [project] a new layer [name] of points: each vertex of each saved
 * line or area of [layer] ([verticesOf]), with the feature's values and its
 * place along the feature (1 for the first) in a field named in [language]
 * (折点序号 for zh, vertex for en; numbered when the layer has that field),
 * in the layer's CRS. Like an imported layer it is saved at once and not
 * undone. Throws [OnlyPoints] for a layer of points and [NothingToBuffer] for
 * one with no vertex.
 */
fun vertexLayer(project: Project, layer: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" in own.geometry?.uppercase().orEmpty()) throw OnlyPoints("$layer holds points")
    val store = project.target(layer).store
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val place = freeField(if (language == "zh") "折点序号" else "vertex", kept)
    val rows = store.features().flatMap { f ->
        val values = f.properties.filterKeys { it in kept }
        verticesOf(f.geometry).mapIndexed { i, p ->
            buildJsonObject { put("type", "Point"); put("coordinates", p) } to (values + (place to JsonPrimitive(i + 1)))
        }
    }
    if (rows.isEmpty()) throw NothingToBuffer("$layer has no vertex")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", place); put("type", "integer") })
    }.toString()
    return importRows(project, "POINT", srs, described, rows, name)
}
