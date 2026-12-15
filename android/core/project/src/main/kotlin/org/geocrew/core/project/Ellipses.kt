package org.geocrew.core.project

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.geocrew.core.project.Shapes.Xy

/**
 * The standard deviational ellipse of points on the plane (coordinates in
 * metres, say): centred on their mean, its axes along the principal
 * directions of their spread, each half-axis one standard deviation along it
 * (the square root of the covariance matrix's eigenvalue, the matrix taken
 * over n), with no √2 factor.
 */
object Ellipses {
    /** The ellipse: its [centre], half-axes [major] ≥ [minor], and the major axis's bearing from north, clockwise, 0 up to 180 degrees. */
    data class Ellipse(val centre: Xy, val major: Double, val minor: Double, val azimuth: Double, val points: Int)

    /** The ellipse of [points]; null for fewer than three or all on one line (no spread across it). */
    fun of(points: List<Xy>): Ellipse? {
        if (points.size < 3) return null
        val n = points.size
        val mx = points.sumOf { it.x } / n
        val my = points.sumOf { it.y } / n
        // About the mean, so coordinates in the millions lose no digits.
        val a = points.sumOf { (it.x - mx) * (it.x - mx) } / n
        val c = points.sumOf { (it.y - my) * (it.y - my) } / n
        val b = points.sumOf { (it.x - mx) * (it.y - my) } / n
        val half = (a + c) / 2
        val root = sqrt(((a - c) / 2) * ((a - c) / 2) + b * b)
        val large = half + root
        val small = half - root
        if (!(small > large * 1e-12)) return null
        val fromEast = 0.5 * atan2(2 * b, a - c)
        var azimuth = 90.0 - Math.toDegrees(fromEast)
        azimuth = ((azimuth % 180.0) + 180.0) % 180.0
        return Ellipse(Xy(mx, my), sqrt(large), sqrt(small), azimuth, n)
    }

    /** [e]'s outline as a closed ring of [sides] sides, counter-clockwise from the end of its major axis. */
    fun ring(e: Ellipse, sides: Int = 72): List<Xy> {
        require(sides >= 3) { "at least 3 sides" }
        val t = Math.toRadians(90.0 - e.azimuth)
        val open = (0 until sides).map { k ->
            val u = 2 * Math.PI * k / sides
            val x = e.major * cos(u)
            val y = e.minor * sin(u)
            Xy(e.centre.x + x * cos(t) - y * sin(t), e.centre.y + x * sin(t) + y * cos(t))
        }
        return open + open[0]
    }
}
