package org.geocrew.core.project

import kotlin.math.ceil
import org.geocrew.core.project.Shapes.Xy

/** Square cells over a box in a plane (a projection in metres). */
object Grid {
    /** A cell: its row from 1 at the top, its column from 1 at the left, and its ring, closed, anticlockwise. */
    data class Cell(val row: Int, val column: Int, val ring: List<Xy>)

    // How many of [size] cover [width]; one more for a hair ([Cuts.LEAST]) that a box out of another CRS is wider would hold nothing.
    private fun across(width: Double, size: Double): Double = ceil((width - Cuts.LEAST) / size).coerceAtLeast(1.0)

    /** How many cells of [size] cover [box]: whole cells from its lower left, at least one each way. */
    fun count(box: Shapes.Box, size: Double): Long {
        val columns = across(box.maxX - box.minX, size).toLong()
        val rows = across(box.maxY - box.minY, size).toLong()
        return if (columns > Limits.FEATURES || rows > Limits.FEATURES) Long.MAX_VALUE else columns * rows
    }

    /**
     * Cells of [size] metres covering [box], starting at its lower left corner
     * (the last row and column reach past it); null for more than [Limits.FEATURES].
     */
    fun cells(box: Shapes.Box, size: Double): List<Cell>? {
        if (count(box, size) > Limits.FEATURES) return null
        val columns = across(box.maxX - box.minX, size).toInt()
        val rows = across(box.maxY - box.minY, size).toInt()
        val out = ArrayList<Cell>(rows * columns)
        for (r in 0 until rows) for (c in 0 until columns) {
            // Each corner from the box's corner by whole steps, so the cells share their edges exactly.
            val x0 = box.minX + c * size
            val x1 = box.minX + (c + 1) * size
            val y1 = box.minY + (rows - r) * size
            val y0 = box.minY + (rows - r - 1) * size
            out += Cell(r + 1, c + 1, listOf(Xy(x0, y0), Xy(x1, y0), Xy(x1, y1), Xy(x0, y1), Xy(x0, y0)))
        }
        return out
    }
}
