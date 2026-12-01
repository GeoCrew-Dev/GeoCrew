package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * One file of a layer of mixed geometry as Shapefile has it, which holds one
 * kind a file: [kind] is POINT, LINESTRING or POLYGON, [geometry] the type
 * its layer is made with (multi-part if any of its features is, with Z if
 * any has heights), and [features] its geometries and properties.
 */
internal data class ShapefilePart(val kind: String, val geometry: String, val features: List<Pair<JsonObject?, JsonObject>>)

/**
 * A mixed layer's features (geometry, properties) split by kind, points,
 * lines then areas, leaving out kinds it has none of. A collection's parts
 * each go with their kind, the feature's values with each. Features with no
 * geometry go in the first file, Shapefile taking a row with no shape; points
 * when there is no other. Single-part geometries in a multi-part file are
 * made multi-part, as Shapefile has points and multipoints apart.
 */
internal fun shapefileParts(features: List<Pair<JsonObject?, JsonObject>>): List<ShapefilePart> {
    val byKind = linkedMapOf<String, MutableList<Pair<JsonObject?, JsonObject>>>(
        "POINT" to mutableListOf(),
        "LINESTRING" to mutableListOf(),
        "POLYGON" to mutableListOf(),
    )
    val unplaced = mutableListOf<JsonObject>()
    for ((geometry, properties) in features) {
        val pieces = pieces(geometry)
        if (pieces.isEmpty()) unplaced += properties
        for (piece in pieces) byKind.getValue(kindOf(piece)).add(piece to properties)
    }
    if (unplaced.isNotEmpty()) {
        val first = byKind.values.firstOrNull { it.isNotEmpty() } ?: byKind.getValue("POINT")
        unplaced.forEach { first.add(null to it) }
    }
    return byKind.filterValues { it.isNotEmpty() }.map { (kind, rows) ->
        val multi = rows.any { (g, _) -> type(g)?.startsWith("Multi") == true }
        val heights = rows.any { (g, _) -> hasHeight(g?.get("coordinates")) }
        val geometry = (if (multi) "MULTI$kind" else kind) + if (heights) " Z" else ""
        val made = if (!multi) rows else rows.map { (g, p) -> (g?.let(::asMulti)) to p }
        ShapefilePart(kind, geometry, made)
    }
}

// The points, lines and areas a geometry is made of: itself, or a collection's parts; none for no geometry.
private fun pieces(g: JsonObject?): List<JsonObject> = when (type(g)) {
    "Point", "MultiPoint", "LineString", "MultiLineString", "Polygon", "MultiPolygon" -> listOf(g!!)
    "GeometryCollection" -> (g!!["geometries"] as? JsonArray).orEmpty().flatMap { pieces(it as? JsonObject) }
    else -> emptyList()
}

private fun kindOf(g: JsonObject): String = when (type(g)?.removePrefix("Multi")) {
    "Point" -> "POINT"
    "LineString" -> "LINESTRING"
    else -> "POLYGON"
}

private fun type(g: JsonObject?): String? = (g?.get("type") as? JsonPrimitive)?.contentOrNull

// A single-part geometry as a multi-part one of one part.
private fun asMulti(g: JsonObject): JsonObject {
    val type = type(g) ?: return g
    if (type.startsWith("Multi")) return g
    return buildJsonObject {
        put("type", "Multi$type")
        put("coordinates", JsonArray(listOfNotNull(g["coordinates"])))
    }
}

// Whether any position in [coordinates] has a third number, a height.
private fun hasHeight(coordinates: JsonElement?): Boolean {
    val array = coordinates as? JsonArray ?: return false
    if (array.firstOrNull() is JsonPrimitive) return array.size >= 3
    return array.any(::hasHeight)
}
