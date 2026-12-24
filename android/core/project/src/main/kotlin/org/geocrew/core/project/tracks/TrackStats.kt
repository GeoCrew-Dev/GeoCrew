package org.geocrew.core.project.tracks

import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.Shapes.Xy

/** A stay on one spot: where, from when to when (milliseconds since 1970). */
data class Stop(val longitude: Double, val latitude: Double, val from: Long, val to: Long) {
    val millis: Long get() = to - from
}

/**
 * What a track comes to. [metres] is its length, without the way between two
 * parts; [recorded] the time it was recorded for, without the pauses, [moving]
 * that without the [stops]; null when it has no times. [up] and [down] are the
 * metres climbed and descended, [highest] and [lowest] the heights; null when
 * it has none.
 */
data class TrackSummary(
    val metres: Double,
    val from: Long?,
    val to: Long?,
    val recorded: Long?,
    val moving: Long?,
    val stops: List<Stop>,
    val up: Double?,
    val down: Double?,
    val highest: Double?,
    val lowest: Double?,
) {
    /** Metres a second while moving; null when that is not known. */
    val speed: Double? get() = if (moving == null || moving <= 0) null else metres / (moving / 1000.0)
}

object TrackStats {
    /** Within so many metres for so long, one has stopped: slower than half a kilometre an hour, however the position jumps about. */
    const val STOP_METRES = 15.0
    const val STOP_MILLIS = 90_000L

    /** Ups and downs smaller than this are the height jumping about: a phone's is off by several metres. */
    const val STEP = 5.0

    fun of(track: RecordedTrack): TrackSummary {
        var metres = 0.0
        val parts = track.parts.filter { it.isNotEmpty() }
        for (part in parts) for (i in 1 until part.size) metres += between(part[i - 1], part[i])
        val times = parts.flatten().mapNotNull { it.time }
        val recorded = if (!track.timed) null else parts.sumOf { part -> (part.last().time!! - part.first().time!!).coerceAtLeast(0) }
        val stops = if (track.timed) parts.flatMap(::stops) else emptyList()
        var up = 0.0
        var down = 0.0
        // Over a pause too: what was climbed meanwhile was climbed. Counted once it is a whole step from where it was counted last.
        val heights = parts.flatten().mapNotNull { it.height }
        var kept = heights.firstOrNull() ?: 0.0
        for (h in heights) {
            if (h - kept >= STEP) {
                up += h - kept
                kept = h
            } else if (kept - h >= STEP) {
                down += kept - h
                kept = h
            }
        }
        return TrackSummary(
            metres, times.minOrNull(), times.maxOrNull(), recorded, recorded?.let { all -> (all - stops.sumOf { it.millis }).coerceAtLeast(0) }, stops,
            up.takeIf { heights.isNotEmpty() }, down.takeIf { heights.isNotEmpty() }, heights.maxOrNull(), heights.minOrNull(),
        )
    }

    /** The stays in [part], each spot of which has its time: as long as every spot is near the first of them. */
    private fun stops(part: List<TrackSpot>): List<Stop> {
        val found = ArrayList<Stop>()
        var i = 0
        while (i < part.size) {
            var j = i + 1
            while (j < part.size && between(part[i], part[j]) <= STOP_METRES) j++
            val stay = part.subList(i, j)
            val from = stay.first().time!!
            val to = stay.last().time!!
            if (to - from >= STOP_MILLIS) {
                // Where most of the time was spent: a spot stands for the time until the next.
                val at = stay.zipWithNext().maxBy { (a, b) -> b.time!! - a.time!! }.first
                found += Stop(at.longitude, at.latitude, from, to)
                i = j
            } else {
                i++
            }
        }
        return found
    }

    /**
     * Where [track] was at [time], between the two spots before and after it;
     * null before its beginning, after its end, in a pause, and where the two
     * are more than [gap] milliseconds apart with more than [STOP_METRES]
     * between them: there is no telling then.
     */
    fun at(track: RecordedTrack, time: Long, gap: Long = LONGEST_GAP): TrackSpot? =
        track.parts.firstNotNullOfOrNull { part -> if (part.isEmpty() || part.any { it.time == null }) null else within(part, time, gap) }

    /** [at] in one [part], which has spots, each with its time. */
    internal fun within(part: List<TrackSpot>, time: Long, gap: Long = LONGEST_GAP): TrackSpot? {
        if (time < part.first().time!! || time > part.last().time!!) return null
        var low = 0
        var high = part.size - 1
        while (high - low > 1) {
            val middle = (low + high) / 2
            if (part[middle].time!! <= time) low = middle else high = middle
        }
        val a = part[low]
        val b = part[high]
        val span = b.time!! - a.time!!
        if (span <= 0) return a.copy(time = time)
        if (span > gap && between(a, b) > STOP_METRES) return null
        val share = ((time - a.time).toDouble() / span).coerceIn(0.0, 1.0)
        fun mix(x: Double?, y: Double?) = if (x == null || y == null) null else x + (y - x) * share
        return TrackSpot(mix(a.longitude, b.longitude)!!, mix(a.latitude, b.latitude)!!, mix(a.height, b.height), listOfNotNull(a.accuracy, b.accuracy).maxOrNull(), time)
    }

    // With nothing for longer than this, one may have been anywhere between.
    private const val LONGEST_GAP = 120_000L

    internal fun between(a: TrackSpot, b: TrackSpot): Double = Geodesic.distance(Xy(a.longitude, a.latitude), Xy(b.longitude, b.latitude))
}
