package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Duplicates
import org.geocrew.core.project.LongWork

/** A failure: no feature of a layer repeats one before it. */
class NoDuplicates(message: String) : Exception(message)

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] less
 * each that repeats one before it, the same shape ([Duplicates.shape]) and,
 * with [sameValues], the same values too; the first of each stays, with its
 * values, in the layer's CRS. Features with no shape all stay. The ones not
 * copied are counted (why: duplicate). Refused ([NoDuplicates]) when none
 * repeats.
 */
fun dedupeLayer(project: Project, layer: String, sameValues: Boolean, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val seen = HashSet<Any?>()
    val rows = features.mapNotNull { f ->
        LongWork.check()
        val values: Map<String, JsonElement> = f.properties.filterKeys { it in names }
        val shape = Duplicates.shape(f.geometry)
        val key = if (sameValues) listOf(shape, Duplicates.values(values)) else shape
        if (shape != null && !seen.add(key)) null else f.geometry to values
    }
    val dropped = features.size - rows.size
    if (dropped == 0) throw NoDuplicates("no feature of $layer repeats another")
    return Made(importRows(project, own.geometry ?: "GEOMETRY", srs, fields, rows, name), dropped, ToolResult.DUPLICATE)
}
