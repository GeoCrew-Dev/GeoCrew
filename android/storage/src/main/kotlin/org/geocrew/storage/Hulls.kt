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
import org.geocrew.core.edit.FieldType

/** Every position (x, y) of [geometry] (GeoJSON of any type): points, the vertices of lines and rings. */
fun positionsOf(geometry: JsonObject?): List<DoubleArray> {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return emptyList()
    if (type == "GeometryCollection") return (geometry["geometries"] as? JsonArray).orEmpty().flatMap { positionsOf(it as? JsonObject) }
    val out = ArrayList<DoubleArray>()
    fun collect(e: JsonElement?) {
        val a = e as? JsonArray ?: return
        if (a.firstOrNull() is JsonPrimitive) {
            val x = (a[0] as JsonPrimitive).doubleOrNull ?: return
            val y = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return
            out += doubleArrayOf(x, y)
        } else {
            a.forEach(::collect)
        }
    }
    collect(geometry["coordinates"])
    return out
}

/**
 * The convex hull of [points] (x, y), counter-clockwise from the lowest
 * leftmost point and closed (the last point the first), or null when they
 * do not span an area (fewer than three, or all on one line).
 */
fun convexHull(points: List<DoubleArray>): List<DoubleArray>? {
    val sorted = points.distinctBy { it[0] to it[1] }.sortedWith(compareBy({ it[0] }, { it[1] }))
    if (sorted.size < 3) return null
    // Turns smaller than this, against the spread of the points, are taken for straight on, so points on a line written in
    // decimal degrees (never quite on it in binary) span no area.
    val spread = maxOf(sorted.last()[0] - sorted.first()[0], sorted.maxOf { it[1] } - sorted.minOf { it[1] })
    val straight = 1e-9 * spread * spread
    fun cross(o: DoubleArray, a: DoubleArray, b: DoubleArray) = (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
    fun chain(ps: List<DoubleArray>): List<DoubleArray> {
        val h = ArrayList<DoubleArray>()
        for (p in ps) {
            while (h.size >= 2 && cross(h[h.size - 2], h[h.size - 1], p) <= straight) h.removeAt(h.size - 1)
            h += p
        }
        return h.dropLast(1)
    }
    val hull = chain(sorted) + chain(sorted.reversed())
    if (hull.size < 3) return null
    return hull + listOf(hull.first())
}

/**
 * Adds to [project] a new layer [name] of areas: the convex hull of the saved
 * features of [layer], of all of them, or of those of each value of field
 * [by] (those with no value one more), with the value of [by] and the number
 * of features in a field named in [language] (要素数 for zh, features for
 * en; numbered when [by] has that name), in the layer's CRS, taken in the
 * layer's own coordinates. Features that span no area are left out. Like an
 * imported layer it is saved at once and not undone. Throws
 * [NothingToBuffer] when no hull spans an area.
 */
fun hullLayer(project: Project, layer: String, by: String?, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val group = by?.let { b -> store.fields.singleOrNull { it.name == b } ?: throw IllegalArgumentException("$layer has no field $b") }
    require(group?.type != FieldType.OTHER) { "$by is not a field GeoCrew can edit" }
    val count = freeField(if (language == "zh") "要素数" else "features", listOfNotNull(by))
    val located = store.features().filter { positionsOf(it.geometry).isNotEmpty() }
    val rows = located.groupBy { f -> by?.let { splitKey(f.properties[it]) } }.values.mapNotNull { members ->
        val hull = convexHull(members.flatMap { positionsOf(it.geometry) }) ?: return@mapNotNull null
        val area = buildJsonObject {
            put("type", "Polygon")
            put(
                "coordinates",
                buildJsonArray {
                    add(buildJsonArray { for (p in hull) add(buildJsonArray { add(JsonPrimitive(p[0])); add(JsonPrimitive(p[1])) }) })
                },
            )
        }
        val values = buildMap<String, JsonElement> {
            if (by != null) put(by, members.first().properties[by] ?: JsonNull)
            put(count, JsonPrimitive(members.size))
        }
        area to values
    }
    if (rows.isEmpty()) throw NothingToBuffer("the features of $layer span no area")
    val described = buildJsonArray {
        if (group != null) add(buildJsonObject { put("name", group.name); put("type", group.type.name.lowercase()) })
        add(buildJsonObject { put("name", count); put("type", "integer") })
    }.toString()
    return importRows(project, "POLYGON", srs, described, rows, name)
}
