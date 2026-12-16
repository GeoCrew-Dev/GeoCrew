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

    /**
     * How many pixels of a raster of [width] by [height] laid out by
     * [transform] lie in the box on the raster that [areas] (each an area's
     * rings, outer first, in the raster's CRS) reach: the most [within] looks at.
     */
    fun boxCells(transform: List<Double>, width: Int, height: Int, areas: List<List<List<Xy>>>): Long =
        window(transform, width, height, areas)?.let { (c0, c1, l0, l1) -> (c1 - c0 + 1).toLong() * (l1 - l0 + 1) } ?: 0L

    // The first and last column and line of the pixels the outer rings of [areas] reach, kept on the raster; null when they miss it.
    private fun window(transform: List<Double>, width: Int, height: Int, areas: List<List<List<Xy>>>): List<Int>? {
        val corners = areas.flatMap { it.firstOrNull().orEmpty() }.mapNotNull { space(transform, it.x, it.y) }
        if (corners.isEmpty() || width <= 0 || height <= 0) return null
        val c0 = maxOf(0, floor(corners.minOf { it.x }).toInt())
        val c1 = minOf(width - 1, ceil(corners.maxOf { it.x }).toInt())
        val l0 = maxOf(0, floor(corners.minOf { it.y }).toInt())
        val l1 = minOf(height - 1, ceil(corners.maxOf { it.y }).toInt())
        return if (c0 > c1 || l0 > l1) null else listOf(c0, c1, l0, l1)
    }

    /**
     * The pixels (column to line) of a raster of [width] by [height] laid out
     * by [transform] whose middles lie within one of [areas] (each an area's
     * rings, outer first then holes, in the raster's CRS; inside by crossings,
     * so a hole's middle is out), each once, row by row. A middle exactly on
     * an edge may fall either side.
     */
    fun within(transform: List<Double>, width: Int, height: Int, areas: List<List<List<Xy>>>): List<Pair<Int, Int>> {
        val (c0, c1, l0, l1) = window(transform, width, height, areas) ?: return emptyList()
        val found = ArrayList<Pair<Int, Int>>()
        for (line in l0..l1) for (column in c0..c1) {
            val p = centre(transform, column, line)
            if (areas.any { inRings(p, it) }) found += column to line
        }
        return found
    }

    // Whether [p] lies within [rings], counted by crossings over all of them.
    private fun inRings(p: Xy, rings: List<List<Xy>>): Boolean {
        var inside = false
        for (ring in rings) {
            if (ring.size < 3) continue
            var j = ring.size - 1
            for (i in ring.indices) {
                val a = ring[i]
                val b = ring[j]
                if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
                j = i
            }
        }
        return inside
    }

    /**
     * The pixels (column to line) of a raster of [width] by [height] whose
     * middles lie within [metres] of the place at [column], [line] (from the
     * top left, with fractions), its pixels [dx] metres wide and [dy] high on
     * the ground: the pixel the place lies in first, whatever [metres], then
     * the rest row by row; those off the raster are left out. Empty for a
     * place off the raster.
     */
    fun near(column: Double, line: Double, metres: Double, dx: Double, dy: Double, width: Int, height: Int): List<Pair<Int, Int>> {
        if (!(column >= 0 && line >= 0 && column < width && line < height)) return emptyList()
        val own = floor(column).toInt() to floor(line).toInt()
        val across = ceil(metres / dx).toInt() + 1
        val down = ceil(metres / dy).toInt() + 1
        val found = mutableListOf(own)
        for (l in maxOf(0, own.second - down)..minOf(height - 1, own.second + down)) {
            for (c in maxOf(0, own.first - across)..minOf(width - 1, own.first + across)) {
                if (c to l == own) continue
                if (hypot((c + 0.5 - column) * dx, (l + 0.5 - line) * dy) <= metres) found += c to l
            }
        }
        return found
    }

    /** How many pixels [near] looks at round a place, at most: the box round the circle. */
    fun nearBox(metres: Double, dx: Double, dy: Double): Long =
        (2L * (ceil(metres / dx).toLong() + 1) + 1) * (2L * (ceil(metres / dy).toLong() + 1) + 1)
}
