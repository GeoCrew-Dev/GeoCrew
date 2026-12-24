package org.geocrew.core.project.tracks

import kotlin.math.abs

/** Which recorded spot a line's vertex is, if any, and whether the recording began anew there after a pause. */
data class LineSpot(val spot: TrackSpot?, val afterPause: Boolean = false)

/** Finds what was recorded of a track (its GPX file) at the vertices of its line, which may have been reshaped since. */
object TrackLines {
    // Lines are kept to the seventh decimal of a degree, about a centimetre.
    private const val NEAR = 2e-7

    // So many spots may have been taken out of the line between two that stayed.
    private const val AHEAD = 1_000

    /**
     * For each of the vertices [line] (longitude, latitude) the spot of [track]
     * at its place, taken in their order; a vertex the user put in or moved has
     * none. None at all when less than half are found: the line is of something
     * else, or was turned round, and the times would say what never was.
     */
    fun spots(track: RecordedTrack, line: List<Pair<Double, Double>>): List<LineSpot> {
        val all = track.parts.flatMap { part -> part.mapIndexed { i, s -> LineSpot(s, afterPause = i == 0) } }
        var next = 0
        val found = line.map { (longitude, latitude) ->
            val at = (next until minOf(all.size, next + AHEAD)).firstOrNull { i -> all[i].spot!!.let { abs(it.longitude - longitude) <= NEAR && abs(it.latitude - latitude) <= NEAR } }
            if (at == null) return@map LineSpot(null)
            // A pause between it and the one before shows even when the first spot after it has been taken out.
            val paused = next > 0 && (next..at).any { all[it].afterPause }
            next = at + 1
            all[at].copy(afterPause = paused)
        }
        return if (found.count { it.spot != null } * 2 < line.size) line.map { LineSpot(null) } else found
    }
}
