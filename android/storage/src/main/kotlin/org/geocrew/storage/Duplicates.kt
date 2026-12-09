package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * What [geometry] (GeoJSON) is, made comparable: its type and its
 * coordinates as numbers, so the same shape written 1 or 1.0 is the same.
 * Null for no geometry.
 */
fun shapeOf(geometry: JsonObject?): Any? {
    geometry ?: return null
    fun of(e: JsonElement?): Any? = when (e) {
        null -> null
        is JsonArray -> e.map { of(it) }
        is JsonObject -> e.mapValues { of(it.value) }
        is JsonPrimitive -> if (e.isString) e.content else e.doubleOrNull ?: e.content
    }
    return of(geometry)
}

/**
 * Adds to [project] a new layer [name] of the saved features of [layer] less
 * the ones that repeat one before them: the same shape ([shapeOf]) and the
 * same values, or with [shapeOnly] the same shape whatever the values.
 * Features with no geometry are all kept. With their values, in the layer's
 * CRS and kind of geometry. Like an imported layer it is saved at once and
 * not undone. Gives the layer and how many were left out. Throws
 * [NothingToBuffer] for a layer with no saved feature and [NoDuplicates] when
 * none repeats.
 */
fun dedupeLayer(project: Project, layer: String, shapeOnly: Boolean, name: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val features = store.features()
    if (features.isEmpty()) throw NothingToBuffer("$layer has no saved feature")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val seen = HashSet<Any?>()
    val rows = features.mapNotNull { f ->
        val values = f.properties.filterKeys { it in kept }
        val shape = shapeOf(f.geometry)
        val key = if (shapeOnly) shape else listOf(shape, values)
        if (shape != null && !seen.add(key)) null else f.geometry to values
    }
    if (rows.size == features.size) throw NoDuplicates("no feature of $layer repeats another")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, own.geometry ?: "GEOMETRY", srs, described, rows, name) to (features.size - rows.size)
}

/** No feature of a layer repeats another. */
class NoDuplicates(message: String) : Exception(message)
