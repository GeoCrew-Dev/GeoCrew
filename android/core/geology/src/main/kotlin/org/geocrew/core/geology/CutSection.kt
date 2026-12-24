package org.geocrew.core.geology

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Xy

/** A line drawn across a map to cut a section along, straight or bent, in metres with x to the east and y to the north. */
class CutLine(places: List<Xy>) {
    val points: List<Xy> = places.fold(ArrayList()) { out, p -> out.apply { if (isEmpty() || hypot(last().x - p.x, last().y - p.y) > SAME) add(p) } }

    init {
        require(points.size >= 2) { "a section needs a line with two places" }
    }

    /** How far along each of [points] lies. */
    val marks: List<Double> = points.zipWithNext().runningFold(0.0) { sum, (a, b) -> sum + hypot(b.x - a.x, b.y - a.y) }
    val length: Double get() = marks.last()

    private fun piece(s: Double): Int = (marks.indexOfLast { it <= s }).coerceIn(0, points.size - 2)

    /** The way the line goes at [s] metres along it, in degrees from north; at a bend, that of the piece after it. */
    fun azimuth(s: Double): Double = piece(s).let { i -> (Math.toDegrees(atan2(points[i + 1].x - points[i].x, points[i + 1].y - points[i].y)) + 360) % 360 }

    fun at(s: Double): Xy = piece(s).let { i ->
        val t = ((s - marks[i]) / (marks[i + 1] - marks[i])).coerceIn(0.0, 1.0)
        Xy(points[i].x + (points[i + 1].x - points[i].x) * t, points[i].y + (points[i + 1].y - points[i].y) * t)
    }

    /** How far along [line] comes across this one, in order. Where it runs along this one it does not cross. */
    fun crossings(line: List<Xy>): List<Double> {
        val out = ArrayList<Double>()
        for (i in 0 until points.size - 1) for ((a, b) in line.zipWithNext()) meet(points[i], points[i + 1], a, b)?.let { (t, _) -> out += marks[i] + (marks[i + 1] - marks[i]) * t }
        // A place at a corner is met by the pieces on both sides of it.
        return out.sorted().fold(ArrayList()) { kept, s -> kept.apply { if (isEmpty() || s - last() > SAME) add(s) } }
    }

    /** The stretches of this line inside an area of [rings], its holes among them. */
    fun inside(rings: List<List<Xy>>): List<ClosedFloatingPointRange<Double>> {
        val cuts = (listOf(0.0, length) + marks + rings.flatMap { r -> crossings(if (r.first() == r.last()) r else r + r.first()) }).distinct().sorted()
        val out = ArrayList<ClosedFloatingPointRange<Double>>()
        for ((from, to) in cuts.zipWithNext()) {
            if (to - from < SAME || !Shapes.inAreas(at((from + to) / 2), listOf(rings))) continue
            if (out.isNotEmpty() && abs(out.last().endInclusive - from) < SAME) out[out.size - 1] = out.last().start..to else out += from..to
        }
        return out
    }

    /**
     * Where an attitude measured at [p] is taken to on this line, and how far
     * that is: along its [strike], as its bed runs, or the shortest way when
     * it has none (level). Null when that is farther than [reach] or never.
     */
    fun taken(p: Xy, strike: Double?, reach: Double): Pair<Double, Double>? {
        val found = (0 until points.size - 1).mapNotNull { i ->
            val a = points[i]
            val b = points[i + 1]
            val t = if (strike == null) {
                (((p.x - a.x) * (b.x - a.x) + (p.y - a.y) * (b.y - a.y)) / ((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y))).coerceIn(0.0, 1.0)
            } else {
                val w = Math.toRadians(strike)
                val (x, y) = sin(w) * reach to cos(w) * reach
                meet(a, b, Xy(p.x - x, p.y - y), Xy(p.x + x, p.y + y))?.first ?: return@mapNotNull null
            }
            marks[i] + (marks[i + 1] - marks[i]) * t to hypot(a.x + (b.x - a.x) * t - p.x, a.y + (b.y - a.y) * t - p.y)
        }
        return found.minByOrNull { it.second }?.takeIf { it.second <= reach }
    }

