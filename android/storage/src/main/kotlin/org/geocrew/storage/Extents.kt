package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * The box around every position in [geometries] (GeoJSON): west, south, east,
 * north in their own coordinates; null with no position at all.
 */
fun boxOf(geometries: List<JsonObject?>): List<Double>? {
    var west = Double.POSITIVE_INFINITY
    var east = Double.NEGATIVE_INFINITY
    var south = Double.POSITIVE_INFINITY
    var north = Double.NEGATIVE_INFINITY
    fun walk(element: JsonElement?) {
        val array = element as? JsonArray ?: return
        val x = (array.getOrNull(0) as? JsonPrimitive)?.doubleOrNull
        val y = (array.getOrNull(1) as? JsonPrimitive)?.doubleOrNull
        if (x != null && y != null) {
            if (!x.isFinite() || !y.isFinite()) return
            west = minOf(west, x)
            east = maxOf(east, x)
            south = minOf(south, y)
            north = maxOf(north, y)
        } else {
            array.forEach(::walk)
        }
    }
    fun geometry(g: JsonObject?) {
        walk(g?.get("coordinates"))
        (g?.get("geometries") as? JsonArray)?.forEach { geometry(it as? JsonObject) }
    }
    geometries.forEach(::geometry)
    return if (west.isFinite()) listOf(west, south, east, north) else null
}
