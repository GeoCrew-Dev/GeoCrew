package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * A profile's chart worked out before it is drawn: what of a layer it shows,
 * how large, where its marks stand. Heights and chainages are in metres, places
 * on the chart in pixels from its top left corner.
 */
object ProfileChart {
    /** A place along a line: how far along it lies, its height (null for none) and which of the layer's features it is. */
    data class Point(val chainage: Double, val height: Double?, val index: Int)

    /** The names the profile tool gives its field of chainages, a number after them when the layer had one. */
    val CHAINAGE_NAMES = listOf("里程_米", "chainage_m")

    // What the tool that moves points onto a line puts after its chainages: how far off the line they were, no heights.
    private val OFF_NAMES = listOf("离线_米", "off_m")

    /** How many times heights can be drawn larger than lengths, besides as large as fits. */
    val EXAGGERATIONS = listOf(1, 2, 5, 10)

    // What "as large as fits" picks from.
    private val STEPS = listOf(1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0)

    /**
     * The fields a layer's profile is drawn from, its chainages and its
     * heights: the last field named as the profile tool names its chainages
     * with a field of numbers after it that is no distance off the line. Null
     * for a layer with none. [fields]
     * are its fields' names in order, each with whether it holds numbers.
     */
    fun fields(fields: List<Pair<String, Boolean>>): Pair<String, String>? =
        fields.zipWithNext().lastOrNull { (a, b) -> a.second && b.second && a.first.isNamed(CHAINAGE_NAMES) && !b.first.isNamed(OFF_NAMES) }
            ?.let { (a, b) -> a.first to b.first }

    // One of [names], with a number after it when the layer had one so called.
    private fun String.isNamed(names: List<String>) = names.any { startsWith(it) && drop(it.length).all(Char::isDigit) }

    /** The parts [points] make, in their order: each line's part starts again from its own start, so a chainage below the one before begins the next. */
    fun sections(points: List<Point>): List<List<Point>> {
        val found = ArrayList<MutableList<Point>>()
        for (p in points) {
            if (!p.chainage.isFinite()) continue
            val last = found.lastOrNull()
            if (last == null || p.chainage < last.last().chainage) found += arrayListOf(p) else last += p
        }
        return found
    }

    /** The stretches of [section] with heights all along: a line is drawn through each, and none across a gap. */
    fun pieces(section: List<Point>): List<List<Point>> {
        val found = ArrayList<MutableList<Point>>()
        var open = false
        for (p in section) {
            if (p.height == null || !p.height.isFinite()) { open = false; continue }
            if (open) found.last() += p else found += arrayListOf(p)
            open = true
        }
        return found
    }

    /**
     * [piece] with no more points than show when [across] pixels make a metre:
     * of those in one column of pixels the first, the lowest, the highest and
     * the last, in their order, so that no peak is lost.
     */
    fun thin(piece: List<Point>, across: Double): List<Point> {
        if (piece.size <= 4) return piece
        val kept = ArrayList<Point>()
        var from = 0
        while (from < piece.size) {
            val column = floor(piece[from].chainage * across)
            var to = from
            var low = from
            var high = from
            while (to + 1 < piece.size && floor(piece[to + 1].chainage * across) == column) {
                to++
                if (piece[to].height!! < piece[low].height!!) low = to
                if (piece[to].height!! > piece[high].height!!) high = to
            }
            for (i in sortedSetOf(from, low, high, to)) kept += piece[i]
            from = to + 1
        }
        return kept
    }

    /** Round numbers (1, 2 or 5 and noughts apart) from [from] to [to], [most] of them at most; the one number when the two are the same. */
    fun ticks(from: Double, to: Double, most: Int): List<Double> {
        if (!from.isFinite() || !to.isFinite() || to < from || most < 1) return emptyList()
        if (to == from) return listOf(from)
        val step = step(from, to, most)
        // Counted, not added up, so that the marks stay round numbers.
        val first = ceil(from / step - 1e-9)
        val last = floor(to / step + 1e-9)
        return (0..(last - first).toInt()).map { (first + it) * step + 0.0 }
    }

    /** How many decimals the numbers [ticks] gives need to tell them apart. */
    fun decimals(from: Double, to: Double, most: Int): Int =
        if (!(to > from) || most < 1) 0 else maxOf(0, -floor(log10(step(from, to, most)) + 1e-9).toInt())

    private fun step(from: Double, to: Double, most: Int): Double {
        val rough = (to - from) / most
        val ten = 10.0.pow(floor(log10(rough)))
        return listOf(1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0).map { it * ten }.first { floor(to / it + 1e-9) - ceil(from / it - 1e-9) + 1 <= most }
    }

    /**
     * A section's chart [width] by [height] pixels: from chainage [start], one
     * metre along [across] pixels and one metre up [up] pixels, the height
     * [base] at its bottom edge.
     */
    class Frame(val start: Double, val end: Double, val base: Double, val across: Double, val up: Double, val width: Double, val height: Double) {
        /** How many times larger heights are drawn than lengths. */
        val exaggeration: Double get() = up / across

        /** The height at the chart's top edge. */
        val top: Double get() = base + height / up

        fun x(chainage: Double): Double = (chainage - start) * across
        fun y(metres: Double): Double = height - (metres - base) * up
    }

    /**
     * The chart of [section] in [width] by [height] pixels with heights drawn
     * [exaggeration] times as large as lengths, or as large as fits (up to 100
     * times) when null. The whole section always shows: where its heights
     * would not fit, both are drawn smaller and the chart does not fill the
     * width. Null when no point has a height or there is no room.
     */
    fun frame(section: List<Point>, width: Double, height: Double, exaggeration: Double? = null): Frame? {
        val heights = section.mapNotNull { p -> p.height?.takeIf { it.isFinite() } }
        if (heights.isEmpty() || !(width > 0) || !(height > 0)) return null
        val low = heights.min()
        val high = heights.max()
        val start = section.first().chainage
        val end = section.last().chainage
        // A section of one place still needs a width in metres; the heights get a little room above and below.
        val length = (end - start).takeIf { it > 0 } ?: 1.0
        val tall = (high - low) * ROOM
        val full = width / length
        val times = exaggeration ?: if (tall == 0.0) 1.0 else STEPS.lastOrNull { tall * full * it <= height } ?: 1.0
        val across = if (tall * full * times <= height) full else height / (tall * times)
        val up = across * times
        return Frame(start, end, (low + high) / 2 - height / up / 2, across, up, width, height)
    }

    private const val ROOM = 1.1

    /** Which of [section]'s points lies nearest [chainage]; -1 for none. */
    fun nearest(section: List<Point>, chainage: Double): Int = section.indices.minByOrNull { abs(section[it].chainage - chainage) } ?: -1
}
