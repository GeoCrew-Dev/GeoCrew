package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.exp

/** How a line climbs and falls, and how long it takes to walk, from heights along it. */
object Climbs {
    /**
     * A line's heights at its start and end (null where unknown), its lowest
     * and highest, how far it climbs and falls in all, its length in metres,
     * its mean grade in percent (the rise from start to end over the length;
     * null without both ends or a length) and the minutes to walk it from
     * the start to the end ([there]) and back.
     */
    data class Climb(
        val start: Double?,
        val end: Double?,
        val lowest: Double,
        val highest: Double,
        val up: Double,
        val down: Double,
        val length: Double,
        val grade: Double?,
        val there: Double,
        val back: Double,
    )

    /** Walking speed in km/h on a slope of [rise] over run (Tobler's hiking function): fastest, 6 km/h, a little downhill. */
    fun tobler(rise: Double): Double = 6 * exp(-3.5 * abs(rise + 0.05))

    /**
     * The climb of a line from [parts], each part's places in order as how
     * far along it they lie in metres and the height there (null where none
     * is known). It climbs and falls from each known height to the next known
     * one of its part, so a stretch with no height counts as level; the time
     * walks each stretch between known heights at [tobler]'s speed for its
     * slope and the rest of each part as on the flat. Null when no height is
     * known.
     */
    fun of(parts: List<List<Pair<Double, Double?>>>): Climb? {
        val known = parts.flatten().mapNotNull { it.second?.takeIf(Double::isFinite) }
        if (known.isEmpty()) return null
        var up = 0.0
        var down = 0.0
        var there = 0.0
        var back = 0.0
        var length = 0.0
        var level = 0.0
        for (part in parts) {
            val total = (part.lastOrNull()?.first ?: 0.0) - (part.firstOrNull()?.first ?: 0.0)
            length += total
            var sloped = 0.0
            for ((a, b) in part.filter { it.second?.isFinite() == true }.zipWithNext()) {
                val rise = b.second!! - a.second!!
                if (rise > 0) up += rise else down -= rise
                val run = b.first - a.first
                if (run <= 0) continue
                there += run / 1000 / tobler(rise / run) * 60
                back += run / 1000 / tobler(-rise / run) * 60
                sloped += run
            }
            level += (total - sloped).coerceAtLeast(0.0)
        }
        there += level / 1000 / tobler(0.0) * 60
        back += level / 1000 / tobler(0.0) * 60
        val start = parts.firstOrNull()?.firstOrNull()?.second?.takeIf(Double::isFinite)
        val end = parts.lastOrNull()?.lastOrNull()?.second?.takeIf(Double::isFinite)
        val grade = if (start != null && end != null && length > 0) (end - start) / length * 100 else null
        return Climb(start, end, known.min(), known.max(), up, down, length, grade, there, back)
    }
}
