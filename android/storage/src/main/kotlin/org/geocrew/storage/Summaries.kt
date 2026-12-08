package org.geocrew.storage

import kotlin.math.round
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** [value] as a number: a number, or text that reads as one (12.5, " 3 "); null for anything else, empty text included. */
fun numberOf(value: JsonElement?): Double? {
    val p = value as? JsonPrimitive ?: return null
    val number = if (p.isString) p.contentOrNull?.trim()?.toDoubleOrNull() else p.doubleOrNull
    return number?.takeIf { it.isFinite() }
}

/**
 * The names, in [language], of the fields of a summary of [field]: how many
 * points, then the mean, least, greatest and sum of the field (点数,
 * field_平均, field_最小, field_最大, field_合计 for zh; points, field_mean,
 * field_min, field_max, field_sum for en). One [taken] has, in any case, is
 * numbered.
 */
fun summaryFields(field: String, language: String, taken: Collection<String>): List<String> {
    val wanted = if (language == "zh") {
        listOf("点数", "${field}_平均", "${field}_最小", "${field}_最大", "${field}_合计")
    } else {
        listOf("points", "${field}_mean", "${field}_min", "${field}_max", "${field}_sum")
    }
    val names = taken.toMutableList()
    return wanted.map { freeField(it, names).also { n -> names += n } }
}

/**
 * Adds to [project] a new layer [name] of areas: each saved area of [layer],
 * with its values, how many saved point features of [points] lie within it
 * (a feature of several points once, when any does), and the mean, least,
 * greatest and sum of [field] over those whose value of it is a number (or
 * text that reads as one), in fields named in [language] ([summaryFields]);
 * empty where none has. In the layer's CRS (the points are taken into it).
 * Like an imported layer it is saved at once and not undone. Throws
 * [NotAreas] for a layer of no areas, [NotPoints] for a [points] layer of no
 * points and [NothingToBuffer] for a layer with no area with a position.
 */
fun summaryLayer(project: Project, layer: String, points: String, field: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val by = project.layers.firstOrNull { it.name == points } ?: throw IllegalArgumentException("there is no layer $points")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val pointSrs = by.srs ?: throw NoCrs("$points does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    if ("POINT" !in by.geometry?.uppercase().orEmpty()) throw NotPoints("$points holds no points")
    val pointStore = project.target(points).store
    require(pointStore.fields.any { it.name == field }) { "$points has no field $field" }
    val store = project.target(layer).store
    val areas = store.features().filter { it.geometry != null }
    if (areas.isEmpty()) throw NothingToBuffer("$layer has no area with a position")
    val pointFeatures = pointStore.features()
    val located = Crs.transform(pointFeatures.map { it.geometry }, pointSrs, srs).map { pointsOf(it) }
    val values = pointFeatures.map { numberOf(it.properties[field]) }
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val (count, mean, least, greatest, total) = summaryFields(field, language, kept)
    fun rounded(value: Double): JsonPrimitive = JsonPrimitive(round(value * 1e6) / 1e6)
    val rows = areas.map { f ->
        val inside = located.indices.filter { i -> located[i].any { inArea(it, f.geometry) } }
        val numbers = inside.mapNotNull { values[it] }
        val added: Map<String, JsonElement> = mapOf(
            count to JsonPrimitive(inside.size),
            mean to if (numbers.isEmpty()) JsonNull else rounded(numbers.average()),
            least to if (numbers.isEmpty()) JsonNull else JsonPrimitive(numbers.min()),
            greatest to if (numbers.isEmpty()) JsonNull else JsonPrimitive(numbers.max()),
            total to if (numbers.isEmpty()) JsonNull else rounded(numbers.sum()),
        )
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", count); put("type", "integer") })
        for (n in listOf(mean, least, greatest, total)) add(buildJsonObject { put("name", n); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "MULTIPOLYGON", srs, described, rows, name)
}
