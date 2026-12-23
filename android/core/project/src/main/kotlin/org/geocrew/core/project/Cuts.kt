package org.geocrew.core.project

import kotlin.math.hypot

/**
 * A line cut into pieces: where to cut is measured along the same line in a
 * projection in metres ([metric], position for position), the cut points put
 * on the segments as they are in the line's own coordinates ([own]), a
 * height carried along, as [Lines.densify] does.
 */
object Cuts {
    private const val EPSILON = 1e-9

    /** A cut nearer than this many metres to an end or to the cut before is none: the line would lose a piece nobody can see. */
    const val LEAST = 1e-4

    /**
     * As [LEAST], for cuts at points of another layer: one laid on a line's end comes out some millionths of a metre off
     * it from another CRS, and some millimetres from another datum, whose shifts PROJ does not turn back exactly.
     */
    const val LEAST_AT_POINTS = 0.01

    /** The length of [metric], summed segment by segment. */
    fun length(metric: List<DoubleArray>): Double {
        var sum = 0.0
        for (i in 0 until metric.size - 1) sum += hypot(metric[i + 1][0] - metric[i][0], metric[i + 1][1] - metric[i][1])
        return sum
    }

    private fun lerp(a: DoubleArray, b: DoubleArray, t: Double) = DoubleArray(minOf(a.size, b.size)) { a[it] + t * (b[it] - a[it]) }

    private fun same(a: DoubleArray, b: DoubleArray) = a.size >= 2 && b.size >= 2 && a[0] == b[0] && a[1] == b[1]

    /**
     * [own] cut at each of [distances] metres along [metric] (any order;
     * those at or past the ends, and repeats, all to within [least], are no
     * cut); a cut on a vertex cuts there. Pieces of no length are left out. A
     * line whose [metric] does not match it position for position stays whole.
     */
    fun at(own: List<DoubleArray>, metric: List<DoubleArray>, distances: List<Double>, least: Double = LEAST): List<List<DoubleArray>> {
        if (own.size < 2 || own.size != metric.size) return listOf(own).filter { it.size >= 2 }
        val cum = DoubleArray(own.size)
        for (i in 1 until own.size) cum[i] = cum[i - 1] + hypot(metric[i][0] - metric[i - 1][0], metric[i][1] - metric[i - 1][1])
        val total = cum.last()
        val cuts = ArrayList<Double>()
        for (d in distances.filter { it.isFinite() && it > least && it < total - least }.sorted()) if (cuts.isEmpty() || d - cuts.last() > least) cuts += d
        val pieces = ArrayList<List<DoubleArray>>()
        var piece = mutableListOf(own[0])
        var c = 0
        for (i in 0 until own.size - 1) {
            while (c < cuts.size && cuts[c] <= cum[i + 1]) {
                val segment = cum[i + 1] - cum[i]
                val p = when {
                    segment <= 0 || cum[i + 1] - cuts[c] <= least -> own[i + 1]
                    cuts[c] - cum[i] <= least -> own[i]
                    else -> lerp(own[i], own[i + 1], (cuts[c] - cum[i]) / segment)
                }
                if (!same(piece.last(), p)) piece.add(p)
                pieces.add(piece)
                piece = mutableListOf(p)
                c++
            }
            if (!same(piece.last(), own[i + 1])) piece.add(own[i + 1])
        }
        pieces.add(piece)
        return pieces.filter { it.size >= 2 }
    }

    /** Where to cut [metric] into pieces of [step] metres from its start, the last one what is left; at most [most] cuts, else null. */
    fun every(metric: List<DoubleArray>, step: Double, most: Long): List<Double>? {
        val total = length(metric)
        // Counted before they are made, so a millimetre step along a long line is refused, not worked through.
        val count = kotlin.math.floor(total / step).toLong()
        if (count > most) return null
        return (1..count).map { it * step }
    }

    /**
     * The place on [metric] nearest the point [x], [y]: how far along the line
     * it is and how far off the line the point lies, in metres; null for a
     * line of no position.
     */
    fun nearest(metric: List<DoubleArray>, x: Double, y: Double): Pair<Double, Double>? {
        if (metric.isEmpty()) return null
        if (metric.size == 1) return 0.0 to hypot(x - metric[0][0], y - metric[0][1])
        var along = 0.0
        var best: Pair<Double, Double>? = null
        for (i in 0 until metric.size - 1) {
            val a = metric[i]
            val b = metric[i + 1]
            val dx = b[0] - a[0]
            val dy = b[1] - a[1]
            val segment = hypot(dx, dy)
            val t = if (segment == 0.0) 0.0 else (((x - a[0]) * dx + (y - a[1]) * dy) / (segment * segment)).coerceIn(0.0, 1.0)
            val off = hypot(x - (a[0] + t * dx), y - (a[1] + t * dy))
            if (best == null || off < best.second) best = (along + t * segment) to off
            along += segment
        }
        return best
    }

    /**
     * How far along [metric] each of [points] comes nearest it, of those that
     * lie within [within] metres of it. A point out of reach of the box round
     * the line, as nearly all are of a layer's many lines, is passed over at
     * once.
     */
    fun nearestOf(metric: List<DoubleArray>, points: List<Pair<Double, Double>>, within: Double): List<Double> {
        if (metric.isEmpty()) return emptyList()
        // A hair wider than it need be, for the rounding of a point just at the distance.
        val reach = within * (1 + 1e-9) + EPSILON
        val west = metric.minOf { it[0] } - reach
        val east = metric.maxOf { it[0] } + reach
        val south = metric.minOf { it[1] } - reach
        val north = metric.maxOf { it[1] } + reach
        val out = ArrayList<Double>()
        for ((x, y) in points) {
            if (x < west || x > east || y < south || y > north) continue
            nearest(metric, x, y)?.takeIf { it.second <= within }?.let { out += it.first }
        }
        return out
    }

    /** [own] as one piece for each segment, segments of no length left out. */
    fun segments(own: List<DoubleArray>): List<List<DoubleArray>> =
        (0 until own.size - 1).filter { !same(own[it], own[it + 1]) }.map { listOf(own[it], own[it + 1]) }
}
