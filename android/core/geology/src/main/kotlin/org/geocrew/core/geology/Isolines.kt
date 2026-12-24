package org.geocrew.core.geology

import kotlin.math.sqrt
import org.geocrew.core.project.Shapes.Xy

/** Values on a square grid: [columns] by [rows] places [step] apart from ([x0], [y0]), a row after another, each [down] from the one before it or up. NaN for none. */
class ValueGrid(val x0: Double, val y0: Double, val step: Double, val columns: Int, val rows: Int, val values: DoubleArray, val down: Boolean = false) {
    val highest: Double get() = values.maxOrNull() ?: 0.0
}

/** Lines of equal value through a grid. */
object Isolines {
    /**
     * The lines along which [grid] is [level], straight across each cell
     * (marching squares): a closed one ends where it began, one that leaves
     * the grid ends at its edge. Where a cell's corners are high and low in
     * turn, its middle says which way the lines go. A cell with a corner that has no value has no line.
     */
    fun at(grid: ValueGrid, level: Double): List<List<Xy>> {
        val w = grid.columns
        // An edge by its place: twice the corner it starts from, and one more for the one going down the rows.
        val places = HashMap<Int, Xy>()
        val next = HashMap<Int, MutableList<Int>>()
        fun value(c: Int, r: Int) = grid.values[r * w + c]
        fun edge(c: Int, r: Int, down: Boolean): Int {
            val key = 2 * (r * w + c) + if (down) 1 else 0
            places.getOrPut(key) {
                val a = value(c, r)
                val b = if (down) value(c, r + 1) else value(c + 1, r)
                val t = (level - a) / (b - a)
                Xy(grid.x0 + (c + if (down) 0.0 else t) * grid.step, grid.y0 + (r + if (down) t else 0.0) * if (grid.down) -grid.step else grid.step)
            }
            return key
        }
        fun join(a: Int, b: Int) {
            next.getOrPut(a) { ArrayList(2) } += b
            next.getOrPut(b) { ArrayList(2) } += a
        }
        for (r in 0 until grid.rows - 1) for (c in 0 until w - 1) {
            if (value(c, r).isNaN() || value(c + 1, r).isNaN() || value(c + 1, r + 1).isNaN() || value(c, r + 1).isNaN()) continue
            val a = value(c, r) >= level
            val b = value(c + 1, r) >= level
            val d = value(c + 1, r + 1) >= level
            val e = value(c, r + 1) >= level
            if (a == b && b == d && d == e) continue
            val top by lazy { edge(c, r, false) }
            val right by lazy { edge(c + 1, r, true) }
            val bottom by lazy { edge(c, r + 1, false) }
            val left by lazy { edge(c, r, true) }
            if (a != b && b != d && d != e) {
                val high = (value(c, r) + value(c + 1, r) + value(c + 1, r + 1) + value(c, r + 1)) / 4 >= level
                if (high == a) { join(top, right); join(bottom, left) } else { join(top, left); join(bottom, right) }
                continue
            }
            val crossed = buildList {
                if (a != b) add(top)
                if (b != d) add(right)
                if (d != e) add(bottom)
                if (e != a) add(left)
            }
            join(crossed[0], crossed[1])
        }
        val lines = ArrayList<List<Xy>>()
        fun follow(from: Int) {
            val line = ArrayList<Xy>()
            var here = from
            while (true) {
                line += places.getValue(here)
                val on = next[here]?.removeLastOrNull() ?: break
                next.getValue(on).remove(here)
                here = on
            }
            if (line.size > 1) lines += line
        }
        // Those that leave the grid from their ends, then the closed ones.
        for (key in next.keys.sorted()) if (next.getValue(key).size == 1) follow(key)
        for (key in next.keys.sorted()) if (next.getValue(key).isNotEmpty()) follow(key)
        return lines
    }

    /** The parts of [line] within [radius] of (0, 0), ending on the circle where it leaves it. */
    fun withinCircle(line: List<Xy>, radius: Double): List<List<Xy>> {
        val out = ArrayList<List<Xy>>()
        var part = ArrayList<Xy>()
        fun end() {
            if (part.size > 1) out += part
            part = ArrayList()
        }
        for ((a, b) in line.zipWithNext()) {
            // |a + t (b − a)| = radius, for t from a to b.
            val dx = b.x - a.x
            val dy = b.y - a.y
            val square = dx * dx + dy * dy
            val half = a.x * dx + a.y * dy
            val root = half * half - square * (a.x * a.x + a.y * a.y - radius * radius)
            if (square == 0.0) continue
            val from = if (root > 0) maxOf(0.0, (-half - sqrt(root)) / square) else 1.0
            val to = if (root > 0) minOf(1.0, (-half + sqrt(root)) / square) else 0.0
            if (from >= to) {
                end()
                continue
            }
            if (from > 0) end()
            if (part.isEmpty()) part.add(Xy(a.x + dx * from, a.y + dy * from))
            part.add(if (to == 1.0) b else Xy(a.x + dx * to, a.y + dy * to))
            if (to < 1) end()
        }
        end()
        return out
    }

    /**
     * Round numbers from [least] on up to [highest] to draw lines at, no more
     * than [most]: every 1, 2 or 5 times a power of ten, never closer than
     * [least]. Empty when even the first is past [highest].
     */
    fun levels(highest: Double, least: Double, most: Int = 6): List<Double> {
        if (!highest.isFinite() || highest < least) return emptyList()
        val step = Rounds.steps(least).first { highest / it < most + 1 }
        return generateSequence(1) { it + 1 }.map { it * step }.takeWhile { it <= highest }.toList()
    }
}
