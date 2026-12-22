package org.geocrew.storage

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Parts
import org.geocrew.core.project.Places

/** The most layers [splitByFieldLayers] makes. */
const val MAX_SPLIT_LAYERS = 100

/** A failure: splitting would make more than [MAX_SPLIT_LAYERS] layers. */
class TooManyLayers(val layers: Int) : Exception("$layers values, more than $MAX_SPLIT_LAYERS layers")

/**
 * Adds to [project] a new layer [name] with each part of each saved feature
 * of [layer] as a feature of its own ([Parts.single]), with its feature's
 * values: an area of several pieces becomes that many areas, each keeping
 * its holes. Features with no position are left out and counted.
 */
fun singlePartsLayer(project: Project, layer: String, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val rows = features.flatMap { f ->
        LongWork.check()
        val values = f.properties.filterKeys { it in names }
        Parts.single(f.geometry).filter { Places.positions(it).isNotEmpty() }.map { it to values }
    }
    if (rows.isEmpty()) throw NothingToMeasure("$layer has no feature with a position")
    val added = importRows(project, Parts.singleType(own.geometry), srs, fields, rows, name)
    val leftOut = features.count { f -> Parts.single(f.geometry).none { Places.positions(it).isNotEmpty() } }
    return Made(added, leftOut, if (leftOut > 0) ToolResult.EMPTY else null)
}

/**
 * Adds to [project] one new layer for each value of [field] among the saved
 * features of [layer], each named [prefix], an underscore and the value,
 * with the features of that value as they are (features with no position
 * too) and all the layer's fields. Values are told apart as written, so 3
 * and 3.0 of a text field are two. Features with no value or an empty one
 * are left out and counted. Refused ([MissingField]) for a field the layer
 * does not have and ([TooManyLayers]) for more than [MAX_SPLIT_LAYERS]
 * values; nothing is added then.
 */
fun splitByFieldLayers(project: Project, layer: String, field: String, prefix: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    if (store.fields.none { it.name == field }) throw MissingField("$layer has no field $field")
    val features = savedFeatures(project, layer)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    fun valueOf(f: Feature): String? = (f.properties[field] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.takeIf { it.isNotBlank() }
    // In the order the values first come.
    val groups = LinkedHashMap<String, MutableList<Feature>>()
    for (f in features) valueOf(f)?.let { groups.getOrPut(it) { ArrayList() } += f }
    if (groups.isEmpty()) throw NothingToMeasure("$layer has no feature with a value in $field", AnalysisActions.NO_VALUES)
    if (groups.size > MAX_SPLIT_LAYERS) throw TooManyLayers(groups.size)
    val made = groups.map { (value, members) ->
        importRows(project, own.geometry?.uppercase() ?: "GEOMETRY", srs, fields, members.map { it.geometry to it.properties.filterKeys { k -> k in names } }, "${prefix}_$value")
    }
    val leftOut = features.size - groups.values.sumOf { it.size }
    return Made(made.first(), leftOut, if (leftOut > 0) ToolResult.BLANK else null, more = made.drop(1))
}
