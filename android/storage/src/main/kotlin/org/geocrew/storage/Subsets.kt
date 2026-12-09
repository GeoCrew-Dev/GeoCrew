package org.geocrew.storage

import kotlin.random.Random
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The most features [randomSubsetLayer] takes. */
const val MAX_SUBSET = 10_000

/**
 * Which of [size] features to take, at random, [count] of them (all when
 * there are no more), in the order they come; the same [seed] takes the
 * same ones.
 */
fun pickAtRandom(size: Int, count: Int, seed: Long?): List<Int> {
    val random = seed?.let { Random(it) } ?: Random.Default
    return (0 until size).shuffled(random).take(count).sorted()
}

/**
 * Adds to [project] a new layer [name]: [count] (1 to [MAX_SUBSET]) of the
 * saved features of [layer] taken at random, such as a share of the samples
 * to check again, all of them when it has no more, with their values, in
 * the order they were added, in the layer's CRS. The same [seed] takes the
 * same ones. Like an imported layer it is saved at once and not undone.
 * With [by], [count] are taken from the features of each value of that field
 * on their own (no value is one more), such as a few samples of each rock.
 * Gives the layer and how many it took. Throws [NothingToBuffer] for a
 * layer with no saved feature and [MissingField] when it lacks the field [by].
 */
fun randomSubsetLayer(project: Project, layer: String, count: Int, seed: Long?, name: String, by: String? = null): Pair<Project.Layer, Int> {
    require(count in 1..MAX_SUBSET) { "count must be 1 to $MAX_SUBSET" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val features = store.features()
    if (features.isEmpty()) throw NothingToBuffer("$layer has no saved feature")
    if (by != null && store.fields.none { it.name == by }) throw MissingField("$layer has no field $by")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val picked = if (by == null) {
        pickAtRandom(features.size, count, seed)
    } else {
        val random = seed?.let { Random(it) } ?: Random.Default
        features.indices.groupBy { splitKey(features[it].properties[by]) }.values.flatMap { it.shuffled(random).take(count) }.sorted()
    }
    val rows = picked.map { i -> features[i].geometry to features[i].properties.filterKeys { it in kept } }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, own.geometry ?: "GEOMETRY", srs, described, rows, name) to rows.size
}
