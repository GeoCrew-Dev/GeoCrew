package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.geocrew.core.project.Shapes.Xy

/**
 * The pieces of a line that lie in an area (its rings: the outer first,
 * holes after), on the plane: each segment is cut where it meets an edge and
 * each piece kept when its middle is inside or on an edge, so a line along
 * the edge two areas share lies in both, and one along a hole's edge too.
 */
object LineClip {
    /**
     * The pieces of [line] within the area of [rings], each straight, from its
     * start to its end, in the line's direction. A piece ends where the line
     * bends, so the lengths of the pieces add up to the length of line inside.
     */
    fun inside(line: List<Xy>, rings: List<List<Xy>>): List<Pair<Xy, Xy>> {
        val all = rings.filter { it.size >= 2 }.flatMap { r -> r.zipWithNext() + (if (r.first() != r.last()) listOf(r.last() to r.first()) else emptyList()) }
        if (all.isEmpty()) return emptyList()
        val boxes = all.map { (c, d) -> around(c, d, 0.0) }
        val pieces = mutableListOf<Pair<Xy, Xy>>()
        for ((a, b) in line.zipWithNext()) {
            if (a == b) continue
            // Only the edges near the segment can cut it or have a piece of it on them.
            val own = around(a, b, max(tolerance(a), tolerance(b)))
            val edges = all.indices.filter { boxes[it].meets(own) }.map { all[it] }
            val before = pieces.size
            val cuts = sortedSetOf(0.0, 1.0)
            for ((c, d) in edges) cuts.addAll(meets(a, b, c, d))
            val ts = cuts.toList()
            for ((t0, t1) in ts.zipWithNext()) {
                if (t1 - t0 <= 1e-15) continue
                val m = at(a, b, (t0 + t1) / 2)
                if (onEdge(m, edges) || inRings(m, rings)) {
                    val p = at(a, b, t0)
                    val q = at(a, b, t1)
                    // Pieces of one segment that meet run on as one; the next segment, which may turn, starts its own.
                    if (pieces.size > before && pieces.last().second == p) pieces[pieces.size - 1] = pieces.last().first to q else pieces += p to q
                }
            }
        }
        return pieces
    }

    private fun at(a: Xy, b: Xy, t: Double): Xy = if (t == 0.0) a else if (t == 1.0) b else Xy(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

    private fun tolerance(p: Xy): Double = 1e-9 * max(1.0, max(abs(p.x), abs(p.y)))

    // The box round a and b, wider by [by] each way.
    private fun around(a: Xy, b: Xy, by: Double) = Shapes.Box(min(a.x, b.x) - by, min(a.y, b.y) - by, max(a.x, b.x) + by, max(a.y, b.y) + by)

    /** Where along a→b (0 to 1) it meets the edge c→d: a crossing, a touch, or both ends of a stretch they share. */
    private fun meets(a: Xy, b: Xy, c: Xy, d: Xy): List<Double> {
        val rx = b.x - a.x
        val ry = b.y - a.y
        val sx = d.x - c.x
        val sy = d.y - c.y
        val cross = rx * sy - ry * sx
        val qx = c.x - a.x
        val qy = c.y - a.y
        val length2 = rx * rx + ry * ry
        val found = mutableListOf<Double>()
        if (abs(cross) > 1e-12 * length2.coerceAtLeast(sx * sx + sy * sy)) {
            val t = (qx * sy - qy * sx) / cross
            val u = (qx * ry - qy * rx) / cross
            if (t > 0 && t < 1 && u >= -1e-12 && u <= 1 + 1e-12) found += t
        } else {
            // Parallel: where c and d fall along a→b when they lie on its line.
            for (e in listOf(c, d)) {
                val t = ((e.x - a.x) * rx + (e.y - a.y) * ry) / length2
                if (t > 0 && t < 1 && Nearest.segment(e, a, b) <= tolerance(e)) found += t
            }
        }
        return found
    }

    private fun onEdge(p: Xy, edges: List<Pair<Xy, Xy>>): Boolean = edges.any { (c, d) -> Nearest.segment(p, c, d) <= tolerance(p) }

    private fun inRings(p: Xy, rings: List<List<Xy>>): Boolean {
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
        return inside
    }
}
