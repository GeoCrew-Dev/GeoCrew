package org.geocrew.storage

import kotlinx.serialization.json.JsonElement

/** How a field's value is held up against the value typed, in [matches]. */
enum class Compare(val id: String) {
    EQUAL("="),
    NOT_EQUAL("!="),
    LESS("<"),
    AT_MOST("<="),
    MORE(">"),
    AT_LEAST(">="),
    CONTAINS("contains"),
    EMPTY("empty"),
    FILLED("filled"),
    ;

    /** Whether the comparison needs a value typed. */
    val takesValue: Boolean get() = this != EMPTY && this != FILLED

    companion object {
        fun of(id: String): Compare? = entries.firstOrNull { it.id == id }
    }
}

/** A failure: no feature of the layer has a value that matches. */
class NoMatch(message: String) : Exception(message)

/**
 * Whether [value] (a field's value, trimmed; blank is empty) stands in
 * [compare] to [target]: as numbers when both are, else as text (dates
 * written as GeoCrew writes them so go in order). An empty value matches only
 * EMPTY and NOT_EQUAL; CONTAINS takes no heed of case.
 */
fun matches(value: JsonElement?, compare: Compare, target: String?): Boolean {
    val text = splitKey(value)
    val wanted = target?.trim().orEmpty()
    if (compare == Compare.EMPTY) return text == null
    if (compare == Compare.FILLED) return text != null
    if (text == null) return compare == Compare.NOT_EQUAL
    if (compare == Compare.CONTAINS) return text.contains(wanted, ignoreCase = true)
    val a = text.toDoubleOrNull()
    val b = wanted.toDoubleOrNull()
    val order = if (a != null && b != null) a.compareTo(b) else text.compareTo(wanted)
    return when (compare) {
        Compare.EQUAL -> order == 0
        Compare.NOT_EQUAL -> order != 0
        Compare.LESS -> order < 0
        Compare.AT_MOST -> order <= 0
        Compare.MORE -> order > 0
        Compare.AT_LEAST -> order >= 0
        else -> false
    }
}

/**
 * Adds to [project] a copy of [layer] named [name] (numbered when taken) with
 * only the saved features whose [field] [matches] [value] by [compare]: its
 * fields, style and CRS, as [Project.copyLayer]. Saved at once, not undone.
 * Throws [NoMatch] when no feature matches, and adds nothing then.
 */
fun extractLayer(project: Project, layer: String, field: String, compare: Compare, value: String?, name: String): Project.Layer {
    require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
    val store = project.target(layer).store
    require(store.fields.any { it.name == field }) { "$layer has no field $field" }
    require(!compare.takesValue || !value.isNullOrBlank()) { "${compare.id} needs a value" }
    if (store.features().none { matches(it.properties[field], compare, value) }) throw NoMatch("no feature of $layer matches")
    return project.copyLayer(layer, project.freeLayerName(name)) { matches(it.properties[field], compare, value) }
}
