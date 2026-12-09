package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * The values of features to join on, for finding the first that matches a
 * value: two values match when both are text and the same once trimmed, or
 * when either is a number (not text) and both read as the same number, so
 * that 1 matches "1" and " 1.0 " but "001" (text) does not match "1" (text).
 * Empty text and anything else match nothing.
 */
class JoinIndex(values: List<JsonElement?>) {
    private val texts = HashMap<String, Int>()
    private val textNumbers = HashMap<Double, Int>()
    private val numbers = HashMap<Double, Int>()

    init {
        values.forEachIndexed { i, v ->
            val p = v as? JsonPrimitive ?: return@forEachIndexed
            if (p.isString) {
                p.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { texts.putIfAbsent(it, i) }
                numberOf(p)?.let { textNumbers.putIfAbsent(it + 0.0, i) }
            } else {
                numberOf(p)?.let { numbers.putIfAbsent(it + 0.0, i) }
            }
        }
    }

    /** Where in the values the first that matches [value] is; null for none. */
    fun first(value: JsonElement?): Int? {
        val p = value as? JsonPrimitive ?: return null
        val number = numberOf(p)?.let { it + 0.0 }
        val found = if (p.isString) {
            listOfNotNull(p.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { texts[it] }, number?.let { numbers[it] })
        } else {
            listOfNotNull(number?.let { numbers[it] }, number?.let { textNumbers[it] })
        }
        return found.minOrNull()
    }
}

/**
 * Adds to [project] a new layer [name]: a copy of each saved feature of
 * [layer], with its values and those of the first saved feature of [other]
 * (in its order) whose [otherField] matches its [field] ([JoinIndex]),
 * each field of [other] but [otherField] named with [other]'s name
 * and _ in front (numbered when taken), empty for a feature with no match.
 * The geometry of [other] is not used, so it may be any layer, such as a
 * table of assay results imported with points. In the layer's CRS. Like an
 * imported layer it is saved at once and not undone. With [matchedOnly] a
 * feature with no match is left out of the new layer instead. Gives the layer
 * and how many features found no match. Throws [MissingField] when either
 * layer lacks its field, and [NoMatch] when [matchedOnly] would leave nothing.
 */
fun fieldJoinLayer(
    project: Project,
    layer: String,
    field: String,
    other: String,
    otherField: String,
    name: String,
    matchedOnly: Boolean = false,
): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    require(project.layers.any { it.name == other }) { "there is no layer $other" }
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val otherStore = project.target(other).store
    if (store.fields.none { it.name == field }) throw MissingField("$layer has no field $field")
    if (otherStore.fields.none { it.name == otherField }) throw MissingField("$other has no field $otherField")

    val others = otherStore.features()
    val index = JoinIndex(others.map { it.properties[otherField] })

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val joined = otherStore.fields.filter { it.type != FieldType.OTHER && it.name != otherField }
    val used = kept.toMutableSet()
    val named = joined.map { j -> freeField("${other}_${j.name}", used).also { used += it } }
    var leftOut = 0
    val rows = store.features().mapNotNull { f ->
        val match = index.first(f.properties[field])?.let { others[it].properties }
        if (match == null) leftOut++
        if (match == null && matchedOnly) return@mapNotNull null
        val added = joined.indices.associate { i -> named[i] to (match?.get(joined[i].name) ?: JsonNull) }
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    if (matchedOnly && rows.isEmpty()) throw NoMatch("no feature of $layer matches $other")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        joined.forEachIndexed { i, j -> add(buildJsonObject { put("name", named[i]); put("type", j.type.name.lowercase()) }) }
    }.toString()
    return importRows(project, own.geometry ?: "GEOMETRY", srs, described, rows, name) to leftOut
}

/** Thrown when joining only the features that match would leave none. */
class NoMatch(message: String) : Exception(message)
