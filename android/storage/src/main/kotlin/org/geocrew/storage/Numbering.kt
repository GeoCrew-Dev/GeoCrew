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

/** The most characters a prefix of [numberedLayer] may have. */
const val MAX_NUMBER_PREFIX = 20

/**
 * The labels for [count] numbers counting up by 1 from [start] (0 or more):
 * [prefix] and the number with zeros in front to three digits, or as many
 * as the largest has, such as D001 to D009, or D0998 to D1002, as the
 * points the app names itself (D001 and on).
 */
fun numberLabels(prefix: String, start: Long, count: Int): List<String> {
    require(start >= 0) { "a label's number is 0 or more" }
    val width = maxOf(3, (start + count - 1).coerceAtLeast(start).toString().length)
    return (0 until count).map { prefix + (start + it).toString().padStart(width, '0') }
}

/**
 * Adds to [project] a new layer [name]: a copy of each saved feature of
 * [layer] in the order of [numberingOrder], with its values and a number
 * counting up by 1 from [start] in a field named in [language] (序号 for zh,
 * number for en; numbered when taken), or with [prefix] (not empty, start 0
 * or more) its [numberLabels] as text in a field 编号 (label for en). In the
 * layer's CRS. Like an imported layer it is saved at once and not undone.
 * Throws [MissingField] when the layer has no field [field].
 */
fun numberedLayer(
    project: Project,
    layer: String,
    field: String?,
    descending: Boolean,
    start: Long,
    name: String,
    language: String,
    prefix: String? = null,
): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    require(start in -MAX_NUMBER_START..MAX_NUMBER_START) { "start must be within $MAX_NUMBER_START either way" }
    require(prefix == null || prefix.isNotEmpty() && prefix.length <= MAX_NUMBER_PREFIX && start >= 0) {
        "a prefix has 1 to $MAX_NUMBER_PREFIX characters and its numbers start at 0 or more"
    }
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    if (field != null && store.fields.none { it.name == field }) throw MissingField("$layer has no field $field")

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val zh = language == "zh"
    val number = freeField(if (prefix != null) (if (zh) "编号" else "label") else if (zh) "序号" else "number", kept)
    val ordered = numberingOrder(store.features(), field, descending)
    val labels = prefix?.let { numberLabels(it, start, ordered.size) }
    val rows = ordered.mapIndexed { i, f ->
        val value = labels?.let { JsonPrimitive(it[i]) } ?: JsonPrimitive(start + i)
        f.geometry to (f.properties.filterKeys { it in kept } + (number to value))
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", number); put("type", if (prefix != null) "string" else "integer") })
    }.toString()
    return importRows(project, own.geometry ?: "GEOMETRY", srs, described, rows, name)
}
