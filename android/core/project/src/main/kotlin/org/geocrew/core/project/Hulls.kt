package org.geocrew.core.project

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import org.geocrew.core.project.Shapes.Xy

/**
 * Shapes drawn round a set of points in a plane (a projection in metres):
 * the box along the axes, the smallest rectangle at any angle, the convex
 * hull and the smallest circle. Each is a closed ring, first point last
 * again, or null when the points are all on one line or one spot, where no
 * area goes round them (a circle needs two points apart).
 */
object Hulls {
    private fun cross(o: Xy, a: Xy, b: Xy) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    /** The convex hull of [points] anticlockwise, not closed, no point on a straight edge; fewer than three when they are on a line. */
    fun hull(points: List<Xy>): List<Xy> {
        val sorted = points.distinct().sortedWith(compareBy<Xy>({ it.x }, { it.y }))
        if (sorted.size < 3) return sorted
        val lower = ArrayList<Xy>()
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), p) <= 0) lower.removeAt(lower.size - 1)
            lower.add(p)
        }
        val upper = ArrayList<Xy>()
        for (p in sorted.asReversed()) {
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), p) <= 0) upper.removeAt(upper.size - 1)
            upper.add(p)
        }
        return lower.dropLast(1) + upper.dropLast(1)
    }

    private fun closed(ring: List<Xy>) = ring + ring.first()

    // Whether the hull has an area: three points not on one line, by more than the size of the numbers can tell apart.
    private fun flat(h: List<Xy>): Boolean {
        if (h.size < 3) return true
        var twice = 0.0
        for (i in h.indices) twice += cross(h[0], h[i], h[(i + 1) % h.size])
        val size = h.maxOf { max(abs(it.x), abs(it.y)) }.coerceAtLeast(1.0)
        return abs(twice) <= size * size * 1e-15
    }

    /** The box along the axes round [points], as a ring from its lower left anticlockwise. */
    fun box(points: List<Xy>): List<Xy>? {
        if (flat(hull(points))) return null
        val b = Shapes.box(points) ?: return null
        return closed(listOf(Xy(b.minX, b.minY), Xy(b.maxX, b.minY), Xy(b.maxX, b.maxY), Xy(b.minX, b.maxY)))
    }

    /** The convex hull of [points] as a ring. */
    fun convex(points: List<Xy>): List<Xy>? = hull(points).takeUnless { flat(it) }?.let(::closed)

    /**
     * The rectangle of least area round [points], at any angle: one of its
     * sides lies along an edge of the hull, so each edge is tried.
     */
    fun rotated(points: List<Xy>): List<Xy>? {
        val h = hull(points)
        if (flat(h)) return null
        var best: List<Xy>? = null
        var bestArea = Double.POSITIVE_INFINITY
        for (i in h.indices) {
            val a = h[i]
            val b = h[(i + 1) % h.size]
            val length = hypot(b.x - a.x, b.y - a.y)
            val ux = (b.x - a.x) / length
            val uy = (b.y - a.y) / length
            // Along the edge (u) and across it (v), measured from a.
            var minU = Double.POSITIVE_INFINITY
            var maxU = Double.NEGATIVE_INFINITY
            var minV = Double.POSITIVE_INFINITY
            var maxV = Double.NEGATIVE_INFINITY
            for (p in h) {
                val u = (p.x - a.x) * ux + (p.y - a.y) * uy
                val v = -(p.x - a.x) * uy + (p.y - a.y) * ux
                minU = minOf(minU, u); maxU = maxOf(maxU, u); minV = minOf(minV, v); maxV = maxOf(maxV, v)
            }
            val area = (maxU - minU) * (maxV - minV)
            if (area < bestArea) {
                bestArea = area
                fun at(u: Double, v: Double) = Xy(a.x + u * ux - v * uy, a.y + u * uy + v * ux)
                best = closed(listOf(at(minU, minV), at(maxU, minV), at(maxU, maxV), at(minU, maxV)))
            }
        }
        return best
    }

    /** A circle: its centre and radius. */
    data class Circle(val centre: Xy, val radius: Double) {
        fun holds(p: Xy) = hypot(p.x - centre.x, p.y - centre.y) <= radius * (1 + 1e-12) + 1e-12
    }

    private fun of2(a: Xy, b: Xy) = Circle(Xy((a.x + b.x) / 2, (a.y + b.y) / 2), hypot(a.x - b.x, a.y - b.y) / 2)

    private fun of3(a: Xy, b: Xy, c: Xy): Circle? {
        // Taken about a, so large coordinates lose no digits.
        val bx = b.x - a.x
        val by = b.y - a.y
        val cx = c.x - a.x
        val cy = c.y - a.y
        val d = 2 * (bx * cy - by * cx)
        if (d == 0.0) return null
        val ux = (cy * (bx * bx + by * by) - by * (cx * cx + cy * cy)) / d
        val uy = (bx * (cx * cx + cy * cy) - cx * (bx * bx + by * by)) / d
        return Circle(Xy(a.x + ux, a.y + uy), hypot(ux, uy))
    }

    /**
     * The smallest circle round [points] (Welzl's, point by point over the
     * hull, which holds the points that matter); null for points all on one
     * spot.
     */
    fun smallestCircle(points: List<Xy>): Circle? {
        val p = hull(points)
        if (p.size < 2) return null
        var c = of2(p[0], p[1])
        for (i in 2 until p.size) {
            if (c.holds(p[i])) continue
            c = Circle(p[i], 0.0)
            for (j in 0 until i) {
                if (c.holds(p[j])) continue
                c = of2(p[i], p[j])
                for (k in 0 until j) {
                    if (!c.holds(p[k])) c = of3(p[i], p[j], p[k]) ?: c
                }
            }
        }
        return c
    }

    /** [circle] as a ring of [sides] points, the first due east of the centre, anticlockwise. */
    fun ring(circle: Circle, sides: Int): List<Xy> = closed(
        (0 until sides).map { k ->
            val a = 2 * PI * k / sides
            Xy(circle.centre.x + circle.radius * cos(a), circle.centre.y + circle.radius * sin(a))
        },
    )
}
