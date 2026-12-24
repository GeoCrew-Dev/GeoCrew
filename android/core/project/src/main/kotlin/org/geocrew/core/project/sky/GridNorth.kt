package org.geocrew.core.project.sky

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/** Which way is up on a sheet drawn in a Gauss-Krüger or UTM zone: north by its grid, true north only on its central meridian. */
object GridNorth {
    /** The central meridian of the zone [longitude] is in, zones being 3 or 6 degrees [wide]; the 6 degree ones are UTM's too. */
    fun meridian(longitude: Double, wide: Int): Int = if (wide == 3) (longitude / 3).roundToInt() * 3 else floor(longitude / 6).toInt() * 6 + 3

    /**
     * The convergence at [longitude], [latitude] in a zone about [meridian], in degrees: how far the grid's north lies
     * clockwise from true north, so more than nothing east of the meridian, north of the equator. By the usual
     * series on the ellipsoid (CGCS2000's; WGS 84's gives the same), good to a thousandth of a second within a zone.
     */
    fun convergence(longitude: Double, latitude: Double, meridian: Double): Double {
        val phi = latitude * PI / 180
        // The short way round, over the date line too.
        val away = (longitude - meridian).let { it - 360 * floor((it + 180) / 360) } * PI / 180
        val c2 = cos(phi) * cos(phi)
        val eta2 = SECOND * c2
        val t2 = tan(phi) * tan(phi)
        val l2 = away * away
        return away * sin(phi) * (1 + l2 * c2 / 3 * (1 + 3 * eta2 + 2 * eta2 * eta2) + l2 * l2 * c2 * c2 / 15 * (2 - t2)) * 180 / PI
    }

    // The second eccentricity, squared.
    private const val FLATTENING = 1 / 298.257222101
    private const val SECOND = FLATTENING * (2 - FLATTENING) / ((1 - FLATTENING) * (1 - FLATTENING))
}
