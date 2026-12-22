package org.geocrew.core.project

import kotlin.math.hypot
import kotlin.math.max
import org.geocrew.core.project.Shapes.Xy

/**
 * Thiessen (Voronoi) polygons in a plane (a projection in metres): for each
 * point the area nearer to it than to any other, cut to a box round them all.
 */
object Voronoi {
    /** The most points the cells are worked out for: each has the others put in order of how far they are. */
    const val MAX_POINTS = 5000

    /**
     * The box the cells are cut to: the points' box, larger by a tenth of its
     * longer side each way (at least [least] metres), so the outer cells have
     * some area.
     */
    fun frame(points: List<Xy>, least: Double = 1.0): Shapes.Box? {
        val b = Shapes.box(points) ?: return null
        val pad = max(max(b.maxX - b.minX, b.maxY - b.minY) / 10, least)
        return Shapes.Box(b.minX - pad, b.minY - pad, b.maxX + pad, b.maxY + pad)
    }

    // The part of ring (not closed) on the side of the line between p and q nearer p.
    private fun nearer(ring: List<Xy>, p: Xy, q: Xy): List<Xy> {
        // Taken about the midpoint, so large coordinates lose no digits: f(x) < 0 is nearer p.
        val mx = (p.x + q.x) / 2
        val my = (p.y + q.y) / 2
        val nx = q.x - p.x
        val ny = q.y - p.y
        fun f(a: Xy) = (a.x - mx) * nx + (a.y - my) * ny
        val out = ArrayList<Xy>()
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            val fa = f(a)
            val fb = f(b)
            if (fa <= 0) out.add(a)
            if ((fa < 0 && fb > 0) || (fa > 0 && fb < 0)) {
                val t = fa / (fa - fb)
                out.add(Xy(a.x + t * (b.x - a.x), a.y + t * (b.y - a.y)))
            }
        }
        return out
    }

    /**
     * The cell of each of [points] within [box], as a closed ring
     * anticlockwise; null for a point at the same spot as one before it,
     * which has no cell of its own.
     */
    fun cells(points: List<Xy>, box: Shapes.Box): List<List<Xy>?> {
        val firstAt = HashMap<Xy, Int>()
        points.forEachIndexed { i, p -> firstAt.putIfAbsent(p, i) }
        val distinct = firstAt.keys.toList()
        return points.mapIndexed { i, p ->
            if (firstAt[p] != i) return@mapIndexed null
            var ring = listOf(Xy(box.minX, box.minY), Xy(box.maxX, box.minY), Xy(box.maxX, box.maxY), Xy(box.minX, box.maxY))
            // Nearest others first, so the cell shrinks fast and later cuts are short.
            val order = distinct.sortedBy { (it.x - p.x) * (it.x - p.x) + (it.y - p.y) * (it.y - p.y) }
            var reach = Double.POSITIVE_INFINITY
            for (q in order) {
                if (q == p) continue
                // One more than twice as far off as the cell's farthest corner cuts nothing, nor do those after it.
                if (hypot(q.x - p.x, q.y - p.y) > reach) break
                val cut = nearer(ring, p, q)
                if (cut.size < 3) { ring = cut; break }
                reach = 2 * cut.maxOf { hypot(it.x - p.x, it.y - p.y) } * (1 + 1e-9)
                ring = cut
            }
            if (ring.size < 3) null else ring + ring.first()
        }
    }
}
