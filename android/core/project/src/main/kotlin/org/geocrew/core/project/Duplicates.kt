package org.geocrew.core.project

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** What makes two features the same for removing duplicates. */
object Duplicates {
    /**
     * [geometry] (GeoJSON) made comparable: its type and its coordinates as
     * numbers, so 1 and 1.0, and 0 and -0, are the same; each ring of an
     * area read from its lowest vertex and the same way round, so an area
     * drawn from another corner or the other way is the same area. A line
     * the other way round is another line (it may run downhill, say). Null
     * for no geometry; a Z that differs makes another shape.
     */
    fun shape(geometry: JsonObject?): Any? {
        geometry ?: return null
        val type = (geometry["type"] as? JsonPrimitive)?.contentOrNull
        if (type == "GeometryCollection") return listOf(type, (geometry["geometries"] as? JsonArray).orEmpty().map { shape(it as? JsonObject) })
        val coordinates = geometry["coordinates"]
        return when (type) {
            "Polygon" -> listOf(type, area(coordinates))
            "MultiPolygon" -> listOf(type, (coordinates as? JsonArray).orEmpty().map { area(it) })
            else -> listOf(type, numbers(coordinates))
        }
    }

    /** [values] made comparable the same way: a number field's 1 and 1.0 are one value; null and missing are one. */
    fun values(values: Map<String, JsonElement>): Map<String, Any?> =
        values.filterValues { it !is JsonNull }.mapValues { (_, v) -> numbers(v) }

    private fun numbers(e: JsonElement?): Any? = when (e) {
        null, JsonNull -> null
        is JsonArray -> e.map { numbers(it) }
        is JsonObject -> e.mapValues { numbers(it.value) }
        is JsonPrimitive -> if (e.isString) e.content else e.doubleOrNull?.let { if (it == 0.0) 0.0 else it } ?: e.content
    }

    private fun area(rings: JsonElement?): List<Any?> = (rings as? JsonArray).orEmpty().map { ring(it) }

    @Suppress("UNCHECKED_CAST")
    private fun ring(e: JsonElement): Any? {
        val points = (numbers(e) as? List<Any?>).orEmpty().map { it as? List<Double?> ?: return numbers(e) }.toMutableList()
        if (points.size > 1 && points.first() == points.last()) points.removeAt(points.size - 1)
        if (points.isEmpty()) return points
        val ways = listOf(points, points.reversed())
        return ways.flatMap { way -> way.indices.map { i -> way.drop(i) + way.take(i) } }.minWith(::compare)
    }

    private fun compare(a: List<List<Double?>>, b: List<List<Double?>>): Int {
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            for (j in 0 until minOf(x.size, y.size)) {
                val c = compareValues(x[j], y[j])
                if (c != 0) return c
            }
            if (x.size != y.size) return x.size - y.size
        }
        return 0
    }
}
