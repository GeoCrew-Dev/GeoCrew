package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * The names of the fields that count each of [keys] (values of [field], null
 * for no value): [field], _ and the value on one line, or "空值" (in
 * [language] en, "no value") for none; numbered against [taken] and each other.
 */
fun countByFields(field: String, keys: List<String?>, language: String, taken: Collection<String>): List<String> {
    val none = if (language == "en") "no value" else "空值"
    val used = taken.toMutableSet()
    return keys.map { key -> freeField("${field}_${(key ?: none).replace(Regex("\\s+"), " ")}", used).also { used += it } }
}

/**
 * Adds to [project] a new layer [name] of areas: each saved area of [layer],
 * with its values and, for each value of field [field] of the saved point
 * features of [points] (those with no value one more), a field of how many of
 * them with that value lie within it (a feature of several points counts once
 * when any of them does), named by [countByFields], in the order of the values,
 * in the layer's CRS (the points are taken into it). Like an imported layer
 * it is saved at once and not undone. Throws [NotAreas] for a layer that
 * holds no areas, [NotPoints] for a [points] layer that holds no points,
 * [MissingField] when [points] lacks [field], [NothingToBuffer] for a layer
 * with no area with a position or no point, and [TooManyValues] for more
 * than [MAX_SPLIT] values.
 */
fun countByLayer(project: Project, layer: String, points: String, field: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val by = project.layers.firstOrNull { it.name == points } ?: throw IllegalArgumentException("there is no layer $points")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val pointSrs = by.srs ?: throw NoCrs("$points does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    if ("POINT" !in by.geometry?.uppercase().orEmpty()) throw NotPoints("$points holds no points")
    val pointStore = project.target(points).store
    if (pointStore.fields.none { it.name == field }) throw MissingField("$points has no field $field")
    val store = project.target(layer).store
    val areas = store.features().filter { it.geometry != null }
    if (areas.isEmpty()) throw NothingToBuffer("$layer has no area with a position")
    val features = pointStore.features()
    val placed = Crs.transform(features.map { it.geometry }, pointSrs, srs).map { pointsOf(it) }
    val located = features.indices.filter { placed[it].isNotEmpty() }
    if (located.isEmpty()) throw NothingToBuffer("$points has no point with a position")
    val keyOf = located.associateWith { splitKey(features[it].properties[field]) }
    val keys = keyOf.values.distinct().sortedWith(compareBy<String?> { it == null }.thenBy { it })
    if (keys.size > MAX_SPLIT) throw TooManyValues("$field has ${keys.size} values, more than $MAX_SPLIT")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val counts = countByFields(field, keys, language, kept)
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        for (c in counts) add(buildJsonObject { put("name", c); put("type", "integer") })
    }.toString()
    val rows = areas.map { f ->
        val inside = located.filter { i -> placed[i].any { inArea(it, f.geometry) } }.groupingBy { keyOf[it] }.eachCount()
        val added: Map<String, JsonElement> = keys.indices.associate { k -> counts[k] to JsonPrimitive(inside[keys[k]] ?: 0) }
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    return importRows(project, own.geometry ?: "MULTIPOLYGON", srs, described, rows, name)
}
