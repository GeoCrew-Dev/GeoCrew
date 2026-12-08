package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.project.ProjectFormat

/** The most layers one split makes. */
const val MAX_SPLIT = 50

/** A field with more values than a split makes layers for ([MAX_SPLIT]). */
class TooManyValues(message: String) : IllegalArgumentException(message)

/** The value a split groups a feature by: the text of [value], or null when there is none or it is blank. */
fun splitKey(value: JsonElement?): String? = (value as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

/**
 * The name of the layer of [layer]'s features whose value is [key]: the
 * layer's name, _ and the value on one line (or [none] when there is no value),
 * cut to a layer name's length.
 */
fun splitName(layer: String, key: String?, none: String): String {
    val value = (key ?: none).replace(Regex("\\s+"), " ")
    return "${layer}_$value".take(ProjectFormat.MAX_NAME).trim()
}

/**
 * Adds to [project] a layer for each value of [field] in the saved features
 * of [layer], each made like the layer (as [Project.copyLayer]) with the
 * features of that value, named by [splitName] (numbered when taken); the
 * features with no value go in one layer too, named with "空值" or, in
 * [language] en, "no value". The layers come in the order of their values,
 * the first on top. Gives their names. Throws [NothingToBuffer] for a layer
 * with no feature and [TooManyValues] for more than [MAX_SPLIT] values, adding
 * nothing; one that fails halfway takes back what it added. Saved at once,
 * not undone.
 */
fun splitLayer(project: Project, layer: String, field: String, language: String): List<String> {
    require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
    val store = project.target(layer).store
    require(store.fields.any { it.name == field }) { "$layer has no field $field" }
    val features = store.features()
    if (features.isEmpty()) throw NothingToBuffer("$layer has no feature")
    val keys = features.map { splitKey(it.properties[field]) }.distinct()
        .sortedWith(compareBy<String?> { it == null }.thenBy { it })
    if (keys.size > MAX_SPLIT) throw TooManyValues("$field has ${keys.size} values, more than $MAX_SPLIT")
    val none = if (language == "en") "no value" else "空值"
    val made = mutableListOf<String>()
    try {
        // Each new layer goes on top: the last value first, so the first ends up on top.
        for (key in keys.reversed()) {
            val name = project.freeLayerName(splitName(layer, key, none))
            project.copyLayer(layer, name) { splitKey(it.properties[field]) == key }
            made += name
        }
    } catch (e: Exception) {
        for (name in made) runCatching { project.deleteLayer(name) }
        throw e
    }
    return made.reversed()
}
