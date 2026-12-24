package org.geocrew.core.project

import kotlin.math.hypot
import kotlin.math.max
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

/**
 * The nearest of a set of shapes to a point, or to another shape from its
 * closest place, on the plane (coordinates in metres, say): distance to a point, to the closest place on a line's
 * segments, and 0 within an area, else to its edges (holes' too). Each
 * shape's box is looked at first, and a shape whose box lies farther than
 * the best found so far is not measured at all.
 */
class Nearest(geometries: List<JsonObject?>) {
    private class Shape(val index: Int, val points: List<Xy>, val lines: List<Runs>, val ground: Ground, val box: Box)

    private val shapes: List<Shape> = geometries.mapIndexedNotNull { i, g -> shape(i, g) }

    private fun shape(i: Int, g: JsonObject?): Shape? {
        val box = Shapes.box(g) ?: return null
        val ground = Ground(Shapes.areas(g))
        return Shape(i, Shapes.points(g), Shapes.lines(g).map(::Runs) + ground.areas.flatten(), ground, box)
    }

    /** How many shapes were measured in full by the last [of]: for a test that the boxes spare the rest. */
    var measured = 0
        private set

    /** The index of the shape nearest [p] among those given, but for [skip], and its distance; the first on a tie; null when none has a position. */
    fun of(p: Xy, skip: Int = NONE): Pair<Int, Double>? = nearest(skip, { boxDistance(p, it.box) }) { s, best -> distance(p, s, best) }

    /** As [of] a point, from the place of [geometry] closest to the shape: 0 where the two meet or one lies in the other. */
    fun of(geometry: JsonObject?, skip: Int = NONE): Pair<Int, Double>? {
        val g = shape(NONE, geometry) ?: return null
        if (g.points.size == 1 && g.lines.isEmpty()) return of(g.points[0], skip)
        return nearest(skip, { between(g.box, it.box) }) { s, best -> distance(g, s, best) }
    }

    private fun nearest(skip: Int, atLeast: (Shape) -> Double, distance: (Shape, best: Double) -> Double): Pair<Int, Double>? {
        measured = 0
        var best: Shape? = null
        var bestDistance = Double.POSITIVE_INFINITY
        // The shape whose box is nearest goes first, so that most of the rest are seen to be farther by their box alone.
        val far = DoubleArray(shapes.size) { if (shapes[it].index == skip) Double.NaN else atLeast(shapes[it]) }
        val first = far.indices.filter { !far[it].isNaN() }.minByOrNull { far[it] } ?: return null
        for (k in sequenceOf(first) + far.indices.asSequence().filter { it != first }) {
            if (far[k].isNaN() || far[k] > bestDistance) continue
            val s = shapes[k]
            measured++
            val d = distance(s, bestDistance)
            if (d < bestDistance || d == bestDistance && best != null && s.index < best.index) {
                best = s
                bestDistance = d
            }
        }
        return best?.let { it.index to bestDistance }
    }

    // How far apart [a] and [b] are; past [best], only that they are farther.
    private fun distance(a: Shape, b: Shape, best: Double): Double {
        if (a.box.meets(b.box) && (within(a, b) || within(b, a) || crossing(a, b))) return 0.0
        // Where they do not cross, the closest place of one of them is a corner of it.
        var d = Double.POSITIVE_INFINITY
        for ((from, to) in listOf(a to b, b to a)) {
            for (p in from.points.asSequence() + from.lines.asSequence().flatMap { it.line }) {
                if (boxDistance(p, to.box) > minOf(d, best)) continue
                d = minOf(d, distance(p, to, minOf(d, best)))
            }
        }
        return d
    }

    // Whether a part of [a] lies in an area of [b]: where no edges cross, one corner of a part tells of all of it.
    private fun within(a: Shape, b: Shape): Boolean =
        b.ground.areas.isNotEmpty() && (a.points.any(b.ground::holds) || a.lines.any { l -> l.line.firstOrNull()?.let(b.ground::holds) == true })

    private fun crossing(a: Shape, b: Shape): Boolean {
        for (l in a.lines) for (m in b.lines) {
            val box = m.box ?: continue
            var met = false
            l.near(box) { i ->
                if (!met) m.near(Runs.around(l.line[i], l.line[i + 1])) { j -> if (!met && cross(l.line[i], l.line[i + 1], m.line[j], m.line[j + 1])) met = true }
            }
            if (met) return true
        }
        return false
    }

    // How far [p] is from [s]; past [best], only that it is farther. As far is told apart: the first of two goes.
    private fun distance(p: Xy, s: Shape, best: Double): Double {
        if (s.box.contains(p) && s.ground.holds(p)) return 0.0
        var d = Double.POSITIVE_INFINITY
        for (q in s.points) d = minOf(d, hypot(p.x - q.x, p.y - q.y))
        val within = Math.nextUp(best)
        for (line in s.lines) d = minOf(d, line.distance(p, minOf(d, within)))
        return d
    }

    companion object {
        /** No shape's index: none is left out. */
        const val NONE = -1

        // Whether the segments from [a] to [b] and from [c] to [d] have a place in common; that one's end only touches the other may be lost in rounding.
        private fun cross(a: Xy, b: Xy, c: Xy, d: Xy): Boolean {
            fun side(p: Xy, q: Xy, r: Xy) = Math.signum((q.x - p.x) * (r.y - p.y) - (q.y - p.y) * (r.x - p.x))
            return side(a, b, c) * side(a, b, d) < 0 && side(c, d, a) * side(c, d, b) < 0
        }

        // How far apart two boxes are: 0 where they meet.
        private fun between(a: Box, b: Box): Double = hypot(max(0.0, max(a.minX - b.maxX, b.minX - a.maxX)), max(0.0, max(a.minY - b.maxY, b.minY - a.maxY)))

        /** How far [p] is from the closest place on the segment from [a] to [b]. */
        fun segment(p: Xy, a: Xy, b: Xy): Double {
            val dx = b.x - a.x
            val dy = b.y - a.y
            val length2 = dx * dx + dy * dy
            val t = if (length2 == 0.0) 0.0 else (((p.x - a.x) * dx + (p.y - a.y) * dy) / length2).coerceIn(0.0, 1.0)
            return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
        }

        /** How far [p] is from [box]: 0 inside it. */
        fun boxDistance(p: Xy, box: Box): Double =
            hypot(max(0.0, max(box.minX - p.x, p.x - box.maxX)), max(0.0, max(box.minY - p.y, p.y - box.maxY)))
    }
}
