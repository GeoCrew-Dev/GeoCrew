package org.geocrew.core.project

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToLong
import kotlin.math.tan

/** Sums for contours drawn of what a map shows and nowhere else: how far apart they are at a zoom, and Web Mercator, in which the map shows it. */
object ScreenContours {
    /** Intervals people read a map by, in metres. */
    val INTERVALS = listOf(0.5, 1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0)

    /** More levels than this on one screen run together; with fewer than so many there is little to see. */
    const val MOST_LEVELS = 40
    const val FEWEST_LEVELS = 4

    /**
     * How far apart contours are at map zoom [zoom] where the heights run from
     * [lowest] to [highest]: as on a paper map of about that scale, wider in
     * high mountains and closer, by two steps at most, on flat ground, where
     * finer ones would only show the DEM's own errors.
     */
    fun interval(zoom: Double, lowest: Double, highest: Double): Double {
        val usual = when {
            zoom < 7 -> 500.0
            zoom < 9 -> 200.0
            zoom < 11 -> 100.0
            zoom < 12 -> 50.0
            zoom < 14 -> 20.0
            zoom < 15.5 -> 10.0
            zoom < 17 -> 5.0
            else -> 2.0
        }
        var i = INTERVALS.indexOf(usual)
        val least = (i - 2).coerceAtLeast(0)
        while (i < INTERVALS.lastIndex && Contours.levels(lowest, highest, INTERVALS[i]) > MOST_LEVELS) i++
        while (i > least && Contours.levels(lowest, highest, INTERVALS[i]) < FEWEST_LEVELS) i--
        return INTERVALS[i]
    }

    /** Whether the contour at [height] is one of every fifth, drawn thicker and with its height. */
    fun major(height: Double, interval: Double): Boolean = (height / interval).roundToLong() % 5 == 0L

    /** Longitude and latitude in degrees as Web Mercator's metres. */
    fun toMercator(longitude: Double, latitude: Double): Shapes.Xy =
        Shapes.Xy(Math.toRadians(longitude) * RADIUS, ln(tan(PI / 4 + Math.toRadians(latitude.coerceIn(-MOST_LATITUDE, MOST_LATITUDE)) / 2)) * RADIUS)

    fun fromMercator(x: Double, y: Double): Shapes.Xy = Shapes.Xy(Math.toDegrees(x / RADIUS), Math.toDegrees(2 * atan(exp(y / RADIUS)) - PI / 2))

    /** A box of Web Mercator's metres as a grid of about [pixels] cells on its longer side. */
    fun size(width: Double, height: Double, pixels: Int): Pair<Int, Int> {
        val cell = maxOf(abs(width), abs(height)) / pixels
        return (abs(width) / cell).roundToLong().toInt().coerceAtLeast(2) to (abs(height) / cell).roundToLong().toInt().coerceAtLeast(2)
    }

    private const val RADIUS = 6_378_137.0
    private const val MOST_LATITUDE = 85.0511
}
