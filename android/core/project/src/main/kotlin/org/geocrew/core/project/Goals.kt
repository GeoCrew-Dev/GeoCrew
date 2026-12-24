package org.geocrew.core.project

import kotlin.math.cos
import kotlin.math.hypot
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.Shapes.Xy

/** Where to head for something on the map that may be no point. */
object Goals {
    /**
     * The place of [geometry] (longitude and latitude) for someone at [from]
     * to go to: a point itself, the nearest of several; the nearest place on
     * a line, whichever way it runs; inside an area, near its middle, or
     * [from] itself when they are in it already. Without [from] a place on it
     * near its middle. Null for one with no position.
     */
    fun of(geometry: JsonObject?, from: Xy? = null): Xy? {
        val middle = Centres.on(geometry) ?: return null
        if (from == null) return middle
        val areas = Shapes.areas(geometry)
        if (areas.isNotEmpty()) return if (Shapes.inAreas(from, areas)) from else middle
        // Flat about [from], a degree of longitude as long as it is there: which place is nearest does not turn on more.
        val shrink = cos(Math.toRadians(from.y))
        fun away(p: Xy) = hypot(east(from, p) * shrink, p.y - from.y)
        val lines = Shapes.lines(geometry).filter { it.isNotEmpty() }
        if (lines.isEmpty()) return Places.positions(geometry).map { Xy(it.first, it.second) }.minByOrNull(::away)
        return lines.flatMap { line -> if (line.size == 1) line else line.zipWithNext { p, q -> on(from, p, q, shrink) } }.minByOrNull(::away)
    }

    // How far east of [from] [p] is, in degrees, the short way round.
    private fun east(from: Xy, p: Xy) = Math.IEEEremainder(p.x - from.x, 360.0)

    // The place on side [p]-[q] nearest [from].
    private fun on(from: Xy, p: Xy, q: Xy, shrink: Double): Xy {
        val px = east(from, p) * shrink
        val py = p.y - from.y
        val dx = east(p, q) * shrink
        val dy = q.y - p.y
        val square = dx * dx + dy * dy
        val t = if (square == 0.0) 0.0 else (-(px * dx + py * dy) / square).coerceIn(0.0, 1.0)
        return Xy(p.x + t * east(p, q), p.y + t * (q.y - p.y))
    }
}
