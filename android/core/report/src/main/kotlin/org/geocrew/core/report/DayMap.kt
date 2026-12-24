package org.geocrew.core.report

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.Rounds
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

/** A small map of a day's records: their places and names and the lines walked, on white, true to scale, with north up. */
object DayMap {
    /** One record on it: its name, its place in degrees (null for a line's or none), and its lines. */
    class Place(val name: String, val at: Xy?, val lines: List<List<Xy>>)

    const val WIDTH = 150.0
    const val HEIGHT = 85.0
    private const val TEXT = 2.7
    private const val INK = 0xff191919.toInt()
    private const val LINE = 0xff257de0.toInt()
    private const val DOT = 0xffdc3c3d.toInt()
    private const val WHITE = -1
    private const val EDGE = 6.0

    // The least a map shows across, in metres: one record alone stands in its middle.
    private const val LEAST = 200.0

    /** Metres east and north of [middle] on the WGS84 ellipsoid: good to a part in ten thousand some tens of kilometres about. */
    internal fun metres(p: Xy, middle: Xy): Xy {
        val phi = Math.toRadians(middle.y)
        val w = sqrt(1 - E2 * sin(phi) * sin(phi))
        val across = A / w * cos(phi)
        val along = A * (1 - E2) / (w * w * w)
        // The short way round, over the 180° meridian too.
        return Xy(Math.toRadians(Math.IEEEremainder(p.x - middle.x, 360.0)) * across, Math.toRadians(p.y - middle.y) * along)
    }

    private const val A = 6378137.0
    private const val E2 = 0.0066943799901413165

    /**
     * Those of [places] that lie so far from the most that a map of all would
     * show the others as one dot: a place typed wrong, or 0, 0. The nearer
     * half always stays; past it, whatever lies fifty times as far from the
     * middle one as the one before it does, and a hundred kilometres at least.
     */
    fun far(places: List<Place>): List<Place> {
        val set = places.filter { it.at != null || it.lines.any { l -> l.isNotEmpty() } }
        if (set.size < 3) return emptyList()
        fun points(p: Place) = listOfNotNull(p.at) + p.lines.flatten()
        val first = points(set[0])[0]
        fun east(p: Xy) = Math.IEEEremainder(p.x - first.x, 360.0)
        val middle = Xy(first.x + set.map { east(points(it)[0]) }.sorted()[set.size / 2], set.map { points(it)[0].y }.sorted()[set.size / 2])
        val by = set.map { p -> p to points(p).maxOf { q -> metres(q, middle).let { hypot(it.x, it.y) } } }.sortedBy { it.second }
        val from = (set.size / 2 + 1 until by.size).firstOrNull { i -> by[i].second > 50 * maxOf(by[i - 1].second, 2_000.0) } ?: return emptyList()
        return by.drop(from).map { it.first }
    }

    /** The map of [places], with [north] over its arrow; null when none has a place. */
    fun of(places: List<Place>, north: String): Figure? {
        val all = places.flatMap { p -> listOfNotNull(p.at) + p.lines.flatten() }
        val first = all.firstOrNull() ?: return null
        // The scale is right at the middle, wherever the first one lies.
        val middle = Xy(first.x + (all.minOf { Math.IEEEremainder(it.x - first.x, 360.0) } + all.maxOf { Math.IEEEremainder(it.x - first.x, 360.0) }) / 2, (all.minOf { it.y } + all.maxOf { it.y }) / 2)
        val placed = all.map { metres(it, middle) }
        val wide = maxOf(placed.maxOf { it.x } - placed.minOf { it.x }, LEAST)
        val high = maxOf(placed.maxOf { it.y } - placed.minOf { it.y }, LEAST * HEIGHT / WIDTH)
        val cx = (placed.maxOf { it.x } + placed.minOf { it.x }) / 2
        val cy = (placed.maxOf { it.y } + placed.minOf { it.y }) / 2
        val unit = minOf((WIDTH - 2 * EDGE - 16) / wide, (HEIGHT - 2 * EDGE - 8) / high)
        fun on(p: Xy) = metres(p, middle).let { Xy(WIDTH / 2 + (it.x - cx) * unit, HEIGHT / 2 - 2 - (it.y - cy) * unit) }
        val bar = Rounds.steps(1.0).takeWhile { it * unit <= 35 }.lastOrNull() ?: 1.0
        return Figure(WIDTH, HEIGHT) { _ ->
            val frame = listOf(Xy(0.2, 0.2), Xy(WIDTH - 0.2, 0.2), Xy(WIDTH - 0.2, HEIGHT - 0.2), Xy(0.2, HEIGHT - 0.2), Xy(0.2, 0.2))
            for (p in places) for (l in p.lines) if (l.size > 1) line(l.map(::on), 0.4, LINE)
            val dots = places.mapNotNull { p -> p.at?.let { p.name to on(it) } }
            for ((_, at) in dots) circle(at, 0.9, DOT, WHITE, 0.2)
            // Names where they lie on nothing written before; one with no room is left out, its dot stays.
            val taken = ArrayList<Box>()
            taken += Box(WIDTH - 12, 0.0, WIDTH, 14.0)
            for ((name, at) in dots) {
                val w = width(name, TEXT, false)
                val spots = listOf(Xy(at.x + 1.4, at.y + 1.0), Xy(at.x - 1.4 - w, at.y + 1.0), Xy(at.x - w / 2, at.y - 1.6), Xy(at.x - w / 2, at.y + 3.6))
                val spot = spots.firstOrNull { s ->
                    val box = Box(s.x, s.y - TEXT * 0.8, s.x + w, s.y + 0.5)
                    box.minX > 1 && box.maxX < WIDTH - 1 && box.minY > 1 && box.maxY < HEIGHT - 8 && taken.none { it.meets(box) }
                } ?: continue
                taken += Box(spot.x, spot.y - TEXT * 0.8, spot.x + w, spot.y + 0.5)
                text(name, spot, TEXT, INK, halo = WHITE)
            }
            line(frame, 0.25, INK)
            // North, and the scale.
            line(listOf(Xy(WIDTH - 6, 12.0), Xy(WIDTH - 6, 6.0)), 0.4, INK)
            area(listOf(listOf(Xy(WIDTH - 6, 4.2), Xy(WIDTH - 7.1, 7.4), Xy(WIDTH - 4.9, 7.4))), INK)
            text(north, Xy(WIDTH - 6 - width(north, TEXT, true) / 2, 3.6), TEXT, INK, bold = true)
            val y = HEIGHT - 4.0
            line(listOf(Xy(5.0, y - 1), Xy(5.0, y), Xy(5.0 + bar * unit, y), Xy(5.0 + bar * unit, y - 1)), 0.35, INK)
            val says = if (bar >= 1000) "${plain(bar / 1000)} km" else "${plain(bar)} m"
            text(says, Xy(6.5 + bar * unit, y), TEXT, INK)
        }
    }

    private fun plain(v: Double) = org.geocrew.core.project.Numbers.significant(v)
}
