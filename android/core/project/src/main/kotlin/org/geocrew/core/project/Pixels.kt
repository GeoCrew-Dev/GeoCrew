package org.geocrew.core.project

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import org.geocrew.core.project.Shapes.Xy

/** Where places fall on a raster, and its value between the middles of its pixels. */
object Pixels {
    /**
     * Where [x], [y] (in the raster's CRS) falls on a raster of [width] by
     * [height] pixels laid out by GDAL's geotransform [transform]: its column
     * and line, with their fractions, from the top left corner, as x and y.
     * Null off the raster (its right and bottom edges are off), for a place
     * that is not a number and for a geotransform that cannot be turned round.
     */
    fun of(transform: List<Double>, width: Int, height: Int, x: Double, y: Double): Xy? {
        if (transform.size != 6 || !x.isFinite() || !y.isFinite()) return null
        val x0 = transform[0]
        val a = transform[1]
        val b = transform[2]
        val y0 = transform[3]
        val c = transform[4]
        val d = transform[5]
        val det = a * d - b * c
        if (det == 0.0 || !det.isFinite()) return null
        val dx = x - x0
        val dy = y - y0
        val column = (d * dx - b * dy) / det
        val line = (a * dy - c * dx) / det
        return if (column >= 0 && line >= 0 && column < width && line < height) Xy(column + 0.0, line + 0.0) else null
    }

    /** The place of the middle of pixel [column], [line] by geotransform [transform]. */
    fun centre(transform: List<Double>, column: Int, line: Int): Xy = Xy(
        transform[0] + (column + 0.5) * transform[1] + (line + 0.5) * transform[2],
        transform[3] + (column + 0.5) * transform[4] + (line + 0.5) * transform[5],
    )

    /**
     * The pixels (column to line) whose values [bilinear] weighs at [column],
     * [line] on a raster of [width] by [height]: the pixel it lies in and the
     * three whose middles round the place with it, kept on the raster at its
     * edges (an edge pixel stands in for the one past it).
     */
    fun around(column: Double, line: Double, width: Int, height: Int): List<Pair<Int, Int>> {
        val c0 = floor(column - 0.5).toInt()
        val l0 = floor(line - 0.5).toInt()
        val cs = listOf(c0, c0 + 1).map { it.coerceIn(0, width - 1) }
        val ls = listOf(l0, l0 + 1).map { it.coerceIn(0, height - 1) }
        return ls.flatMap { l -> cs.map { c -> c to l } }.distinct()
    }

    /**
     * The value at [column], [line] (from the top left, with fractions) of a
     * raster of [width] by [height], weighed from the four pixels whose
     * middles are round it by how near it lies to each (bilinear), with
     * [value] giving a pixel's value or null where it has no data. Within half
     * a pixel of an edge the edge pixels stand in for those past it, so the
     * value there is level towards the edge. Next to a pixel with no data the
     * value is that of the pixel the place lies in, as it is; null when that
     * pixel has no data or the place is off the raster.
     */
    fun bilinear(column: Double, line: Double, width: Int, height: Int, value: (Int, Int) -> Double?): Double? {
        if (!(column >= 0 && line >= 0 && column < width && line < height)) return null
        val own = value(floor(column).toInt(), floor(line).toInt()) ?: return null
        val u = column - 0.5
        val v = line - 0.5
        val c0 = floor(u).toInt()
        val l0 = floor(v).toInt()
        val fx = u - c0
        val fy = v - l0
        fun at(c: Int, l: Int): Double? = value(c.coerceIn(0, width - 1), l.coerceIn(0, height - 1))
        val z00 = at(c0, l0) ?: return own
        val z10 = at(c0 + 1, l0) ?: return own
        val z01 = at(c0, l0 + 1) ?: return own
        val z11 = at(c0 + 1, l0 + 1) ?: return own
        return (z00 * (1 - fx) + z10 * fx) * (1 - fy) + (z01 * (1 - fx) + z11 * fx) * fy
    }

    /** The column and line of [x], [y] by geotransform [transform], on the raster or off it; null when it cannot be turned round. */
    fun space(transform: List<Double>, x: Double, y: Double): Xy? {
        if (transform.size != 6 || !x.isFinite() || !y.isFinite()) return null
        val det = transform[1] * transform[5] - transform[2] * transform[4]
        if (det == 0.0 || !det.isFinite()) return null
        val dx = x - transform[0]
        val dy = y - transform[3]
        return Xy((transform[5] * dx - transform[2] * dy) / det, (transform[1] * dy - transform[4] * dx) / det)
    }

