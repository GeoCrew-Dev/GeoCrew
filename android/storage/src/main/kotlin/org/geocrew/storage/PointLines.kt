package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.FieldType

/** A failure: the layer holds no points. */
class NotPoints(message: String) : Exception(message)

/**
 * The order of [features] by the values of field [order]: as numbers when every
 * value is one, else as text; the ones with no value last, in the order they
 * were added. With no [order], the order they were added.
 */
fun inOrder(features: List<Feature>, order: String?): List<Feature> {
    val added = features.sortedBy { it.fid }
    if (order == null) return added
    val values = added.associate { it.fid to splitKey(it.properties[order]) }
    val numbers = values.values.filterNotNull().let { v -> v.isNotEmpty() && v.all { it.toDoubleOrNull() != null } }
    val (valued, empty) = added.partition { values[it.fid] != null }
    val sorted = if (numbers) valued.sortedBy { values.getValue(it.fid)!!.toDouble() } else valued.sortedBy { values.getValue(it.fid) }
    return sorted + empty
}

/** The position of a point, or of a multi-point of one point; null for anything else. */
private fun pointOf(geometry: JsonObject?): JsonArray? {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return null
    val coordinates = geometry["coordinates"] as? JsonArray ?: return null
    val position = when (type) {
        "Point" -> coordinates
        "MultiPoint" -> coordinates.singleOrNull() as? JsonArray ?: return null
        else -> return null
    }
    return position.takeIf { p -> p.size >= 2 && p.take(2).all { (it as? JsonPrimitive)?.doubleOrNull != null } }
}

/**
 * Adds to [project] a new layer [name] of lines: the saved points of [layer]
 * joined in the order of field [order] ([inOrder]; the order they were added
 * when null), one line for each value of field [by] (one for all when null),
 * in the layer's CRS, with the value of [by] and the number of points in a
 * field named in [language] (点数 or points). A value with fewer than two
 * points makes no line. Like an imported layer it is saved at once and not
 * undone. Throws [NotPoints] for a layer that holds no points and
 * [NothingToBuffer] when no line can be made.
 */
fun pointLineLayer(project: Project, layer: String, order: String?, by: String?, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    val store = project.target(layer).store
    for (f in listOfNotNull(order, by)) require(store.fields.any { it.name == f }) { "$layer has no field $f" }
    val group = by?.let { b -> store.fields.single { it.name == b } }
    require(group?.type != FieldType.OTHER) { "$by is not a field GeoCrew can edit" }
    val base = if (language == "zh") "点数" else "points"
    val count = if (by != null && by.equals(base, ignoreCase = true)) "${base}2" else base
    val points = inOrder(store.features(), order).filter { pointOf(it.geometry) != null }
    // The points with no value of [by] make a line of their own.
    val groups = points.groupBy { f -> by?.let { splitKey(f.properties[it]) } }
    val rows = groups.values.filter { it.size >= 2 }.map { members ->
        val line = buildJsonObject {
            put("type", "LineString")
            put("coordinates", buildJsonArray { for (m in members) add(pointOf(m.geometry)!!) })
        }
        val values = buildMap<String, JsonElement> {
            if (by != null) put(by, members.first().properties[by] ?: JsonNull)
            put(count, JsonPrimitive(members.size))
        }
        line to values
    }
    if (rows.isEmpty()) throw NothingToBuffer("$layer has no two points to join")
    val described = buildJsonArray {
        if (group != null) add(buildJsonObject { put("name", group.name); put("type", group.type.name.lowercase()) })
        add(buildJsonObject { put("name", count); put("type", "integer") })
    }.toString()
    return importRows(project, "LINESTRING", srs, described, rows, name)
}
