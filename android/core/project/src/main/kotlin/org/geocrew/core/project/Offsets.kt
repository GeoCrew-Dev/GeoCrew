package org.geocrew.core.project

import kotlin.math.hypot
import org.geocrew.core.project.Shapes.Xy

/** Lines drawn alongside lines, at a set distance (in the units of the positions, metres here). */
object Offsets {
    /** How far a corner may reach out, in distances, before it is cut off: as GEOS's default mitre limit, 5. */
    const val MITRE_LIMIT = 5.0

    /**
     * The line beside [line] at [distance], on its left looking along it for a
     * distance above 0 and on its right below 0. Each corner is the meeting of
     * the two moved sides; a corner sharper than [MITRE_LIMIT] allows is cut
     * across with two points. Repeated points are dropped first; a line of
     * fewer than two points gives null. Where a bend is tighter than the
     * distance the line beside it may cross itself, as it does in GIS tools'
     * simple offsets.
     */
    fun beside(line: List<Xy>, distance: Double): List<Xy>? {
        val points = line.filterIndexed { i, p -> i == 0 || p != line[i - 1] }
        if (points.size < 2 || !distance.isFinite()) return null
        // The left-hand normal of each side, of length one.
        val normals = points.zipWithNext { a, b ->
            val length = hypot(b.x - a.x, b.y - a.y)
            Xy(-(b.y - a.y) / length, (b.x - a.x) / length)
        }
        val out = ArrayList<Xy>()
        out += moved(points[0], normals[0], distance)
        for (i in 1 until points.size - 1) {
            val n0 = normals[i - 1]
            val n1 = normals[i]
            val p = points[i]
            // The mitre: along the sum of the two normals, of length d / cos(half the turn).
            val sx = n0.x + n1.x
            val sy = n0.y + n1.y
            val cosHalf = (sx * n1.x + sy * n1.y) / hypot(sx, sy).takeIf { it > 1e-12 }.let { it ?: Double.NaN }
            val reach = if (cosHalf.isNaN()) Double.POSITIVE_INFINITY else 1.0 / cosHalf
            if (reach <= MITRE_LIMIT) {
                val length = hypot(sx, sy)
                out += Xy(p.x + sx / length * reach * distance, p.y + sy / length * reach * distance)
            } else {
                // Too sharp (or turning straight back): cut across.
                out += moved(p, n0, distance)
                out += moved(p, n1, distance)
            }
        }
        out += moved(points.last(), normals.last(), distance)
        return out
    }

    private fun moved(p: Xy, n: Xy, d: Double) = Xy(p.x + n.x * d, p.y + n.y * d)
}
