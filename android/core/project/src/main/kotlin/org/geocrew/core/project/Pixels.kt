package org.geocrew.core.project

import kotlin.math.floor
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
}
