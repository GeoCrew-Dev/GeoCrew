package org.geocrew.core.project.gnss

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** One position of many taken on one spot: [accuracy] as it was reported, [solution] a receiver's, null for the phone's own. */
data class Reading(val longitude: Double, val latitude: Double, val height: Double? = null, val accuracy: Double? = null, val solution: Solution? = null)

/**
 * What [Averages.of] makes of readings on one spot. [used] of them are in it;
 * [strayed] lay too far from the rest and [weaker] had a poorer solution
 * than those used. In metres on the ground:
 * [scatter] is how far off one reading is (the root mean square distance from
 * the mean), [farthest] the farthest of those used, and [error] how far off
 * the mean is by that; null with one reading only. [reported] is the middle
 * one of the accuracies the readings came with. [solution] is the one they
 * all have.
 */
data class Averaged(
    val longitude: Double,
    val latitude: Double,
    val height: Double?,
    val used: Int,
    val strayed: Int,
    val weaker: Int,
    val scatter: Double?,
    val farthest: Double,
    val error: Double?,
    val reported: Double?,
    val solution: Solution?,
) {
    /**
     * How far off the mean is to be taken for. Averaging takes out what jumps
     * from reading to reading, not what is wrong with all of them (signals off a
     * cliff, the satellites' own errors), so never better than was reported.
     */
    val accuracy: Double? get() = if (reported != null) maxOf(reported, error ?: 0.0) else scatter
}

/** The mean of many positions taken standing still. */
object Averages {
    /** With as many of the best solution there is, the others are left out; and with fewer readings there is no telling which one strayed. */
    private const val ENOUGH = 5

    /**
     * The mean of [readings], in the order they came; null of none.
     *
     * Those of the best solution with [ENOUGH] of it are taken, then those near
     * the middle one: within three standard deviations east and north, by the
     * median of the distances, which a few that strayed do not spoil. Never
     * stricter than a tenth of the accuracy reported: a phone that says the same
     * place over and over has no deviation at all.
     *
     * GNSS readings a second apart are off in the same direction, so many are
     * worth less than their number: the mean's error goes by how alike each is
     * to the one before (n (1 − r) / (1 + r) of them count, r the correlation).
     */
    fun of(readings: List<Reading>): Averaged? {
        if (readings.isEmpty()) return null
        val best = readings.groupBy { it.solution }.filter { it.value.size >= ENOUGH }.keys.maxByOrNull { it?.ordinal ?: -1 }
        val good = if (readings.count { it.solution == best } >= ENOUGH) readings.filter { it.solution == best } else readings
        val from = good.first()
        val (perLongitude, perLatitude) = metresPerDegree(from.latitude)
        val east = good.map { turn(it.longitude - from.longitude) * perLongitude }
        val north = good.map { (it.latitude - from.latitude) * perLatitude }
        val reported = median(good.mapNotNull { it.accuracy })
        val least = maxOf(LEAST, (reported ?: 0.0) / 10)
        fun near(values: List<Double>): (Int) -> Boolean {
            val middle = median(values)!!
            val reach = 3 * maxOf(TO_DEVIATION * median(values.map { abs(it - middle) })!!, least)
            return { abs(values[it] - middle) <= reach }
        }
        val nearEast = near(east)
        val nearNorth = near(north)
        val kept = good.indices.filter { good.size < ENOUGH || nearEast(it) && nearNorth(it) }.ifEmpty { good.indices.toList() }
        val e = kept.map { east[it] }.average()
        val n = kept.map { north[it] }.average()
        val off = kept.map { east[it] - e to north[it] - n }
        val squares = off.sumOf { (x, y) -> x * x + y * y }
        val scatter = if (kept.size < 2) null else sqrt(squares / (kept.size - 1))
        val alike = if (squares == 0.0) 0.0 else (off.zipWithNext { a, b -> a.first * b.first + a.second * b.second }.sum() / squares).coerceIn(0.0, MOST_ALIKE)
        val worth = (kept.size * (1 - alike) / (1 + alike)).coerceAtLeast(1.0)
        return Averaged(
            longitude = turn(from.longitude + e / perLongitude), latitude = from.latitude + n / perLatitude,
            height = height(kept.mapNotNull { good[it].height }, ::near),
            used = kept.size, strayed = good.size - kept.size, weaker = readings.size - good.size,
            scatter = scatter, farthest = off.maxOf { (x, y) -> hypot(x, y) }, error = scatter?.let { it / sqrt(worth) },
            reported = reported, solution = from.solution.takeIf { s -> kept.all { good[it].solution == s } },
        )
    }

    // The mean of [heights] without those that strayed: a phone's first ones are often tens of metres off, with its place right.
    private fun height(heights: List<Double>, near: (List<Double>) -> (Int) -> Boolean): Double? {
        if (heights.size < ENOUGH) return heights.takeIf { it.isNotEmpty() }?.average()
        val good = near(heights)
        return heights.filterIndexed { i, _ -> good(i) }.average()
    }

    /** Where [reading] is from [centre], in metres east and north. */
    fun offset(reading: Reading, centre: Averaged): Pair<Double, Double> {
        val (perLongitude, perLatitude) = metresPerDegree(centre.latitude)
        return turn(reading.longitude - centre.longitude) * perLongitude to (reading.latitude - centre.latitude) * perLatitude
    }

    private const val LEAST = 0.001
    private const val MOST_ALIKE = 0.99

    // From the median distance to the middle to the standard deviation, for the normal distribution.
    private const val TO_DEVIATION = 1.4826

    // Metres to a degree of longitude and of latitude at [latitude], on the WGS 84 ellipsoid.
    private fun metresPerDegree(latitude: Double): Pair<Double, Double> {
        val a = 6378137.0
        val e2 = 0.0066943799901413165
        val s = sin(Math.toRadians(latitude))
        val w = sqrt(1 - e2 * s * s)
        return Math.toRadians(a / w * cos(Math.toRadians(latitude))) to Math.toRadians(a * (1 - e2) / (w * w * w))
    }

    // A difference of longitudes, or a longitude, the short way round.
    private fun turn(degrees: Double): Double = if (degrees > 180) degrees - 360 else if (degrees < -180) degrees + 360 else degrees

    private fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
    }
}
