package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import org.geocrew.core.project.Shapes.Xy

/**
 * Areas on the WGS 84 ellipsoid from longitude and latitude, by way of the
 * authalic latitude: the sphere of radius [RADIUS] whose areas equal the
 * ellipsoid's, on which each latitude is moved to the one that keeps the
 * area between it and the equator. A sphere of the mean radius instead is
 * about 0.2 % off at 45°.
 */
object Areas {
    /** The radius of the sphere of WGS 84's area, in metres. */
    const val RADIUS = 6371007.18

    private const val A = 6378137.0
    private const val F = 1 / 298.257223563
    private val E2 = F * (2 - F)
    private val E = sqrt(E2)

    // q of the authalic latitude, for latitude's sine s.
    private fun q(s: Double): Double = (1 - E2) * (s / (1 - E2 * s * s) - ln((1 - E * s) / (1 + E * s)) / (2 * E))

    private val QP = q(1.0)

    /** The sine of the authalic latitude of [latitude] (degrees). */
    fun authalicSine(latitude: Double): Double = q(sin(Math.toRadians(latitude))) / QP

    /**
     * The area, in square metres, of [ring] (longitude, latitude), its edges
     * taken as straight on an equal-area cylinder (as good as great circles
     * for the short edges of a map); a ring crossing the 180th meridian is
     * read the short way round. 0 for fewer than three points.
     */
    fun ring(ring: List<Xy>): Double {
        if (ring.size < 3) return 0.0
        val sines = ring.map { authalicSine(it.y) }
        var sum = 0.0
        for (i in ring.indices) {
            val j = (i + 1) % ring.size
            var d = ring[j].x - ring[i].x
            while (d > 180) d -= 360
            while (d < -180) d += 360
            sum += Math.toRadians(d) * (sines[i] + sines[j])
        }
        return abs(sum) / 2 * RADIUS * RADIUS
    }

    /** The area of [rings] (longitude, latitude): the first ring's, less its holes', in square metres. */
    fun area(rings: List<List<Xy>>): Double =
        if (rings.isEmpty()) 0.0 else (ring(rings[0]) - rings.drop(1).sumOf { ring(it) }).coerceAtLeast(0.0)
}