    /** Takes columns [from] to [to] of line [line]. */
    fun interface Run {
        fun take(line: Int, from: Int, to: Int)
    }

    /**
     * The pixels of a raster of [width] by [height] laid out by [transform]
     * whose middles lie within one of [areas] (each an area's rings, outer
     * first then holes, in the raster's CRS; inside by crossings, so a hole's
     * middle is out), as runs along the lines given to [run]: each pixel
     * once, line by line, left to right. A middle exactly on an edge may fall
     * either side.
     */
    fun within(transform: List<Double>, width: Int, height: Int, areas: List<List<List<Xy>>>, run: Run) {
        if (width <= 0 || height <= 0) return
        // Worked out on the raster, where a pixel is one by one: the edges each area's lines of middles cross, and where.
        val crossings = areas.map { rings -> crossings(transform, height, rings) }
        val lines = crossings.flatMap { it.keys }.toSortedSet()
        for (line in lines) {
            val runs = ArrayList<IntRange>()
            for (area in crossings) {
                val xs = area[line]?.sorted() ?: continue
                for (k in 0 until xs.size - 1 step 2) {
                    // The columns c with xs[k] <= c + 0.5 < xs[k + 1].
                    val from = maxOf(0.0, ceil(xs[k] - 0.5))
                    val to = minOf(width - 1.0, ceil(xs[k + 1] - 0.5) - 1)
                    if (from <= to) runs += from.toInt()..to.toInt()
                }
            }
            // Areas that overlap give a pixel once.
            runs.sortBy { it.first }
            var from = -1
            var to = -2
            for (r in runs) {
                if (r.first > to + 1) {
                    if (from <= to) run.take(line, from, to)
                    from = r.first
                    to = r.last
                } else {
                    to = maxOf(to, r.last)
                }
            }
            if (from <= to) run.take(line, from, to)
        }
    }

    // Where the edges of [rings] cross the middle of each line of a raster [height] high laid out by [transform], in columns, by line.
    private fun crossings(transform: List<Double>, height: Int, rings: List<List<Xy>>): Map<Int, List<Double>> {
        val found = HashMap<Int, MutableList<Double>>()
        for (ring in rings) {
            if (ring.size < 3) continue
            val on = ring.map { space(transform, it.x, it.y) ?: return emptyMap() }
            var a = on.last()
            for (b in on) {
                // The lines whose middles the edge passes: one end above or on the middle, the other below it.
                val low = minOf(a.y, b.y)
                val high = maxOf(a.y, b.y)
                val first = maxOf(0.0, ceil(low - 0.5))
                val last = minOf(height - 1.0, ceil(high - 0.5) - 1)
                if (first <= last) for (line in first.toInt()..last.toInt()) {
                    found.getOrPut(line) { ArrayList() } += (b.x - a.x) * (line + 0.5 - a.y) / (b.y - a.y) + a.x
                }
                a = b
            }
        }
        return found
    }

    /**
     * The pixels of a raster of [width] by [height] whose middles lie within
     * [metres] of the place at [column], [line] (from the top left, with
     * fractions), its pixels [dx] metres wide and [dy] high on the ground, and
     * the pixel the place lies in whatever [metres], as runs along the lines
     * given to [run], each pixel once; those off the raster are left out. None
     * for a place off the raster.
     */
    fun near(column: Double, line: Double, metres: Double, dx: Double, dy: Double, width: Int, height: Int, run: Run) {
        if (!(column >= 0 && line >= 0 && column < width && line < height)) return
        val own = floor(column).toInt()
        val ownLine = floor(line).toInt()
        val across = ceil(metres / dx).toInt() + 1
        val down = ceil(metres / dy).toInt() + 1
        for (l in maxOf(0, ownLine - down)..minOf(height - 1, ownLine + down)) {
            var from = -1
            var to = -2
            for (c in maxOf(0, own - across)..minOf(width - 1, own + across)) {
                if ((c == own && l == ownLine) || hypot((c + 0.5 - column) * dx, (l + 0.5 - line) * dy) <= metres) {
                    if (from < 0) from = c
                    to = c
                }
            }
            if (from in 0..to) run.take(l, from, to)
        }
    }

    /** How many pixels [near] looks at round a place, at most: the box round the circle. */
    fun nearBox(metres: Double, dx: Double, dy: Double): Long =
        (2L * (ceil(metres / dx).toLong() + 1) + 1) * (2L * (ceil(metres / dy).toLong() + 1) + 1)
}
