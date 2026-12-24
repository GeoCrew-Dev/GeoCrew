package org.geocrew.core.geology

import kotlin.math.abs
import org.geocrew.core.project.Shapes.Xy

/** The patterns of a drawing's rocks, a box of each with its name, in rows from [left] to [right] and from [top] down. */
internal class RockLegend(rocks: List<RockPattern>, private val chinese: Boolean, private val left: Double, right: Double, top: Double, width: TextWidth) {
    private class Box(val rock: RockPattern, val x: Double, val y: Double)

    private val boxes = ArrayList<Box>()

    /** Where what comes under it may begin. */
    val foot: Double

    init {
        var x = left
        var y = top + 5.0
        for (r in rocks) {
            val w = 9.0 + width(r.name(chinese), TEXT, false) + 4.0
            if (x + w > right && x > left) {
                x = left
                y += 6.5
            }
            boxes += Box(r, x, y)
            x += w
        }
        foot = if (rocks.isEmpty()) top + 4.0 else y + 6.0
    }

    /** Drawn with its patterns [size] times as large. */
    fun draw(paper: FigurePaper, inks: Inks, size: Double) = boxes.forEach { b ->
        val box = listOf(Xy(b.x, b.y), Xy(b.x + 8.0, b.y), Xy(b.x + 8.0, b.y + 4.6), Xy(b.x, b.y + 4.6))
        paper.fill(listOf(box), b.rock, inks.ink, Xy(b.x, b.y), size)
        paper.line(box + box.first(), 0.2, inks.ink)
        paper.text(b.rock.name(chinese), Xy(b.x + 9.0, b.y + 3.4), TEXT, inks.ink)
    }

    private companion object {
        const val TEXT = 2.6
    }
}

/** The heights at a drawing's side, at x [x]: from [low] to [high] metres, [unit] millimetres to one, a round number of them between two marks. */
internal class HeightSide(private val x: Double, low: Double, high: Double, unit: Double) {
    private val step: Double = STEPS.first { it * unit >= TEXT * 2 }
    private val first: Long = Math.floor(low / step + 1e-9).toLong()
    private val last: Long = Math.ceil(high / step - 1e-9).toLong().coerceAtLeast(first + 1)

    /** [y] says where a height stands on the paper. */
    fun draw(paper: FigurePaper, inks: Inks, width: TextWidth, y: (Double) -> Double) {
        paper.line(listOf(Xy(x, y(first * step)), Xy(x, y(last * step))), 0.25, inks.ink)
        for (k in first..last) {
            val at = y(k * step)
            paper.line(listOf(Xy(x - 1.0, at), Xy(x, at)), 0.25, inks.ink)
            val t = ColumnFigure.plain(k * step)
            paper.text(t, Xy(x - 1.6 - width(t, TEXT, false), at + TEXT * 0.36), TEXT, inks.ink)
        }
    }

    private companion object {
        const val TEXT = 2.6
        val STEPS: List<Double> = generateSequence(0.1) { it * 10 }.take(7).flatMap { sequenceOf(it, it * 2, it * 5) }.toList()
    }
}

/** Places along a drawing where something is written already. */
internal class Taken {
    private val at = ArrayList<Double>()

    /** Whether [x] is clear by [apart]; it is taken from then on when it is. */
    fun free(x: Double, apart: Double): Boolean = at.none { abs(it - x) < apart }.also { if (it) at += x }

    fun add(x: Double) {
        at += x
    }
}
