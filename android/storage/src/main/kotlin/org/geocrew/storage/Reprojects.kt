package org.geocrew.storage

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * Adds to [project] a new layer [name] of the saved features of [layer] with
 * their coordinates moved into [srs], with their values and the layer's kind
 * of geometry, such as field points in longitude and latitude made into a
 * Gauss-Krüger zone to hand on. A third coordinate stays as it was. A feature
 * with a position PROJ cannot move is left out; one with no geometry is kept.
 * Like an imported layer it is saved at once and not undone. Gives the layer
 * and how many were left out. Throws [SameCrs] when the layer is already in
 * [srs] as written, and [NothingToBuffer] for a layer with no saved feature.
 */
fun reprojectLayer(project: Project, layer: String, srs: String, name: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val from = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if (Crs.same(from, srs)) throw SameCrs("$layer is already in $srs")
    val store = project.target(layer).store
    val features = store.features()
    if (features.isEmpty()) throw NothingToBuffer("$layer has no saved feature")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val moved = Crs.transform(features.map { it.geometry }, from, srs)
    val rows = features.indices.mapNotNull { i ->
        val f = features[i]
        if (f.geometry != null && moved[i] == null) null else moved[i] to f.properties.filterKeys { it in kept }
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, own.geometry ?: "GEOMETRY", srs, described, rows, name) to (features.size - rows.size)
}

/** A layer is already in the CRS it was to be moved into. */
class SameCrs(message: String) : Exception(message)