    private companion object {
        const val SAME = 1e-6

        // How far from a to b, and from c to d, the two meet, each 0 to 1.
        fun meet(a: Xy, b: Xy, c: Xy, d: Xy): Pair<Double, Double>? {
            val cross = (b.x - a.x) * (d.y - c.y) - (b.y - a.y) * (d.x - c.x)
            if (abs(cross) < 1e-12 * max(hypot(b.x - a.x, b.y - a.y) * hypot(d.x - c.x, d.y - c.y), 1e-300)) return null
            val t = ((c.x - a.x) * (d.y - c.y) - (c.y - a.y) * (d.x - c.x)) / cross
            val u = ((c.x - a.x) * (b.y - a.y) - (c.y - a.y) * (b.x - a.x)) / cross
            val e = 1e-12
            return if (t in -e..1 + e && u in -e..1 + e) t.coerceIn(0.0, 1.0) to u.coerceIn(0.0, 1.0) else null
        }
    }
}

/** A stretch of the ground of one unit of the map: its [name], and its [rock] for the pattern. */
class CutUnit(val name: String, val rock: String, val from: Double, val to: Double, val id: Long)

/** A line of the map, such as a fault, where it comes across; [plane] when it says how it dips. */
class CutBoundary(val name: String, val at: Double, val plane: Planes.Plane?, val id: Long)

/** An attitude taken to the section from [away] metres off. */
class CutAttitude(val at: Double, val away: Double, val plane: Planes.Plane, val id: Long)

/** What is wrong with a cut section, from [from] to [to] metres along: no height there, no unit of the map, or more than one. */
class CutProblem(val kind: Kind, val from: Double, val to: Double) {
    enum class Kind { NO_HEIGHT, NO_UNIT, TWO_UNITS }
}

/**
 * A section cut along [line]: the [ground] as heights at distances along it,
 * null where there is none, and what the map has there. Where units lie over
 * one another the one that began first is kept, and [problems] says so.
 */
class CutSection private constructor(val line: CutLine, val ground: List<Pair<Double, Double?>>, val units: List<CutUnit>, val boundaries: List<CutBoundary>, val attitudes: List<CutAttitude>, val problems: List<CutProblem>) {
    /** The ground's height at [s], between the two read on its sides; null where either is not known. */
    fun height(s: Double): Double? {
        val i = ground.binarySearchBy(s) { it.first }
        if (i >= 0) return ground[i].second
        val (a, b) = (ground.getOrNull(-i - 2) ?: return null) to (ground.getOrNull(-i - 1) ?: return null)
        val low = a.second ?: return null
        return low + ((b.second ?: return null) - low) * (s - a.first) / (b.first - a.first)
    }

    /** The attitude nearest to [s] on the section, of those within [reach]. */
    fun attitudeAt(s: Double, reach: Double = Double.MAX_VALUE): CutAttitude? = attitudes.minByOrNull { abs(it.at - s) }?.takeIf { abs(it.at - s) <= reach }

    companion object {
        // Slivers between neighbours drawn a little apart are not worth a word.
        private fun sliver(line: CutLine) = max(line.length * 1e-4, 0.01)

        fun of(line: CutLine, ground: List<Pair<Double, Double?>>, units: List<CutUnit>, boundaries: List<CutBoundary>, attitudes: List<CutAttitude>): CutSection {
            val problems = ArrayList<CutProblem>()
            val least = sliver(line)
            val rows = ground.sortedBy { it.first }
            var from: Double? = null
            for ((i, g) in rows.withIndex()) {
                if (g.second == null) {
                    if (from == null) from = rows.getOrNull(i - 1)?.first ?: g.first
                } else if (from != null) {
                    problems += CutProblem(CutProblem.Kind.NO_HEIGHT, from, g.first)
                    from = null
                }
            }
            from?.let { problems += CutProblem(CutProblem.Kind.NO_HEIGHT, it, rows.last().first) }

            val kept = ArrayList<CutUnit>()
            var done = 0.0
            for (u in units.sortedWith(compareBy({ it.from }, { it.to }))) {
                if (u.from - done > least) problems += CutProblem(CutProblem.Kind.NO_UNIT, done, u.from)
                if (done - u.from > least) problems += CutProblem(CutProblem.Kind.TWO_UNITS, u.from, min(done, u.to))
                val start = max(u.from, done)
                if (u.to - start > least) kept += if (start == u.from) u else CutUnit(u.name, u.rock, start, u.to, u.id)
                done = max(done, u.to)
            }
            if (units.isNotEmpty() && line.length - done > least) problems += CutProblem(CutProblem.Kind.NO_UNIT, done, line.length)
            return CutSection(line, rows, kept, boundaries.sortedBy { it.at }, attitudes.sortedBy { it.at }, problems.sortedBy { it.from })
        }
    }
}
