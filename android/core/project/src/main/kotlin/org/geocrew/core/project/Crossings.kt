package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.geocrew.core.project.Shapes.Xy

/**
 * Where two lines meet, on the plane: each place where a segment of one
 * crosses or touches a segment of the other, and for segments that run
 * along each other, the two ends of the stretch they share. Segments whose
 * boxes do not meet are not looked at, nor are runs of them ([Runs]): two
 * contours of thousands of corners each are gone through in a moment. A place
 * found twice (at a corner the line turns at) is given once.
 */
object Crossings {
    /** The places [a] and [b] meet, in the order they come along [a]. */
    fun of(a: List<Xy>, b: List<Xy>): List<Xy> = of(Runs(a), Runs(b))

    /** As [of] of their lines. */
    fun of(a: Runs, b: Runs): List<Xy> {
        val found = mutableListOf<Pair<Double, Xy>>()
        val whole = b.box ?: return emptyList()
        for ((k, runA) in a.boxes.withIndex()) {
            // Most of a long line lies nowhere near the other line.
            if (!runA.meets(whole)) continue
            for ((l, runB) in b.boxes.withIndex()) {
                if (!runA.meets(runB)) continue
                for (i in a.run(k)) {
                    val p = a.line[i]
                    val q = a.line[i + 1]
                    val box = Runs.around(p, q)
                    if (!box.meets(runB)) continue
                    for (j in b.run(l)) {
                        val c = b.line[j]
                        val d = b.line[j + 1]
                        if (box.meets(Runs.around(c, d))) for ((t, xy) in meet(p, q, c, d)) found += (i + t) to xy
                    }
                }
            }
        }
        val sorted = found.sortedBy { it.first }.map { it.second }
        val unique = mutableListOf<Xy>()
        for (xy in sorted) if (unique.none { close(it, xy) }) unique += xy
        return unique
    }

    private fun close(a: Xy, b: Xy): Boolean {
        val tolerance = 1e-9 * max(1.0, max(max(abs(a.x), abs(a.y)), max(abs(b.x), abs(b.y))))
        return abs(a.x - b.x) <= tolerance && abs(a.y - b.y) <= tolerance
    }

    // Where p→q meets c→d: how far along p→q (0 to 1) and the place.
    private fun meet(p: Xy, q: Xy, c: Xy, d: Xy): List<Pair<Double, Xy>> {
        val rx = q.x - p.x
        val ry = q.y - p.y
        val sx = d.x - c.x
        val sy = d.y - c.y
        val cross = rx * sy - ry * sx
        val qx = c.x - p.x
        val qy = c.y - p.y
        val scale = max(rx * rx + ry * ry, sx * sx + sy * sy)
        if (scale == 0.0) return if (close(p, c)) listOf(0.0 to p) else emptyList()
        if (abs(cross) > 1e-12 * scale) {
            val t = (qx * sy - qy * sx) / cross
            val u = (qx * ry - qy * rx) / cross
            val e = 1e-12
            if (t < -e || t > 1 + e || u < -e || u > 1 + e) return emptyList()
            val tt = t.coerceIn(0.0, 1.0)
            // At an end, that end exactly, so lines that meet at a shared corner give that corner.
            val place = when {
                tt == 0.0 || abs(t) <= e -> p
                tt == 1.0 || abs(t - 1) <= e -> q
                abs(u) <= e -> c
                abs(u - 1) <= e -> d
                else -> Xy(p.x + rx * tt, p.y + ry * tt)
            }
            return listOf(tt to place)
        }
        // Parallel: only when on one line, the ends of the stretch they share.
        val length2 = rx * rx + ry * ry
        if (length2 == 0.0) return if (Nearest.segment(p, c, d) <= 1e-9 * max(1.0, max(abs(p.x), abs(p.y)))) listOf(0.0 to p) else emptyList()
        val off = abs(qx * ry - qy * rx) / kotlin.math.sqrt(length2)
        if (off > 1e-9 * max(1.0, max(abs(c.x), abs(c.y)))) return emptyList()
        val tc = (qx * rx + qy * ry) / length2
        val td = ((d.x - p.x) * rx + (d.y - p.y) * ry) / length2
        val lo = max(0.0, min(tc, td))
        val hi = min(1.0, max(tc, td))
        if (lo > hi) return emptyList()
        fun placeAt(t: Double) = when (t) {
            0.0 -> p
            1.0 -> q
            tc -> c
            td -> d
            else -> Xy(p.x + rx * t, p.y + ry * t)
        }
        return if (hi - lo <= 1e-12) listOf(lo to placeAt(lo)) else listOf(lo to placeAt(lo), hi to placeAt(hi))
    }
}
