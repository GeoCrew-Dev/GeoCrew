package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

/**
 * A line made ready to be looked at many times: with the box round every run
 * of [LENGTH] of its segments, whose segments lie near each other as a line
 * goes on. A contour of thousands of corners asked where it comes near a
 * place answers from the few runs there; what it answers is what going
 * through every segment would.
 */
class Runs(val line: List<Xy>) {
    /** The box round all of it; null for a line of no position. */
    val box: Box? = Shapes.box(line)

    /** How many segments it has: segment i goes from position i to the next. */
    val segments: Int = max(0, line.size - 1)

    internal val boxes: List<Box> = (0 until segments step LENGTH).map { from -> Shapes.box(line.subList(from, min(from + LENGTH, segments) + 1))!! }

    internal fun run(k: Int): IntRange = k * LENGTH until min((k + 1) * LENGTH, segments)

    /** Each segment whose box meets [near], by its number. */
    inline fun near(near: Box, use: (Int) -> Unit) {
        for (k in runsAt(near)) for (i in segmentsOf(k)) if (around(line[i], line[i + 1]).meets(near)) use(i)
    }

    @PublishedApi internal fun runsAt(near: Box): List<Int> = boxes.indices.filter { boxes[it].meets(near) }

    @PublishedApi internal fun segmentsOf(k: Int): IntRange = run(k)

    /** How far [p] is from the closest place on it, or [within] when that is farther or as far. */
    fun distance(p: Xy, within: Double = Double.POSITIVE_INFINITY): Double {
        var d = within
        if (line.size == 1) return min(d, kotlin.math.hypot(p.x - line[0].x, p.y - line[0].y))
        for (k in boxes.indices) {
            if (Nearest.boxDistance(p, boxes[k]) >= d) continue
            for (i in run(k)) d = min(d, Nearest.segment(p, line[i], line[i + 1]))
        }
        return d
    }

    /** Whether a line from [p] to the right, without end, meets an odd number of its segments. */
    internal fun oddRightOf(p: Xy): Boolean {
        var odd = false
        for (k in boxes.indices) {
            val b = boxes[k]
            // To the right of the whole run, by more than reckoning where a segment is met could be off.
            if (p.y < b.minY || p.y >= b.maxY || p.x > b.maxX + 1e-9 * max(1.0, abs(b.maxX))) continue
            for (i in run(k)) {
                val a = line[i]
                val c = line[i + 1]
                if ((c.y > p.y) != (a.y > p.y) && p.x < (a.x - c.x) * (p.y - c.y) / (a.y - c.y) + c.x) odd = !odd
            }
        }
        return odd
    }

    companion object {
        const val LENGTH = 32

        fun around(a: Xy, b: Xy) = Box(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
    }
}

/** Areas, each given by its rings (the outer first, holes after; [Shapes.areas]), made ready to be asked of many places which lie in them ([Shapes.inAreas]). */
class Ground(areas: List<List<List<Xy>>>) {
    /** The rings of each area, each closed: ending where it began. */
    val areas: List<List<Runs>> = areas.map { rings -> rings.map { r -> Runs(if (r.size > 1 && r.first() != r.last()) r + r.first() else r) } }

    // A ring of one or two corners holds nothing.
    private val held = areas.mapIndexed { k, rings -> this.areas[k].filterIndexed { i, _ -> rings[i].size >= 3 } }

    /** Whether [p] lies on an edge of one of them, but for what rounding makes. */
    fun edgeAt(p: Xy): Boolean {
        val tolerance = 1e-12 * max(1.0, max(abs(p.x), abs(p.y)))
        return areas.any { rings -> rings.any { it.distance(p, tolerance) < tolerance } }
    }

    /** Whether [p] lies in one of them; on an edge, it may fall either way ([edgeAt]). */
    fun holds(p: Xy): Boolean = held.any { rings -> rings.count { it.oddRightOf(p) } % 2 == 1 }
}
