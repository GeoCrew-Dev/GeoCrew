package org.geocrew.core.project

/**
 * Pixels wanted of a raster, as runs along its lines, each for an owner (an
 * area or a point by its number), kept by the squares of [SIDE] by [SIDE]
 * pixels they lie in, so that each square is read at once and never more than
 * [SIDE] × [SIDE] numbers are held ([Square]). Owners may want the same pixel.
 */
class PixelRuns {
    /** A run for [owner]: columns [from] to [to] of line [line]. */
    fun interface Each {
        fun run(owner: Int, line: Int, from: Int, to: Int)
    }

    private val found = LinkedHashMap<Long, Square>()

    /** How many pixels are wanted, one wanted by two owners counted twice. */
    var size: Long = 0
        private set

    /** The squares that hold a wanted pixel. */
    val squares: Collection<Square> get() = found.values

    /** Wants columns [from] to [to] (none when [to] is less) of line [line], all on the raster, for [owner]. */
    fun add(owner: Int, line: Int, from: Int, to: Int) {
        require(line >= 0 && from >= 0) { "on the raster" }
        var start = from
        while (start <= to) {
            val end = minOf(to, start / SIDE * SIDE + SIDE - 1)
            found.getOrPut((line / SIDE).toLong() shl 32 or (start / SIDE).toLong()) { Square() }.add(owner, line, start, end)
            size += end - start + 1
            start = end + 1
        }
    }

    /** The runs in one square: [size] pixels, between columns [left] and [right] and lines [top] and [bottom]. */
    class Square internal constructor() {
        private var runs = IntArray(16)
        private var used = 0
        var size: Long = 0
            private set
        var left = Int.MAX_VALUE
            private set
        var right = -1
            private set
        var top = Int.MAX_VALUE
            private set
        var bottom = -1
            private set

        internal fun add(owner: Int, line: Int, from: Int, to: Int) {
            if (used + 4 > runs.size) runs = runs.copyOf(runs.size * 2)
            runs[used++] = owner
            runs[used++] = line
            runs[used++] = from
            runs[used++] = to
            size += to - from + 1
            left = minOf(left, from)
            right = maxOf(right, to)
            top = minOf(top, line)
            bottom = maxOf(bottom, line)
        }

        /**
         * Whether to read the box round the pixels in one go, rather than each
         * by itself: whichever takes less work, a pixel by itself coming to
         * about [ONE_BY_ONE] in a block and a block to [BLOCK_START] before its first.
         */
        val asBlock: Boolean
            get() = BLOCK_START + (right - left + 1).toLong() * (bottom - top + 1) < size * ONE_BY_ONE

        fun forEach(each: Each) {
            for (i in 0 until used step 4) each.run(runs[i], runs[i + 1], runs[i + 2], runs[i + 3])
        }
    }

    companion object {
        /** How many pixels a square is wide and high: a million numbers at most at once. */
        const val SIDE = 1000

        // Measured with GDAL 3.12.4: 500 pixels by themselves take 10 to 100 ms, a block of a million 20 to 40 ms, the smallest block 4 ms.
        private const val ONE_BY_ONE = 1000L
        private const val BLOCK_START = 200_000L
    }
}
