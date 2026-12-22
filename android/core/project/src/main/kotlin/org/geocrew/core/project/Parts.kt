package org.geocrew.core.project

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Shapes of many parts taken apart into shapes of one part each. */
object Parts {
    private fun type(g: JsonObject?) = (g?.get("type") as? JsonPrimitive)?.contentOrNull

    private fun shape(type: String, coordinates: JsonArray) = JsonObject(mapOf("type" to JsonPrimitive(type), "coordinates" to coordinates))

    // Whether a part has anything to draw: a point its numbers, a line or an area some position.
    private fun drawn(type: String, coordinates: JsonArray): Boolean = when (type) {
        "Point" -> coordinates.size >= 2
        "LineString" -> coordinates.any { (it as? JsonArray)?.isNotEmpty() == true }
        else -> coordinates.any { ring -> (ring as? JsonArray)?.any { (it as? JsonArray)?.isNotEmpty() == true } == true }
    }

    /**
     * The parts of [geometry], each a shape of its own in the order they are
     * drawn: a MultiPolygon's areas (each with its holes), a MultiLineString's
     * lines, a MultiPoint's points, a collection's members taken apart in
     * turn; a shape of one part as it is. Heights stay. Empty parts are
     * dropped, so an empty or missing shape gives none.
     */
    fun single(geometry: JsonObject?): List<JsonObject> {
        val c = geometry?.get("coordinates") as? JsonArray
        return when (val t = type(geometry)) {
            "Point", "LineString", "Polygon" -> listOfNotNull(c?.takeIf { drawn(t, it) }?.let { geometry })
            "MultiPoint", "MultiLineString", "MultiPolygon" -> {
                val one = t.removePrefix("Multi")
                c.orEmpty().mapNotNull { (it as? JsonArray)?.takeIf { part -> drawn(one, part) }?.let { part -> shape(one, part) } }
            }
            "GeometryCollection" -> (geometry?.get("geometries") as? JsonArray).orEmpty().flatMap { single(it as? JsonObject) }
            else -> emptyList()
        }
    }

    /**
     * What there is of [kind] ([Shapes.kind]) in [geometry]: itself when it is
     * that, else those of a collection's parts that are, as one shape; null
     * when nothing is. What two areas have in common where they only touch is
     * a line or a point, and no part of either.
     */
    fun only(kind: String, geometry: JsonObject?): JsonObject? {
        if (Shapes.kind(geometry) == kind) return geometry
        val parts = single(geometry).filter { Shapes.kind(it) == kind }
        return if (parts.size < 2) parts.firstOrNull() else shape("Multi${type(parts[0])}", JsonArray(parts.map { it.getValue("coordinates") }))
    }

    /** The geometry type (as GeoPackage names it) of a layer of [declared] taken apart: MULTIPOLYGON becomes POLYGON, and so on. */
    fun singleType(declared: String?): String = when (val d = declared?.uppercase().orEmpty()) {
        "MULTIPOINT" -> "POINT"
        "MULTILINESTRING" -> "LINESTRING"
        "MULTIPOLYGON" -> "POLYGON"
        "", "GEOMETRYCOLLECTION" -> "GEOMETRY"
        else -> d
    }
}
