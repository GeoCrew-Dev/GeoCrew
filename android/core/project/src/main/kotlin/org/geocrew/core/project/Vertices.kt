package org.geocrew.core.project

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * The points a shape is drawn through, taken out as they are (a height kept),
 * and points joined up into lines.
 */
object Vertices {
    private fun type(g: JsonObject?) = (g?.get("type") as? JsonPrimitive)?.contentOrNull

    // A position of finite numbers, as it is; null for anything else.
    private fun position(e: JsonElement?): JsonArray? {
        val a = e as? JsonArray ?: return null
        if (a.size < 2) return null
        val ok = a.all { (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.doubleOrNull?.isFinite() == true }
        return a.takeIf { ok }
    }

    private fun same(a: JsonArray, b: JsonArray): Boolean = a.map { (it as JsonPrimitive).doubleOrNull } == b.map { (it as JsonPrimitive).doubleOrNull }

    /** A part of a shape: its positions in order, and whether it is a ring (its last position its first, dropped here). */
    data class Part(val positions: List<JsonArray>, val ring: Boolean)

    private fun line(e: JsonElement?, ring: Boolean): Part? {
        val points = (e as? JsonArray).orEmpty().mapNotNull { position(it) }
        if (points.isEmpty()) return null
        val closed = ring && points.size > 1 && same(points.first(), points.last())
        return Part(if (closed) points.dropLast(1) else points, closed)
    }

    /** The parts of [geometry]: each point a part of its own, each line, each ring of an area. */
    fun parts(geometry: JsonObject?): List<Part> {
        val c = geometry?.get("coordinates")
        return when (type(geometry)) {
            "Point" -> listOfNotNull(position(c)?.let { Part(listOf(it), false) })
            "MultiPoint" -> (c as? JsonArray).orEmpty().mapNotNull { e -> position(e)?.let { Part(listOf(it), false) } }
            "LineString" -> listOfNotNull(line(c, false))
            "MultiLineString" -> (c as? JsonArray).orEmpty().mapNotNull { line(it, false) }
            "Polygon" -> (c as? JsonArray).orEmpty().mapNotNull { line(it, true) }
            "MultiPolygon" -> (c as? JsonArray).orEmpty().flatMap { a -> (a as? JsonArray).orEmpty().mapNotNull { line(it, true) } }
            "GeometryCollection" -> (geometry?.get("geometries") as? JsonArray).orEmpty().flatMap { parts(it as? JsonObject) }
            else -> emptyList()
        }
    }

    /**
     * The vertices of [geometry] in drawing order, a ring's closing point not
     * twice; with [endsOnly] only the two ends of each line (one for a line of
     * one point) and the first point of each ring, where it starts and ends.
     */
    fun vertices(geometry: JsonObject?, endsOnly: Boolean): List<JsonArray> = parts(geometry).flatMap { part ->
        when {
            !endsOnly -> part.positions
            part.ring || part.positions.size == 1 -> listOf(part.positions.first())
            else -> listOf(part.positions.first(), part.positions.last())
        }
    }

    /** A point to join into a line: the [group] it goes in (null for one line of all), its [order] value, its place in the layer, its positions. */
    data class Stop(val group: String?, val order: JsonPrimitive?, val index: Int, val positions: List<JsonArray>)

    // Numbers (also written as text) before texts; numbers by value, texts as they are.
    private val byOrder = Comparator<JsonPrimitive?> { a, b ->
        fun number(p: JsonPrimitive?) = p?.let { if (it.isString) Numbers.double(it.content) else it.doubleOrNull }
        val x = number(a)
        val y = number(b)
        when {
            a == null && b == null -> 0
            a == null -> -1
            b == null -> 1
            x != null && y != null -> x.compareTo(y)
            x != null -> -1
            y != null -> 1
            else -> a.content.compareTo(b.content)
        }
    }

    /**
     * [stops] joined into one line per group, groups in the order their first
     * point comes, each group's points by [Stop.order] (ties, and no order at
     * all, by their place in the layer), a point with several positions
     * giving them all in turn. A position the same as the one before it is
     * not repeated.
     */
    fun chains(stops: List<Stop>): List<Pair<String?, List<JsonArray>>> {
        val groups = LinkedHashMap<String?, MutableList<Stop>>()
        for (s in stops) groups.getOrPut(s.group) { ArrayList() }.add(s)
        return groups.map { (group, members) ->
            val sorted = members.sortedWith(compareBy(byOrder) { s: Stop -> s.order }.thenBy { it.index })
            val line = ArrayList<JsonArray>()
            for (p in sorted.flatMap { it.positions }) if (line.isEmpty() || !same(line.last(), p)) line.add(p)
            group to line
        }
    }
}
