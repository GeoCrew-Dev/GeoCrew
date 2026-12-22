package org.geocrew.core.project

import kotlin.math.hypot

/**
 * The quickest ways on foot over a grid [width] pixels wide of [heights] in
 * metres, line by line (NaN for no data, which cannot be crossed), each pixel
 * [dx] metres wide and [dy] high on the ground. Holds [BYTES_A_PIXEL] for
 * each pixel, the heights among them.
 */
class Routes(private val heights: DoubleArray, private val width: Int, private val dx: Double, private val dy: Double) {
    private val height: Int
    // Of each pixel: the least minutes found to it, which of the eight round it that way comes from, its place in the queue (-1 when not in it).
    private val best = DoubleArray(heights.size)
    private val from = ByteArray(heights.size)
    private val place = IntArray(heights.size)
    // The pixels reached and not gone on from, a heap by their minutes.
    private val queue = IntArray(heights.size)
    private var queued = 0

    init {
        require(width > 0 && heights.size % width == 0) { "the heights fill whole rows" }
        height = heights.size / width
    }

    /**
     * The quickest way on foot from pixel [start] to pixel [end] (each line ×
     * width + column), stepping to any of the eight pixels round each and
     * taking as long on each step as [Climbs.tobler] says for its slope.
     * Gives the pixels passed through, first to last, and the minutes; null
     * when either end has no data or no way joins them.
     */
    fun quickest(start: Int, end: Int): Pair<List<Int>, Double>? {
        if (start !in heights.indices || end !in heights.indices) return null
        if (heights[start].isNaN() || heights[end].isNaN()) return null
        best.fill(Double.POSITIVE_INFINITY)
        from.fill(-1)
        place.fill(-1)
        queued = 0
        best[start] = 0.0
        push(start)
        var steps = 0
        while (queued > 0) {
            if (steps++ % LOOK_EVERY == 0) LongWork.check()
            val at = pop()
            if (at == end) break
            val time = best[at]
            val c = at % width
            val l = at / width
            val z = heights[at]
            for (way in 0 until 8) {
                val dc = ACROSS[way]
                val dl = DOWN[way]
                if (c + dc !in 0 until width || l + dl !in 0 until height) continue
                val next = at + dl * width + dc
                val nz = heights[next]
                if (nz.isNaN()) continue
                val run = hypot(dc * dx, dl * dy)
                val t = time + run / 1000 / Climbs.tobler((nz - z) / run) * 60
                if (t < best[next]) {
                    best[next] = t
                    from[next] = way.toByte()
                    if (place[next] < 0) push(next) else rise(place[next])
                }
            }
        }
        if (best[end].isInfinite()) return null
        val path = arrayListOf(end)
        var at = end
        while (at != start) {
            val way = from[at].toInt()
            at -= DOWN[way] * width + ACROSS[way]
            path += at
        }
        path.reverse()
        return path to best[end]
    }

    private fun put(at: Int, pixel: Int) {
        queue[at] = pixel
        place[pixel] = at
    }

    private fun push(pixel: Int) {
        put(queued, pixel)
        rise(queued++)
    }

    // Moves the pixel at [start] of the heap up to where its minutes belong.
    private fun rise(start: Int) {
        val pixel = queue[start]
        var at = start
        while (at > 0) {
            val above = (at - 1) / 2
            if (best[queue[above]] <= best[pixel]) break
            put(at, queue[above])
            at = above
        }
        put(at, pixel)
    }

    // Takes out the pixel with the least minutes.
    private fun pop(): Int {
        val first = queue[0]
        place[first] = -1
        val last = queue[--queued]
        if (queued == 0) return first
        var at = 0
        while (true) {
            var below = 2 * at + 1
            if (below >= queued) break
            if (below + 1 < queued && best[queue[below + 1]] < best[queue[below]]) below++
            if (best[last] <= best[queue[below]]) break
            put(at, queue[below])
            at = below
        }
        put(at, last)
        return first
    }

    companion object {
        /** The memory a pixel takes: its height, its minutes, its two places in the queue and where it is come to from. */
        const val BYTES_A_PIXEL = 8 + 8 + 4 + 4 + 1

        // How many pixels to go on from between two looks at whether to stop.
        private const val LOOK_EVERY = 1024

        private val ACROSS = intArrayOf(-1, 0, 1, -1, 1, -1, 0, 1)
        private val DOWN = intArrayOf(-1, -1, -1, 0, 0, 1, 1, 1)
    }
}
