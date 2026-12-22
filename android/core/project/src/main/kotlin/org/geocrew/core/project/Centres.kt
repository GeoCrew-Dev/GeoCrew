package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.Shapes.Xy

/**
 * The middle of a shape, in the coordinates it is in (a projection in metres
 * for a true one): of areas, the centre of their area (holes taken out); of
 * lines, the centre of their length; of points, their mean. A shape of
 * several kinds goes by its areas, else its lines.
 */
object Centres {
    // Four times what one rounding to a double may be off, of the number rounded.
    private const val ROUNDING = 4.5e-16

    // Twice the signed area of a closed ring, by the shoelace formula: about its first point, as centimetres are lost
    // among coordinates of millions of metres, or of a hundred degrees.
    private fun twiceArea(ring: List<Xy>): Double {
        val o = ring.first()
        var sum = 0.0
        for (i in 0 until ring.size - 1) sum += (ring[i].x - o.x) * (ring[i + 1].y - o.y) - (ring[i + 1].x - o.x) * (ring[i].y - o.y)
        return sum
    }

    // The centre of [areas] and their size, holes taken out; null for areas of no size. One drawn all on one line has none
    // but for the rounding of its sums, and a centre worked out by dividing by that would lie anywhere.
    private fun centreOf(areas: List<List<List<Xy>>>): Pair<Xy, Double>? {
        var a = 0.0
        var noise = 0.0
        var cx = 0.0
        var cy = 0.0
        for (rings in areas) {
            rings.forEachIndexed { i, ring ->
                // Closed for the sum; the outer ring adds, each hole takes away, whichever way it is drawn.
                val r = if (ring.first() == ring.last()) ring else ring + ring.first()
                val twice = twiceArea(r)
                val sign = (if (i == 0) 1.0 else -1.0) * (if (twice < 0) -1.0 else 1.0)
                // Taken about the ring's first point, so large coordinates (metres in a zone) lose no digits.
                val o = r.first()
                for (k in 0 until r.size - 1) {
                    val x0 = r[k].x - o.x
                    val y0 = r[k].y - o.y
                    val x1 = r[k + 1].x - o.x
                    val y1 = r[k + 1].y - o.y
                    val cross = x0 * y1 - x1 * y0
                    a += sign * cross
                    // What rounding may make of nothing: of the products, and of the coordinates, whose last digits are coarser the larger they are.
                    noise += (abs(x0 * y1) + abs(x1 * y0) + (abs(x0) + abs(y0) + abs(x1) + abs(y1)) * (abs(o.x) + abs(o.y))) * ROUNDING
                    cx += sign * (x0 + x1 + 3 * o.x) * cross
                    cy += sign * (y0 + y1 + 3 * o.y) * cross
                }
            }
        }
        return if (abs(a) > noise) Xy(cx / (3 * a), cy / (3 * a)) to abs(a) / 2 else null
    }

    /** The middle of [geometry]; null for one with no position, or areas of no area and lines of no length with no point. */
    fun centre(geometry: JsonObject?): Xy? {
        val areas = Shapes.areas(geometry)
        centreOf(areas)?.let { return it.first }
        val lines = Shapes.lines(geometry) + areas.flatten()
        var length = 0.0
        var lx = 0.0
        var ly = 0.0
        for (line in lines) for ((p, q) in line.zipWithNext()) {
            val d = hypot(q.x - p.x, q.y - p.y)
            length += d
            lx += d * (p.x + q.x) / 2
            ly += d * (p.y + q.y) / 2
        }
        if (length > 0) return Xy(lx / length, ly / length)
        val points = Places.positions(geometry).map { Xy(it.first, it.second) }
        if (points.isEmpty()) return null
        return Xy(points.sumOf { it.x } / points.size, points.sumOf { it.y } / points.size)
    }

    // The middle of the widest stretch inside [areas] along the line across at height [y]; null when it meets none.
    private fun across(areas: List<List<List<Xy>>>, y: Double): Xy? {
        // Where the line crosses the edges, in order; inside between each pair, the widest pair wins.
        val crossings = ArrayList<Double>()
        for (ring in areas.flatten()) {
            for ((p, q) in ring.zipWithNext()) if ((p.y > y) != (q.y > y)) crossings += p.x + (y - p.y) * (q.x - p.x) / (q.y - p.y)
        }
        crossings.sort()
        val best = crossings.chunked(2).filter { it.size == 2 && it[1] > it[0] }.maxByOrNull { it[1] - it[0] } ?: return null
        return Xy((best[0] + best[1]) / 2, y)
    }

    /**
     * A place inside [areas] (each an area's rings, outer first) near their
     * middle: their centre when that lies within them, else the middle of the
     * widest stretch inside them along the line across at the centre's height
     * (a crescent's centre lies outside it); where none of them reaches that
     * height (two fields with a gap between them), the same of the largest.
     * Null for areas of no size.
     */
    fun inside(areas: List<List<List<Xy>>>): Xy? {
        val c = centreOf(areas)?.first ?: return null
        if (Shapes.inAreas(c, areas)) return c
        across(areas, c.y)?.let { return it }
        if (areas.size < 2) return null
        return areas.maxByOrNull { centreOf(listOf(it))?.second ?: 0.0 }?.let { inside(listOf(it)) }
    }

    /**
     * A point of [geometry] near its middle that lies on it: for areas, a
     * place [inside] them; for lines, the point of a line nearest the centre;
     * for points, the one nearest it.
     */
    fun on(geometry: JsonObject?): Xy? {
        val c = centre(geometry) ?: return null
        inside(Shapes.areas(geometry))?.let { return it }
        val lines = Shapes.lines(geometry)
        if (lines.isNotEmpty()) {
            var nearest: Xy? = null
            var distance = Double.POSITIVE_INFINITY
            for (line in lines) for ((p, q) in if (line.size == 1) listOf(line[0] to line[0]) else line.zipWithNext()) {
                val dx = q.x - p.x
                val dy = q.y - p.y
                val t = if (dx == 0.0 && dy == 0.0) 0.0 else (((c.x - p.x) * dx + (c.y - p.y) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
                val at = Xy(p.x + t * dx, p.y + t * dy)
                val d = hypot(at.x - c.x, at.y - c.y)
                if (d < distance) {
                    distance = d
                    nearest = at
                }
            }
            return nearest
        }
        return Places.positions(geometry).map { Xy(it.first, it.second) }.minByOrNull { hypot(it.x - c.x, it.y - c.y) }
    }
}
