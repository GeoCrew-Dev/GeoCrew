package org.geocrew.core.project.tracks

/** A moment of a track played again: where it was, how far it had gone by then, in metres, and how fast it went, in metres a second. */
data class Moment(val spot: TrackSpot, val metres: Double, val speed: Double?)

/**
 * [track] played again from its beginning, its pauses left out: [length] is
 * how many milliseconds of it there are. The track has a time at every spot.
 */
class TrackTimeline(track: RecordedTrack) {
    private class Part(val spots: List<TrackSpot>, val begins: Long, val along: DoubleArray) {
        val length: Long get() = (spots.last().time!! - spots.first().time!!).coerceAtLeast(0)
    }

    private val parts: List<Part>

    /** Its milliseconds, and its metres. */
    val length: Long
    val metres: Double

    init {
        require(track.timed) { "a track is played again by its times" }
        var begins = 0L
        var gone = 0.0
        parts = track.parts.filter { it.isNotEmpty() }.map { spots ->
            // A clock put right on the way would have it go back in time: those spots wait for it to catch up.
            var latest = Long.MIN_VALUE
            val inOrder = spots.map { s -> maxOf(latest, s.time!!).let { t -> latest = t; if (t == s.time) s else s.copy(time = t) } }
            val along = DoubleArray(spots.size)
            for (i in spots.indices) {
                if (i > 0) gone += TrackStats.between(spots[i - 1], spots[i])
                along[i] = gone
            }
            Part(inOrder, begins, along).also { begins += it.length }
        }
        length = begins
        metres = gone
    }

    /** The track [at] milliseconds from its beginning, held to its beginning and end. */
    fun moment(at: Long): Moment {
        val part = parts.last { it.begins <= at.coerceIn(0, length) }
        val time = part.spots.first().time!! + (at.coerceIn(0, length) - part.begins).coerceAtMost(part.length)
        val (spot, metres) = part.at(time)
        // Over half a minute round it: from one spot to the next a phone's speed is mostly its position jumping about.
        val from = part.at((time - AROUND).coerceAtLeast(part.spots.first().time!!))
        val to = part.at((time + AROUND).coerceAtMost(part.spots.last().time!!))
        val millis = to.first.time!! - from.first.time!!
        return Moment(spot, metres, if (millis <= 0) null else (to.second - from.second) / (millis / 1000.0))
    }

    private fun Part.at(time: Long): Pair<TrackSpot, Double> {
        var low = 0
        var high = spots.size - 1
        while (high - low > 1) {
            val middle = (low + high) / 2
            if (spots[middle].time!! <= time) low = middle else high = middle
        }
        val a = spots[low]
        val b = spots[high]
        val span = b.time!! - a.time!!
        val share = if (span <= 0) 0.0 else ((time - a.time).toDouble() / span).coerceIn(0.0, 1.0)
        fun mix(x: Double, y: Double) = x + (y - x) * share
        val height = if (a.height != null && b.height != null) mix(a.height, b.height) else a.height ?: b.height
        return TrackSpot(mix(a.longitude, b.longitude), mix(a.latitude, b.latitude), height, a.accuracy, time) to mix(along[low], along[high])
    }

    private companion object {
        const val AROUND = 15_000L
    }
}
