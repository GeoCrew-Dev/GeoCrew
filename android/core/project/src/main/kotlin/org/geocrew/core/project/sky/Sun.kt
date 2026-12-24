package org.geocrew.core.project.sky

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/**
 * Where the sun is, by the shorter formulas of Meeus' Astronomical
 * Algorithms (chapters 12, 13, 16 and 25), good to a hundredth of a degree
 * in this century; and when it rises and sets, to a minute or so over level
 * ground: a mountain in the way is not known here.
 */
object Sun {
    /** Which way the sun stands: [azimuth] clockwise from true north and [altitude] above the level ground, as it is seen through the air, both in degrees. */
    class Place(val azimuth: Double, val altitude: Double)

    /**
     * A day of the sun's: when it gets light ([dawn]), when the sun rises and
     * sets, and when it is dark ([dusk]), with the azimuths of rising and
     * setting; [noon], when it stands highest, and how high. Null for what
     * does not come that day, as far north in summer and winter.
     */
    class Day(
        val dawn: Instant?, val rise: Instant?, val riseAzimuth: Double?, val noon: Instant, val noonAltitude: Double,
        val set: Instant?, val setAzimuth: Double?, val dusk: Instant?,
    ) {
        /** Whether the sun does not set at all, or does not rise at all, that day; null when it does. */
        val always: Boolean? get() = if (rise != null || set != null) null else noonAltitude > RISING
    }

    /** Where it stands at [time] seen from [longitude], [latitude] (degrees). */
    fun at(longitude: Double, latitude: Double, time: Instant): Place {
        val (azimuth, altitude) = seen(longitude, latitude, time.toEpochMilli() / 1000.0)
        return Place(azimuth, altitude + refraction(altitude))
    }

    /** The day [date], from midnight to midnight by the clocks of [zone], at [longitude], [latitude]. */
    fun day(longitude: Double, latitude: Double, date: LocalDate, zone: ZoneId): Day {
        val from = date.atStartOfDay(zone).toEpochSecond().toDouble()
        val to = date.plusDays(1).atStartOfDay(zone).toEpochSecond().toDouble()
        fun height(t: Double) = seen(longitude, latitude, t).second
        val times = generateSequence(from) { it + STEP }.takeWhile { it < to }.toList() + to
        val heights = times.map(::height)
        // When it passes [level], going up or down: the first time that day.
        fun passes(level: Double, up: Boolean): Double? {
            val i = (0 until times.lastIndex).firstOrNull { i -> if (up) heights[i] < level && heights[i + 1] >= level else heights[i] >= level && heights[i + 1] < level } ?: return null
            var a = times[i]
            var b = times[i + 1]
            while (b - a > 0.5) ((a + b) / 2).let { middle -> if ((height(middle) >= level) == up) b = middle else a = middle }
            return b
        }
        // Between the two either side of the highest, halved in three until it is a second.
        val top = heights.indices.maxByOrNull { heights[it] } ?: 0
        var a = times[maxOf(top - 1, 0)]
        var b = times[minOf(top + 1, times.lastIndex)]
        while (b - a > 1) {
            val third = (b - a) / 3
            if (height(a + third) < height(b - third)) a += third else b -= third
        }
        fun instant(t: Double) = Instant.ofEpochMilli(Math.round(t * 1000))
        val rise = passes(RISING, true)
        val set = passes(RISING, false)
        return Day(
            passes(LIGHT, true)?.let(::instant), rise?.let(::instant), rise?.let { seen(longitude, latitude, it).first }, instant((a + b) / 2), height((a + b) / 2),
            set?.let(::instant), set?.let { seen(longitude, latitude, it).first }, passes(LIGHT, false)?.let(::instant),
        )
    }

    // Azimuth and altitude at [seconds] since 1970, without the air.
    private fun seen(longitude: Double, latitude: Double, seconds: Double): Pair<Double, Double> {
        // Days since noon of 1 January 2000; the sky's own clock is [AHEAD] of UTC.
        val days = seconds / 86_400 - 10_957.5
        val t = (days + AHEAD / 86_400) / 36_525
        val mean = 280.46646 + t * (36_000.76983 + t * 0.0003032)
        val anomaly = (357.52911 + t * (35_999.05029 - t * 0.0001537)) * RAD
        val centre = (1.914602 - t * (0.004817 + t * 0.000014)) * sin(anomaly) + (0.019993 - t * 0.000101) * sin(2 * anomaly) + 0.000289 * sin(3 * anomaly)
        val node = (125.04 - 1934.136 * t) * RAD
        val along = (mean + centre - 0.00569 - 0.00478 * sin(node)) * RAD
        val tilt = (23.439291 - t * 0.0130042 + 0.00256 * cos(node)) * RAD
        val ascension = atan2(cos(tilt) * sin(along), cos(along))
        val declination = asin(sin(tilt) * sin(along))
        // How far the earth has turned, by UTC, which is within a second of the time that goes by it.
        val turned = (280.46061837 + 360.98564736629 * days - 0.00479 * sin(node) * cos(tilt)) * RAD
        val hour = turned + longitude * RAD - ascension
        val phi = latitude * RAD
        val altitude = asin((sin(phi) * sin(declination) + cos(phi) * cos(declination) * cos(hour)).coerceIn(-1.0, 1.0))
        val azimuth = atan2(sin(hour), cos(hour) * sin(phi) - tan(declination) * cos(phi)) / RAD + 180
        return azimuth - 360 * floor(azimuth / 360) to altitude / RAD
    }

    // How much higher the air makes it look, in degrees (Saemundsson), at sea level; nothing once it is well below the level.
    private fun refraction(altitude: Double): Double = if (altitude < -1) 0.0 else 1.02 / tan((altitude + 10.3 / (altitude + 5.11)) * RAD) / 60

    // The middle of the sun when its upper edge is on the level, the air counted in: what almanacs call rising and setting.
    private const val RISING = -0.833

    // Out of doors one can still read a map until the sun is so far down (civil twilight).
    private const val LIGHT = -6.0
    private const val STEP = 600.0
    private const val AHEAD = 69.0
    private const val RAD = PI / 180
}
