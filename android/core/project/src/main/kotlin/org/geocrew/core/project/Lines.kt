package org.geocrew.core.project

import kotlin.math.ceil
import kotlin.math.hypot
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Lines and the rings of areas changed point by point, in the coordinates
 * they are in, a third coordinate (a height) carried along: smoothed, and
 * with points put in along them. A position that is not finite numbers stays
 * as it is and is not counted.
 */
object Lines {
    /** The most times a line may be smoothed. */
    const val MAX_SMOOTH_TIMES = 5

    private fun position(e: JsonElement?): DoubleArray? {
        val a = e as? JsonArray ?: return null
        if (a.size < 2 || a.firstOrNull() !is JsonPrimitive) return null
        val values = a.map { (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.doubleOrNull ?: return null }
        return values.takeIf { v -> v.all { it.isFinite() } }?.toDoubleArray()
    }

    private fun array(p: DoubleArray) = JsonArray(p.map { JsonPrimitive(it) })

    private fun closed(points: List<DoubleArray>) = points.size > 3 && points.first().contentEquals(points.last())

    /**
     * [line] cut at its corners [times] times (Chaikin): each segment gives the
     * points a quarter and three quarters along it. An open line keeps its two
     * ends; a [closed] one (its last point its first) stays closed. Lines of
     * fewer than three points stay as they are.
     */
    fun smoothed(line: List<DoubleArray>, times: Int, closed: Boolean): List<DoubleArray> {
        var points = if (closed) line.dropLast(1) else line
        if (points.size < 3) return line
        fun along(a: DoubleArray, b: DoubleArray, t: Double) = DoubleArray(minOf(a.size, b.size)) { a[it] + (b[it] - a[it]) * t }
        repeat(times) {
            val next = ArrayList<DoubleArray>(points.size * 2 + 2)
            if (!closed) next += points.first()
            val segments = if (closed) points.indices.map { points[it] to points[(it + 1) % points.size] } else points.zipWithNext()
            for ((a, b) in segments) {
                next += along(a, b, 0.25)
                next += along(a, b, 0.75)
            }
            if (!closed) next += points.last()
            points = next
        }
        return if (closed) points + points.first().copyOf() else points
    }

    /**
     * How many points to put between [a] and [b], [metres] apart in metres
     * (their places in a projection in metres): so that no piece is longer
     * than [most] metres.
     */
    fun between(a: DoubleArray, b: DoubleArray, most: Double): Long {
        val length = hypot(b[0] - a[0], b[1] - a[1])
        return if (length <= most) 0 else (ceil(length / most) - 1).toLong().coerceAtLeast(0)
    }

    /**
     * [line] with points put in along each segment, evenly, so that no piece
     * is longer than [most] metres: [metric] is the same line in a projection
     * in metres, for the lengths, but the new points lie on the segments as
     * they are in [line]'s own coordinates (a straight segment in longitude
     * and latitude stays straight there). The line's own points are kept.
     */
    fun densified(line: List<DoubleArray>, metric: List<DoubleArray>, most: Double): List<DoubleArray> {
        if (line.size != metric.size || line.size < 2) return line
        val out = ArrayList<DoubleArray>(line.size)
        for (i in 0 until line.size - 1) {
            val a = line[i]
            val b = line[i + 1]
            out += a
            val n = between(metric[i], metric[i + 1], most)
            for (k in 1..n.toInt()) {
                val t = k.toDouble() / (n + 1)
                out += DoubleArray(minOf(a.size, b.size)) { a[it] + (b[it] - a[it]) * t }
            }
        }
        out += line.last()
        return out
    }

    // Each line and ring of a geometry, with the same of another geometry (null for none), rebuilt by [change].
    private fun rebuild(
        geometry: JsonObject?,
        other: JsonObject?,
        change: (List<DoubleArray>, List<DoubleArray>?, Boolean) -> List<DoubleArray>,
    ): JsonObject? {
        val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return geometry
        fun line(e: JsonElement?, o: JsonElement?, ring: Boolean): JsonElement {
            val raw = (e as? JsonArray).orEmpty()
            val points = raw.map { position(it) ?: return e ?: JsonArray(emptyList()) }
            val others = (o as? JsonArray)?.map { position(it) ?: return e ?: JsonArray(emptyList()) }
            return JsonArray(change(points, others, ring && closed(points)).map(::array))
        }
        fun lines(e: JsonElement?, o: JsonElement?, ring: Boolean) =
            JsonArray((e as? JsonArray).orEmpty().mapIndexed { i, l -> line(l, (o as? JsonArray)?.getOrNull(i), ring) })
        val c = geometry["coordinates"]
        val oc = other?.get("coordinates")
        val made: JsonElement = when (type) {
            "LineString" -> line(c, oc, false)
            "MultiLineString" -> lines(c, oc, false)
            "Polygon" -> lines(c, oc, true)
            "MultiPolygon" -> JsonArray((c as? JsonArray).orEmpty().mapIndexed { i, a -> lines(a, (oc as? JsonArray)?.getOrNull(i), true) })
            "GeometryCollection" -> return JsonObject(
                geometry + ("geometries" to JsonArray(
                    (geometry["geometries"] as? JsonArray).orEmpty().mapIndexed { i, g ->
                        rebuild(g as? JsonObject, (other?.get("geometries") as? JsonArray)?.getOrNull(i) as? JsonObject, change) ?: g
                    },
                )),
            )
            else -> return geometry
        }
        return JsonObject(geometry + ("coordinates" to made))
    }

    /** [geometry] with each line and each ring of an area [smoothed] [times] times; a point stays as it is. Holes stay holes. */
    fun smooth(geometry: JsonObject?, times: Int): JsonObject? = rebuild(geometry, null) { points, _, ring -> smoothed(points, times, ring) }

    /**
     * [geometry] with each line and ring [densified] to pieces of at most
     * [most] metres, [metric] being the same geometry in a projection in
     * metres. A line whose [metric] does not match point for point stays as it is.
     */
    fun densify(geometry: JsonObject?, metric: JsonObject?, most: Double): JsonObject? =
        rebuild(geometry, metric) { points, others, _ -> if (others == null) points else densified(points, others, most) }

    /** How many points [densify] would put in, for refusing one that would make too many before making it. */
    fun added(metric: JsonObject?, most: Double): Long {
        var n = 0L
        rebuild(metric, null) { points, _, _ ->
            for (i in 0 until points.size - 1) n = (n + between(points[i], points[i + 1], most)).coerceAtMost(Long.MAX_VALUE / 2)
            points
        }
        return n
    }
}
