package org.geocrew.core.style

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.geocrew.core.project.Shapes.Xy

/**
 * What stands along a line to say what it is of: the teeth of a thrust, the
 * ticks of a normal fault, the arrows of a strike-slip one, the dots of an
 * unconformity. Teeth, ticks and dots stand on one side, the right as the
 * line was drawn unless its style says the left. Drawn by us, copied from no
 * standard's plates. [key] names it in a style; [every] is from one to the
 * next, as times how high they are.
 */
enum class LineMark(val key: String, val every: Double, val sided: Boolean) {
    /** Triangles on the block that was pushed over the other. */
    THRUST("thrust", 3.6, true),

    /** Short strokes on the block that went down. */
    NORMAL("normal", 2.4, true),

    /** Half arrows on both sides: the other side went to the left. */
    LEFT_SLIP("left_slip", 9.0, false),

    /** Half arrows on both sides: the other side went to the right. */
    RIGHT_SLIP("right_slip", 9.0, false),

    /** Dots on the side of the younger beds. */
    UNCONFORMITY("unconformity", 2.0, true),
    ;

    /** One of the marks: [ring] filled, or a line through it. */
    class Shape(val ring: List<Xy>, val filled: Boolean)

    /** One mark for a line going right, y down as on paper, with its middle at 0 and [high] high; on the line's left with [left]. */
    private fun one(high: Double, left: Boolean): List<Shape> {
        val side = if (left) -1 else 1
        fun at(vararg p: Pair<Double, Double>) = p.map { (x, y) -> Xy(x * high, y * high * side) }
        // An arrow [way] along the line at [off] from it, its barb on the outer side.
        fun arrow(way: Int, off: Double) = at(-1.6 * way to off, 1.6 * way to off, 0.8 * way to off * 1.75)
        return when (this) {
            THRUST -> listOf(Shape(at(-0.6 to 0.0, 0.6 to 0.0, 0.0 to 1.0), true))
            NORMAL -> listOf(Shape(at(0.0 to 0.0, 0.0 to 1.0), false))
            UNCONFORMITY -> listOf(Shape((0 until 10).map { k -> (k * Math.PI / 5).let { Xy(high * 0.27 * cos(it), high * (0.6 * side + 0.27 * sin(it))) } }, true))
            // Seen across the line, its left going forward is what lies there going right.
            RIGHT_SLIP -> listOf(Shape(at(*pairs(arrow(1, -0.55), high)), false), Shape(at(*pairs(arrow(-1, 0.55), high)), false))
            LEFT_SLIP -> listOf(Shape(at(*pairs(arrow(-1, -0.55), high)), false), Shape(at(*pairs(arrow(1, 0.55), high)), false))
        }
    }

    // Arrows are the same whichever side is asked for.
    private fun pairs(points: List<Xy>, high: Double) = points.map { it.x / high to it.y / high }.toTypedArray()

    /**
     * The marks along [line], y down, each [high] high, on its right as it
     * goes or with [left] on its left; none on a line too short for one.
     * They follow its bends: a tooth's foot lies on the line at both ends.
     */
    fun along(line: List<Xy>, high: Double, left: Boolean = false): List<Shape> {
        if (high <= 0) return emptyList()
        val lengths = line.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }
        val whole = lengths.sum()
        val step = every * high
        // As many as fit with half a step before the first and after the last, spread evenly; a short line still gets one.
        val count = if (whole >= step) (whole / step).toInt() else if (whole >= high * 1.2) 1 else 0
        if (count == 0 || !whole.isFinite()) return emptyList()
        val shapes = one(high, left && sided)
        val out = ArrayList<Shape>(minOf(count, MOST) * shapes.size)
        var i = 0
        var before = 0.0
        fun place(s: Double): Xy {
            while (i < lengths.size - 1 && before + lengths[i] < s) before += lengths[i++]
            while (i > 0 && before > s) before -= lengths[--i]
            val t = if (lengths[i] == 0.0) 0.0 else ((s - before) / lengths[i]).coerceIn(0.0, 1.0)
            return Xy(line[i].x + (line[i + 1].x - line[i].x) * t, line[i].y + (line[i + 1].y - line[i].y) * t)
        }
        for (k in 0 until minOf(count, MOST)) {
            val s = whole * (k + 0.5) / count
            val reach = minOf(0.6 * high, whole / 2)
            val (a, b) = place(s - reach) to place(s + reach)
            val far = hypot(b.x - a.x, b.y - a.y)
            // Folded back on itself there: no way to stand on.
            if (far < reach * 0.2) continue
            val (c, d) = (b.x - a.x) / far to (b.y - a.y) / far
            val middle = Xy((a.x + b.x) / 2, (a.y + b.y) / 2)
            for (shape in shapes) out += Shape(shape.ring.map { p -> Xy(middle.x + p.x * c - p.y * d, middle.y + p.x * d + p.y * c) }, shape.filled)
        }
        return out
    }

    companion object {
        // A line of a whole country zoomed out has no use for more.
        private const val MOST = 5_000

        /** How high marks are on a line [width] wide, in the same unit: seen beside a thin line, in keeping with a wide one. */
        fun height(width: Double, least: Double): Double = maxOf(width * 2.2, least)

        /** The mark a style names [key]; null for none, or for one this app does not know. */
        fun of(key: String?): LineMark? = entries.firstOrNull { it.key == key }
    }
}
