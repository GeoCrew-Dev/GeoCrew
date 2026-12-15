package org.geocrew.core.project

import java.util.PriorityQueue
import kotlin.math.hypot

/** The quickest way on foot over a grid of heights. */
object Routes {
    /**
     * The quickest way on foot from pixel [from] to pixel [to] (each line ×
     * [width] + column) of a grid [width] pixels wide of [heights] in metres
     * (null for no data, which cannot be crossed), each pixel [dx] metres wide
     * and [dy] high on the ground, stepping to any of the eight pixels round
     * each and taking as long on each step as [Climbs.tobler] says for its
     * slope. Gives the pixels passed through, first to last, and the minutes;
     * null when either end has no data or no way joins them.
     */
    fun quickest(heights: List<Double?>, width: Int, dx: Double, dy: Double, from: Int, to: Int): Pair<List<Int>, Double>? {
        require(width > 0 && heights.size % width == 0) { "the heights fill whole rows" }
        if (from !in heights.indices || to !in heights.indices) return null
        if (heights[from] == null || heights[to] == null) return null
        val height = heights.size / width
        val best = DoubleArray(heights.size) { Double.POSITIVE_INFINITY }
        val before = IntArray(heights.size) { -1 }
        val queue = PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
        best[from] = 0.0
        queue += 0.0 to from
        while (queue.isNotEmpty()) {
            val (time, at) = queue.poll()
            if (time > best[at]) continue
            if (at == to) break
            val c = at % width
            val l = at / width
            val z = heights[at]!!
            for (dl in -1..1) for (dc in -1..1) {
                if (dc == 0 && dl == 0) continue
                val nc = c + dc
                val nl = l + dl
                if (nc !in 0 until width || nl !in 0 until height) continue
                val next = nl * width + nc
                val nz = heights[next] ?: continue
                val run = hypot(dc * dx, dl * dy)
                val t = time + run / 1000 / Climbs.tobler((nz - z) / run) * 60
                if (t < best[next]) {
                    best[next] = t
                    before[next] = at
                    queue += t to next
                }
            }
        }
        if (best[to].isInfinite()) return null
        val path = ArrayList<Int>()
        var at = to
        while (at != -1) { path += at; at = before[at] }
        return path.reversed() to best[to]
    }
}
