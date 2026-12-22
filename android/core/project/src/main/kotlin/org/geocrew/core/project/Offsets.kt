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
     * simple offsets. A closed line (its last point its first) gives a closed
     * one, where it begins a corner like the others.
     */
    fun beside(line: List<Xy>, distance: Double): List<Xy>? {
        val points = line.filterIndexed { i, p -> i == 0 || p != line[i - 1] }
        if (points.size < 2 || !distance.isFinite()) return null
        // The left-hand normal of each side, of length one.
        val normals = points.zipWithNext { a, b ->
            val length = hypot(b.x - a.x, b.y - a.y)
            Xy(-(b.y - a.y) / length, (b.x - a.x) / length)
        }
        // The corner at p between the sides of normals n0 and n1: their meeting, or two points where that lies too far out.
        fun corner(p: Xy, n0: Xy, n1: Xy): List<Xy> {
            // The mitre: along the sum of the two normals, of length d / cos(half the turn).
            val sx = n0.x + n1.x
            val sy = n0.y + n1.y
            val cosHalf = (sx * n1.x + sy * n1.y) / hypot(sx, sy).takeIf { it > 1e-12 }.let { it ?: Double.NaN }
            val reach = if (cosHalf.isNaN()) Double.POSITIVE_INFINITY else 1.0 / cosHalf
            // Too sharp (or turning straight back): cut across.
            if (reach > MITRE_LIMIT) return listOf(moved(p, n0, distance), moved(p, n1, distance))
            val length = hypot(sx, sy)
            return listOf(Xy(p.x + sx / length * reach * distance, p.y + sy / length * reach * distance))
        }
        val between = (1 until points.size - 1).flatMap { i -> corner(points[i], normals[i - 1], normals[i]) }
        if (points.size > 3 && points.first() == points.last()) {
            val start = corner(points[0], normals.last(), normals[0])
            return listOf(start.last()) + between + start
        }
        return listOf(moved(points[0], normals[0], distance)) + between + moved(points.last(), normals.last(), distance)
    }

    private fun moved(p: Xy, n: Xy, d: Double) = Xy(p.x + n.x * d, p.y + n.y * d)
}
