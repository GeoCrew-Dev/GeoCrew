package org.geocrew.storage

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.FieldType

/** The most a numbering may start from, either way. */
const val MAX_NUMBER_START = 1_000_000_000L

/**
 * The order of [features] for numbering by field [field]: as numbers when every
 * value is one, else as text (as [inOrder]), from the largest when
 * [descending]; features with the same value in the order they were added, and
 * those with no value last, in the order they were added. With no [field], the
 * order they were added.
 */
fun numberingOrder(features: List<Feature>, field: String?, descending: Boolean): List<Feature> {
    val added = features.sortedBy { it.fid }
    if (field == null) return added
    val values = added.associate { it.fid to splitKey(it.properties[field]) }
    val numbers = values.values.filterNotNull().let { v -> v.isNotEmpty() && v.all { it.toDoubleOrNull() != null } }
    val (valued, empty) = added.partition { values[it.fid] != null }
    val sorted = when {
        numbers && descending -> valued.sortedByDescending { values.getValue(it.fid)!!.toDouble() }
        numbers -> valued.sortedBy { values.getValue(it.fid)!!.toDouble() }
        descending -> valued.sortedByDescending { values.getValue(it.fid) }
        else -> valued.sortedBy { values.getValue(it.fid) }
    }
    return sorted + empty
}

/**
 * Adds to [project] a new layer [name]: a copy of each saved feature of
 * [layer] in the order of [numberingOrder], with its values and a number
 * counting up by 1 from [start] in a field named in [language] (序号 for zh,
 * number for en; numbered when taken). In the layer's CRS. Like an imported
 * layer it is saved at once and not undone. Throws [MissingField] when the
 * layer has no field [field].
 */
fun numberedLayer(project: Project, layer: String, field: String?, descending: Boolean, start: Long, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    require(start in -MAX_NUMBER_START..MAX_NUMBER_START) { "start must be within $MAX_NUMBER_START either way" }
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    if (field != null && store.fields.none { it.name == field }) throw MissingField("$layer has no field $field")

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val number = freeField(if (language == "zh") "序号" else "number", kept)
    val rows = numberingOrder(store.features(), field, descending).mapIndexed { i, f ->
        f.geometry to (f.properties.filterKeys { it in kept } + (number to JsonPrimitive(start + i)))
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", number); put("type", "integer") })
    }.toString()
    return importRows(project, own.geometry ?: "GEOMETRY", srs, described, rows, name)
}
