package org.geocrew.core.project.tracks

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.Shapes.Xy

/**
 * Where one is on a line being walked: [along] metres of its [total], and
 * [off] metres from it, [place] being the nearest place on it. [bearing] is
 * the way to go, in degrees from true north: on along the line, or back to it
 * while [strayed]. [arrived] at its end.
 */
data class WalkPlace(val along: Double, val total: Double, val off: Double, val place: Xy, val bearing: Double?, val strayed: Boolean, val arrived: Boolean) {
    val left: Double get() = (total - along).coerceAtLeast(0.0)
}

/** What to tell somebody whose phone is in a pocket. */
enum class WalkEvent { STRAYED, STILL_AWAY, BACK, ARRIVED }

/**
 * Follows somebody along a line, longitude and latitude, of one or several
 * [parts] in their order; the way between two parts is not part of it. Further
 * off than [limit] metres, beyond what the position itself may be off, they
 * have strayed. A line that crosses itself, or goes out and back the same way,
 * is followed on from where they were, not from wherever it is nearest.
 */
class LineWalk(parts: List<List<Xy>>, private val limit: Double) {
    private val spots: List<Xy>

    /** How far along the line each of [spots] is, in metres; the two at a gap are as far. */
    private val cum: DoubleArray

    // Whether nothing is drawn from this spot to the next.
    private val gap: BooleanArray

    init {
        val whole = parts.map { p -> p.filter { it.x.isFinite() && it.y.isFinite() }.let { all -> all.filterIndexed { i, s -> i == 0 || s != all[i - 1] } } }.filter { it.size > 1 }
        spots = whole.flatten()
        cum = DoubleArray(spots.size)
        gap = BooleanArray(spots.size)
        var i = 0
        for (part in whole) {
            for (j in part.indices) {
                if (i > 0) cum[i] = cum[i - 1] + if (j == 0) 0.0 else Geodesic.distance(spots[i - 1], spots[i])
                i++
            }
            gap[i - 1] = true
        }
    }

    /** Its length in metres; 0 for one that is no line. */
    val total: Double get() = cum.lastOrNull() ?: 0.0

    private var last: Double? = null
    private var far = 0
    private var strayed = false
    private var arrived = false
    private var told = 0L

    /** At [at] now, by a position that may be [accuracy] metres off, at [time] in milliseconds: where that is on the line, and what is new to tell. Null for a line of no length. */
    fun move(at: Xy, accuracy: Double?, time: Long): Pair<WalkPlace, WalkEvent?>? {
        if (spots.size < 2) return null
        // Metres east and north of where one is: exact enough near it, and only what is near matters.
        val w = 1 - E2 * sin(Math.toRadians(at.y)).let { it * it }
        val north = Math.toRadians(1.0) * A * (1 - E2) / (w * sqrt(w))
        val east = Math.toRadians(1.0) * A / sqrt(w) * cos(Math.toRadians(at.y))
        fun x(s: Xy) = Math.IEEEremainder(s.x - at.x, 360.0) * east
        fun y(s: Xy) = (s.y - at.y) * north
        val offs = DoubleArray(spots.size) { Double.MAX_VALUE }
        val shares = DoubleArray(spots.size)
        var nearest = Double.MAX_VALUE
        var ax = x(spots[0])
        var ay = y(spots[0])
        for (i in 0 until spots.size - 1) {
            val bx = x(spots[i + 1])
            val by = y(spots[i + 1])
            if (!gap[i]) {
                val (dx, dy) = bx - ax to by - ay
                val square = dx * dx + dy * dy
                val t = if (square == 0.0) 0.0 else (-(ax * dx + ay * dy) / square).coerceIn(0.0, 1.0)
                shares[i] = t
                offs[i] = hypot(ax + t * dx, ay + t * dy)
                nearest = minOf(nearest, offs[i])
            }
            ax = bx
            ay = by
        }
        // Of all places nearly as near, the one that goes on from where one was: forward rather than back.
        val within = nearest + maxOf(SAME, accuracy ?: 0.0)
        val from = last ?: 0.0
        var found = -1
        var least = Double.MAX_VALUE
        for (i in 0 until spots.size - 1) if (offs[i] <= within) {
            val step = cum[i] + shares[i] * (cum[i + 1] - cum[i]) - from
            // Off the nearest counts too, so that on a plain line it is the nearest that is taken.
            val cost = (if (step < 0) -step * BACKWARD else step) + (offs[i] - nearest) * NEARER
            if (cost < least) {
                least = cost
                found = i
            }
        }
        val along = cum[found] + shares[found] * (cum[found + 1] - cum[found])
        val place = between(found, shares[found])
        last = along
        val off = offs[found]
        val poor = accuracy != null && accuracy > POOR
        var event: WalkEvent? = null
        if (!poor) {
            if (off - (accuracy ?: 0.0) > limit) far++ else far = 0
            if (!strayed && far >= SURE) {
                strayed = true
                told = time
                event = WalkEvent.STRAYED
            } else if (strayed && off < limit * RETURNED) {
                strayed = false
                event = WalkEvent.BACK
            } else if (strayed && far > 0 && time - told >= AGAIN_MS) {
                told = time
                event = WalkEvent.STILL_AWAY
            }
            val end = total - along <= END && off <= maxOf(END, limit)
            if (end && !arrived) event = WalkEvent.ARRIVED
            // Gone well back from the end, and there again, it is said again.
            arrived = end || arrived && total - along < END * 3
        }
        val to = if (strayed) place else ahead(along)
        return WalkPlace(along, total, off, place, Geodesic.azimuth(at, to), strayed, arrived) to event
    }

    /** The place on the line a little further than [along], to walk towards. */
    private fun ahead(along: Double): Xy {
        val at = (along + AHEAD).coerceAtMost(total)
        for (i in found(at) until spots.size - 1) if (!gap[i]) return between(i, if (cum[i + 1] > cum[i]) ((at - cum[i]) / (cum[i + 1] - cum[i])).coerceIn(0.0, 1.0) else 0.0)
        return spots.last()
    }

    // The segment that has the place [at] metres along.
    private fun found(at: Double): Int {
        val i = cum.binarySearch(at)
        return (if (i >= 0) i else -i - 2).coerceIn(0, spots.size - 2)
    }

    private fun between(i: Int, share: Double): Xy {
        val (a, b) = spots[i] to spots[i + 1]
        return Xy(a.x + Math.IEEEremainder(b.x - a.x, 360.0) * share, a.y + (b.y - a.y) * share)
    }

    companion object {
        // The WGS 84 ellipsoid: its half width in metres, and the square of its eccentricity.
        private const val A = 6_378_137.0
        private const val E2 = 0.00669437999

        // Metres: places this much further off may be meant as well; the end is reached from this near; how far ahead the arrow points.
        private const val SAME = 10.0
        private const val END = 15.0
        private const val AHEAD = 25.0

        private const val BACKWARD = 1.5
        private const val NEARER = 3.0

        // A position worse than this says nothing about having strayed; that takes so many in a row; back is well within the limit.
        const val POOR = 50.0
        private const val SURE = 2
        private const val RETURNED = 0.7
        private const val AGAIN_MS = 60_000L
    }
}
