package org.geocrew.core.project

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import org.geocrew.core.edit.Positions

/**
 * The parts of GeoJSON geometries the analysis tools work on, in whatever
 * coordinates the geometry is in: points, lines, areas as rings, and
 * whether a point lies within an area. A position that is not two finite
 * numbers is skipped.
 */
object Shapes {
    const val POINT = "point"
    const val LINE = "line"
    const val AREA = "area"

    /** One position: x, y. */
    data class Xy(val x: Double, val y: Double)

    /** A box: the smallest and largest x and y. */
    data class Box(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
        fun contains(p: Xy): Boolean = p.x >= minX && p.y >= minY && p.x <= maxX && p.y <= maxY
        fun meets(o: Box): Boolean = o.minX <= maxX && o.maxX >= minX && o.minY <= maxY && o.maxY >= minY
    }

    private fun xy(e: JsonElement?): Xy? {
        val a = e as? JsonArray ?: return null
        val x = (a.getOrNull(0) as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() } ?: return null
        val y = (a.getOrNull(1) as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() } ?: return null
        return Xy(x, y)
    }

    private fun type(g: JsonObject?): String? = (g?.get("type") as? JsonPrimitive)?.contentOrNull

    private fun members(g: JsonObject): List<JsonObject?> = (g["geometries"] as? JsonArray).orEmpty().map { it as? JsonObject }

    /** The points of [geometry]: a Point, a MultiPoint, or those in a collection. */
    fun points(geometry: JsonObject?): List<Xy> = when (type(geometry)) {
        "Point" -> listOfNotNull(xy(geometry!!["coordinates"]))
        "MultiPoint" -> (geometry!!["coordinates"] as? JsonArray).orEmpty().mapNotNull { xy(it) }
        "GeometryCollection" -> members(geometry!!).flatMap { points(it) }
        else -> emptyList()
    }

    /** The lines of [geometry]: a LineString, each of a MultiLineString, or those in a collection. */
    fun lines(geometry: JsonObject?): List<List<Xy>> {
        fun line(e: JsonElement?) = (e as? JsonArray).orEmpty().mapNotNull { xy(it) }
        return when (type(geometry)) {
            "LineString" -> listOf(line(geometry!!["coordinates"]))
            "MultiLineString" -> (geometry!!["coordinates"] as? JsonArray).orEmpty().map { line(it) }
            "GeometryCollection" -> members(geometry!!).flatMap { lines(it) }
            else -> emptyList()
        }.filter { it.isNotEmpty() }
    }

    /** The areas of [geometry], each as its rings, the outer one first and its holes after. */
    fun areas(geometry: JsonObject?): List<List<List<Xy>>> {
        fun rings(e: JsonElement?) = (e as? JsonArray).orEmpty().map { r -> (r as? JsonArray).orEmpty().mapNotNull { xy(it) } }
        return when (type(geometry)) {
            "Polygon" -> listOf(rings(geometry!!["coordinates"]))
            "MultiPolygon" -> (geometry!!["coordinates"] as? JsonArray).orEmpty().map { rings(it) }
            "GeometryCollection" -> members(geometry!!).flatMap { areas(it) }
            else -> emptyList()
        }.filter { it.isNotEmpty() && it[0].isNotEmpty() }.map { rings -> rings.filter { it.isNotEmpty() } }
    }

    /** What [geometry] is, single or multi-part: [POINT], [LINE] or [AREA]; null for none, a collection or anything else. */
    fun kind(geometry: JsonObject?): String? = when (type(geometry)?.removePrefix("Multi")) {
        "Point" -> POINT
        "LineString" -> LINE
        "Polygon" -> AREA
        else -> null
    }

    /**
     * [geometry] in GeoJSON's own types. Of a layer of the kinds that may have curves, as ArcGIS and QGIS make them
     * (MultiSurface, CurvePolygon, MultiCurve, CompoundCurve), GDAL writes a shape of straight sides alone with those
     * names, which GeoJSON does not know: the map would show nothing at all, and no tool finds a line or an area in it.
     * It becomes the MultiPolygon, Polygon, MultiLineString or LineString it is; null when it is nothing GeoJSON has.
     */
    fun straight(geometry: JsonObject?): JsonObject? {
        val t = type(geometry) ?: return null
        val to = CURVED[t] ?: when {
            t != "GeometryCollection" -> return geometry?.takeIf { t in PLAIN }
            // Usual, and left as it is.
            (geometry!!["geometries"] as? JsonArray)?.all { straight(it as? JsonObject) === it } == true -> return geometry
            else -> null
        }
        val parts = (geometry!!["geometries"] as? JsonArray ?: return null).mapNotNull { straight(it as? JsonObject) }
        if (to == null) return JsonObject(geometry + ("geometries" to JsonArray(parts)))
        val part = if (to == "MultiPolygon") "Polygon" else "LineString"
        if (parts.any { type(it) != part }) return null
        val coordinates = parts.mapNotNull { it["coordinates"] as? JsonArray }
        // The pieces of one line follow each other: each starts where the one before it ends.
        val joined = if (to == "LineString") coordinates.reduceOrNull { a, b -> JsonArray(a + if (a.lastOrNull() == b.firstOrNull()) b.drop(1) else b) } ?: JsonArray(emptyList()) else JsonArray(coordinates)
        return JsonObject(geometry - "geometries" + mapOf("type" to JsonPrimitive(to), "coordinates" to joined))
    }

