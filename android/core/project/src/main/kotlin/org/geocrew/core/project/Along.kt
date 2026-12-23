package org.geocrew.core.project

import kotlin.math.floor
import kotlin.math.hypot

/**
 * Places along a line: how far is measured along the same line in a
 * projection in metres ([metric], position for position) and the place put
 * on the segment as it is in the line's own coordinates ([own]), a height
 * carried along, as [Cuts] cuts; so a long edge is followed as the layer
 * draws it, not as a straight line in the projection.
 */
object Along {
    private const val EPSILON = 1e-9

    /** How far along [metric] each of its positions lies, from 0. */
    fun cumulative(metric: List<DoubleArray>): DoubleArray {
        val cum = DoubleArray(metric.size)
        for (i in 1 until metric.size) cum[i] = cum[i - 1] + hypot(metric[i][0] - metric[i - 1][0], metric[i][1] - metric[i - 1][1])
        return cum
    }

    /**
     * The place [distance] metres along [metric], in [own]'s coordinates; null
     * before the start or past the end (beyond a nanometre), for a line of
     * fewer than two positions, or when [metric] does not match [own].
     */
    fun at(own: List<DoubleArray>, metric: List<DoubleArray>, distance: Double): DoubleArray? {
        if (own.size < 2 || own.size != metric.size || !distance.isFinite()) return null
        val cum = cumulative(metric)
        val total = cum.last()
        if (distance < -EPSILON || distance > total + EPSILON) return null
        val d = distance.coerceIn(0.0, total)
        for (i in 0 until own.size - 1) {
            if (d <= cum[i + 1] || i == own.size - 2) {
                val segment = cum[i + 1] - cum[i]
                if (segment <= 0.0) continue
                val t = ((d - cum[i]) / segment).coerceIn(0.0, 1.0)
                val a = own[i]
                val b = own[i + 1]
                return if (t == 0.0) a.copyOf() else if (t == 1.0) b.copyOf() else DoubleArray(minOf(a.size, b.size)) { a[it] + t * (b[it] - a[it]) }
            }
        }
        // A line of no length: its first position.
        return own[0].copyOf()
    }

    /**
     * The distances from 0 of a point every [step] metres along a line of
     * [total] metres, the end too when the last step falls short of it by more than [Cuts.LEAST]; null
     * when that would be more than [most] points.
     */
    fun every(total: Double, step: Double, most: Long): List<Double>? {
        require(step > 0) { "step is more than 0" }
        val count = floor(total / step + EPSILON).toLong()
        val end = total - count * step > Cuts.LEAST
        if (count + 1 + (if (end) 1 else 0) > most) return null
        // The last step may pass the end by a hair: it is the end, not off the line.
        return (0..count).map { (it * step).coerceAtMost(total) } + (if (end) listOf(total) else emptyList())
    }

    /**
     * The place on [metric] nearest the point [x], [y] (as [Cuts.nearest]:
     * how far along and how far off, in metres) and that place in [own]'s
     * coordinates; null for a line of no position or one that does not match.
     */
    fun nearest(own: List<DoubleArray>, metric: List<DoubleArray>, x: Double, y: Double): Triple<Double, Double, DoubleArray>? {
        val (along, off) = Cuts.nearest(metric, x, y) ?: return null
        if (own.size == 1 && metric.size == 1) return Triple(along, off, own[0].copyOf())
        val place = at(own, metric, along) ?: return null
        return Triple(along, off, place)
    }
}
