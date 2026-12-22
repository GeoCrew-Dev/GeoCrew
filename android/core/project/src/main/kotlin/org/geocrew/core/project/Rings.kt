package org.geocrew.core.project

import kotlin.math.abs
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Areas turned into their edges as lines, and closed lines back into areas,
 * positions copied as they are (a height kept), so that an area turned into
 * lines and back is the area it was, holes still holes.
 */
object Rings {
    private fun type(g: JsonObject?) = (g?.get("type") as? JsonPrimitive)?.contentOrNull

    private fun xy(e: JsonElement?): Pair<Double, Double>? {
        val a = e as? JsonArray ?: return null
        if (a.size < 2) return null
        val x = (a[0] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: return null
        val y = (a[1] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: return null
        return (x to y).takeIf { x.isFinite() && y.isFinite() }
    }

    private fun ringsOf(g: JsonObject?): List<JsonArray> = when (type(g)) {
        "Polygon" -> (g!!["coordinates"] as? JsonArray).orEmpty().mapNotNull { it as? JsonArray }
        "MultiPolygon" -> (g!!["coordinates"] as? JsonArray).orEmpty().flatMap { a -> (a as? JsonArray).orEmpty().mapNotNull { it as? JsonArray } }
        "GeometryCollection" -> (g!!["geometries"] as? JsonArray).orEmpty().flatMap { ringsOf(it as? JsonObject) }
        else -> emptyList()
    }

    private fun linesOf(g: JsonObject?): List<JsonArray> = when (type(g)) {
        "LineString" -> listOfNotNull(g!!["coordinates"] as? JsonArray)
        "MultiLineString" -> (g!!["coordinates"] as? JsonArray).orEmpty().mapNotNull { it as? JsonArray }
        "GeometryCollection" -> (g!!["geometries"] as? JsonArray).orEmpty().flatMap { linesOf(it as? JsonObject) }
        else -> emptyList()
    }

    /**
     * Every ring of the areas of [geometry] as a line, outer rings and holes
     * alike, as one MultiLineString; null when it has no ring.
     */
    fun edges(geometry: JsonObject?): JsonObject? {
        val rings = ringsOf(geometry).filter { it.isNotEmpty() }
        if (rings.isEmpty()) return null
        return JsonObject(mapOf("type" to JsonPrimitive("MultiLineString"), "coordinates" to JsonArray(rings)))
    }

    /** What [areas] made of the lines of a feature: the areas (null for none) and how many lines were not closed. */
    data class Made(val geometry: JsonObject?, val open: Int)

    // Twice the signed area of a ring of plain positions.
    private fun twiceArea(ring: List<Pair<Double, Double>>): Double {
        var sum = 0.0
        val o = ring.first()
        for (i in 0 until ring.size - 1) {
            sum += (ring[i].first - o.first) * (ring[i + 1].second - o.second) - (ring[i + 1].first - o.first) * (ring[i].second - o.second)
        }
        return sum
    }

    // Whether p is inside ring, by crossings.
    private fun inside(p: Pair<Double, Double>, ring: List<Pair<Double, Double>>): Boolean {
        var inside = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[j]
            if ((a.second > p.second) != (b.second > p.second) &&
                p.first < (b.first - a.first) * (p.second - a.second) / (b.second - a.second) + a.first
            ) inside = !inside
            j = i
        }
        return inside
    }

    /**
     * The closed lines of [geometry] (last position its first, at least four
     * positions, some area) as areas: a ring that lies inside another is a
     * hole in it, and one inside that hole an area of its own again, so the
     * [edges] of an area come back as that area. Whether a ring lies inside
     * another is told by a place inside it ([Centres.inside]), not by one on
     * it, which two rings side by side may share. Lines that are not closed
     * are counted in [Made.open]; a closed line of no area is left out
     * without counting.
     */
    fun areas(geometry: JsonObject?): Made {
        val lines = linesOf(geometry)
        var open = 0
        val rings = ArrayList<Pair<JsonArray, List<Pair<Double, Double>>>>()
        for (line in lines) {
            val points = line.map { xy(it) ?: return@map null }
            if (points.any { it == null } || points.size < 4 || points.first() != points.last()) {
                open++
                continue
            }
            val plain = points.filterNotNull()
            if (twiceArea(plain) == 0.0) continue
            rings += line to plain
        }
        if (rings.isEmpty()) return Made(null, open)
        // Largest first, so each ring's containers come before it.
        val order = rings.sortedByDescending { abs(twiceArea(it.second)) }
        val depth = IntArray(order.size)
        val parent = IntArray(order.size) { -1 }
        for (i in order.indices) {
            val ring = order[i].second
            val probe = Centres.inside(listOf(listOf(ring.map { (x, y) -> Shapes.Xy(x, y) })))?.let { it.x to it.y } ?: ring[0]
            for (k in 0 until i) {
                if (inside(probe, order[k].second) && (parent[i] == -1 || depth[k] >= depth[parent[i]])) parent[i] = k
            }
            depth[i] = if (parent[i] == -1) 0 else depth[parent[i]] + 1
        }
        val polygons = ArrayList<MutableList<JsonElement>>()
        val index = IntArray(order.size) { -1 }
        for (i in order.indices) {
            if (depth[i] % 2 == 0) {
                index[i] = polygons.size
                polygons.add(mutableListOf<JsonElement>(order[i].first))
            } else {
                polygons[index[parent[i]]].add(order[i].first)
            }
        }
        val made = if (polygons.size == 1) {
            JsonObject(mapOf("type" to JsonPrimitive("Polygon"), "coordinates" to JsonArray(polygons[0])))
        } else {
            JsonObject(mapOf("type" to JsonPrimitive("MultiPolygon"), "coordinates" to JsonArray(polygons.map { JsonArray(it) })))
        }
        return Made(made, open)
    }
}
