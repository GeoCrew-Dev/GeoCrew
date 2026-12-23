package org.geocrew.core.project

import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.Shapes.Xy

/**
 * What a ring drawn round some place on the map takes in, to select it: a
 * point that lies in it, and a line or an area any part of which does, as
 * QGIS selects by a polygon. The ring is given by its [corners] (longitude and
 * latitude), closed or not; where it crosses itself, a place it goes round
 * twice is out of it. Over the 180° meridian it goes the short way.
 */
class Circled(corners: List<Xy>) {
    // Each corner within half a turn of the one before, so that a ring over the meridian is in one piece.
    private val ring: List<Xy> = corners.runningReduce { last, p -> Xy(last.x + Math.IEEEremainder(p.x - last.x, 360.0), p.y) }
    private val ground = Ground(if (ring.size < 3) emptyList() else listOf(listOf(ring)))
    private val edge: Runs? = ground.areas.firstOrNull()?.firstOrNull()
    private val box = Shapes.box(ring)

    // Where a feature may have to be moved to meet the ring: a whole turn, when the ring goes past ±180.
    private val turns: List<Double> = listOfNotNull(0.0, 360.0.takeIf { box != null && box.maxX > 180 }, (-360.0).takeIf { box != null && box.minX < -180 })

    /** Whether it takes in [geometry], or some part of it; never one of no position. */
    fun takes(geometry: JsonObject?): Boolean {
        val edge = edge ?: return false
        if (geometry == null) return false
        val whole = Shapes.box(geometry) ?: return false
        return turns.any { turn ->
            if (!Shapes.Box(whole.minX + turn, whole.minY, whole.maxX + turn, whole.maxY).meets(box!!)) return@any false
            fun moved(line: List<Xy>) = if (turn == 0.0) line else line.map { Xy(it.x + turn, it.y) }
            if (moved(Shapes.points(geometry)).any(::holds)) return@any true
            if (Shapes.lines(geometry).any { meets(moved(it), edge) }) return@any true
            Shapes.areas(geometry).any { rings ->
                val here = rings.map(::moved)
                // Its edge meets the ring, or the ring lies in it whole (and not in a hole of it).
                here.any { r -> meets(if (r.size > 1 && r.first() != r.last()) r + r.first() else r, edge) } || Shapes.inAreas(ring.first(), listOf(here))
            }
        }
    }

    private fun holds(p: Xy) = ground.holds(p) || ground.edgeAt(p)

    // A line of the ring's inside: it starts there, or it crosses the edge.
    private fun meets(line: List<Xy>, edge: Runs): Boolean =
        line.isNotEmpty() && (holds(line.first()) || Crossings.of(Runs(line), edge).isNotEmpty())
}