    private val PLAIN = setOf("Point", "MultiPoint", "LineString", "MultiLineString", "Polygon", "MultiPolygon")
    private val CURVED = mapOf("CompoundCurve" to "LineString", "CurvePolygon" to "Polygon", "MultiCurve" to "MultiLineString", "MultiSurface" to "MultiPolygon")

    /** [geometry] as a multi-part one: a Point as a MultiPoint of it, and so for lines and areas; others as they are. */
    fun multi(geometry: JsonObject?): JsonObject? {
        val t = type(geometry)
        if (geometry == null || t !in setOf("Point", "LineString", "Polygon")) return geometry
        return JsonObject(mapOf("type" to JsonPrimitive("Multi$t"), "coordinates" to JsonArray(listOfNotNull(geometry["coordinates"]))))
    }

    /** [geometry] with x and y the other way round, for a file that has the northing first; a height stays as it is. */
    fun swapped(geometry: JsonObject): JsonObject {
        fun turn(e: JsonElement): JsonElement {
            val array = e as? JsonArray ?: return e
            Positions.of(array)?.let { packed -> return JsonArray(packed.movedTo(DoubleArray(packed.size * 2) { if (it % 2 == 0) packed.y(it / 2) else packed.x(it / 2) }, 0)) }
            if (array.firstOrNull() !is JsonPrimitive || array.size < 2) return JsonArray(array.map(::turn))
            return JsonArray(listOf(array[1], array[0]) + array.drop(2))
        }
        return JsonObject(
            geometry.mapValues { (key, value) ->
                when (key) {
                    "coordinates" -> turn(value)
                    "geometries" -> JsonArray((value as? JsonArray).orEmpty().map { swapped(it as JsonObject) })
                    else -> value
                }
            },
        )
    }

    /** The box round [positions]; null for none. */
    fun box(positions: List<Xy>): Box? {
        if (positions.isEmpty()) return null
        return Box(positions.minOf { it.x }, positions.minOf { it.y }, positions.maxOf { it.x }, positions.maxOf { it.y })
    }

    /** The box round every position of [geometry]; null for none. */
    fun box(geometry: JsonObject?): Box? = box(Places.positions(geometry).map { Xy(it.first, it.second) })

    /**
     * Whether [p] lies within the areas of [geometry]: inside an outer ring
     * and in none of its holes, counted by crossings, so a point right on an
     * edge may fall either way. [box], when given, is the areas' box, looked
     * at first, so a point far off is not counted round every ring.
     */
    fun inArea(p: Xy, geometry: JsonObject?, box: Box? = null): Boolean =
        (box == null || box.contains(p)) && inAreas(p, areas(geometry))

    /**
     * [inArea] for areas already read from their geometry ([areas]), so that
     * asking it of many places reads the geometry once.
     */
    fun inAreas(p: Xy, areas: List<List<List<Xy>>>, box: Box? = null): Boolean {
        if (box != null && !box.contains(p)) return false
        return areas.any { rings ->
            var inside = false
            for (ring in rings) {
                if (ring.size < 3) continue
                var j = ring.size - 1
                for (i in ring.indices) {
                    val a = ring[i]
                    val b = ring[j]
                    if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
                    j = i
                }
            }
            inside
        }
    }

    /** [base], or the first of base2, base3 and on that [taken] does not have, whatever the case of its letters. */
    fun freeName(base: String, taken: Collection<String>): String {
        fun free(name: String) = taken.none { it.equals(name, ignoreCase = true) }
        return if (free(base)) base else generateSequence(2) { it + 1 }.map { "$base$it" }.first { free(it) }
    }

    /**
     * The prefix to put before the fields [fields] of another layer joined
     * to one with fields [taken]: [base] and _, or base2_, base3_ and on,
     * the first under which none of [fields] becomes a name [taken] has,
     * whatever the case of its letters, so no field of the layer is written
     * over. 地块_名称 already in the layer makes the area layer's fields
     * 地块2_名称, 地块2_描述.
     */
    fun prefixFor(base: String, fields: Collection<String>, taken: Collection<String>): String {
        fun clear(prefix: String) = fields.none { f -> taken.any { it.equals(prefix + f, ignoreCase = true) } }
        return generateSequence(1) { it + 1 }.map { if (it == 1) "${base}_" else "$base${it}_" }.first { clear(it) }
    }
}
