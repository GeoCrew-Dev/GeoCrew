package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import org.geocrew.core.project.Shapes.Xy

/** Distances on the WGS 84 ellipsoid from longitude and latitude (degrees). */
object Geodesic {
    private const val A = 6378137.0
    private const val F = 1 / 298.257223563
    private const val B = A * (1 - F)

    /**
     * The shortest distance on the ellipsoid from [from] to [to] (longitude,
     * latitude), in metres, by Vincenty's inverse formula; for the nearly
     * antipodal points where it does not settle, the great circle on the
     * sphere of the same area ([Areas.RADIUS]).
     */
    fun distance(from: Xy, to: Xy): Double = inverse(from, to) { distance, _, _ -> distance }

    /**
     * The azimuth in degrees clockwise from true north, from 0 up to 360, at
     * which the shortest way on the ellipsoid from [from] to [to] (longitude,
     * latitude) sets off; null when they are one place, or so nearly
     * antipodal that the formula does not settle.
     */
    fun azimuth(from: Xy, to: Xy): Double? = inverse(from, to) { distance, east, north ->
        if (distance == 0.0 || (east == 0.0 && north == 0.0)) null else (Math.toDegrees(atan2(east, north)) + 360) % 360
    }

    // Vincenty's inverse formula: gives [read] the distance and which way it sets off, by its parts to the east and north (0 and 0 when there is no telling).
    private inline fun <T> inverse(from: Xy, to: Xy, read: (distance: Double, east: Double, north: Double) -> T): T {
        if (from == to) return read(0.0, 0.0, 0.0)
        val l = Math.toRadians(to.x - from.x)
        val u1 = atan((1 - F) * tan(Math.toRadians(from.y)))
        val u2 = atan((1 - F) * tan(Math.toRadians(to.y)))
        val sinU1 = sin(u1); val cosU1 = cos(u1)
        val sinU2 = sin(u2); val cosU2 = cos(u2)
        var lambda = l
        repeat(200) {
            val sinLambda = sin(lambda); val cosLambda = cos(lambda)
            val sinSigma = sqrt((cosU2 * sinLambda) * (cosU2 * sinLambda) + (cosU1 * sinU2 - sinU1 * cosU2 * cosLambda).let { it * it })
            if (sinSigma == 0.0) return read(0.0, 0.0, 0.0)
            val cosSigma = sinU1 * sinU2 + cosU1 * cosU2 * cosLambda
            val sigma = atan2(sinSigma, cosSigma)
            val sinAlpha = cosU1 * cosU2 * sinLambda / sinSigma
            val cos2Alpha = 1 - sinAlpha * sinAlpha
            val cos2SigmaM = if (cos2Alpha == 0.0) 0.0 else cosSigma - 2 * sinU1 * sinU2 / cos2Alpha
            val c = F / 16 * cos2Alpha * (4 + F * (4 - 3 * cos2Alpha))
            val previous = lambda
            lambda = l + (1 - c) * F * sinAlpha * (sigma + c * sinSigma * (cos2SigmaM + c * cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)))
            if (abs(lambda - previous) < 1e-12) {
                val uu = cos2Alpha * (A * A - B * B) / (B * B)
                val bigA = 1 + uu / 16384 * (4096 + uu * (-768 + uu * (320 - 175 * uu)))
                val bigB = uu / 1024 * (256 + uu * (-128 + uu * (74 - 47 * uu)))
                val deltaSigma = bigB * sinSigma * (
                    cos2SigmaM + bigB / 4 * (
                        cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM) -
                            bigB / 6 * cos2SigmaM * (-3 + 4 * sinSigma * sinSigma) * (-3 + 4 * cos2SigmaM * cos2SigmaM)
                        )
                    )
                return read(B * bigA * (sigma - deltaSigma), cosU2 * sin(lambda), cosU1 * sinU2 - sinU1 * cosU2 * cos(lambda))
            }
        }
        return read(greatCircle(from, to), 0.0, 0.0)
    }

    private fun greatCircle(from: Xy, to: Xy): Double {
        val p1 = Math.toRadians(from.y); val p2 = Math.toRadians(to.y)
        val dp = p2 - p1; val dl = Math.toRadians(to.x - from.x)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * Areas.RADIUS * atan2(sqrt(h), sqrt(1 - h))
    }

    /**
     * The place [distance] metres from [from] (longitude, latitude) setting
     * off at [azimuth] degrees clockwise from true north, along the shortest
     * way on the ellipsoid, by Vincenty's direct formula; its longitude kept
     * from −180 up to 180.
     */
    fun destination(from: Xy, azimuth: Double, distance: Double): Xy {
        require(distance >= 0 && distance.isFinite()) { "distance is 0 or more" }
        require(azimuth.isFinite()) { "azimuth is a number" }
        if (distance == 0.0) return from
        val alpha1 = Math.toRadians(azimuth)
        val sinAlpha1 = sin(alpha1)
        val cosAlpha1 = cos(alpha1)
        val tanU1 = (1 - F) * tan(Math.toRadians(from.y))
        val cosU1 = 1 / sqrt(1 + tanU1 * tanU1)
        val sinU1 = tanU1 * cosU1
        val sigma1 = atan2(tanU1, cosAlpha1)
        val sinAlpha = cosU1 * sinAlpha1
        val cos2Alpha = 1 - sinAlpha * sinAlpha
        val uu = cos2Alpha * (A * A - B * B) / (B * B)
        val bigA = 1 + uu / 16384 * (4096 + uu * (-768 + uu * (320 - 175 * uu)))
        val bigB = uu / 1024 * (256 + uu * (-128 + uu * (74 - 47 * uu)))
        var sigma = distance / (B * bigA)
        var sinSigma = sin(sigma)
        var cosSigma = cos(sigma)
        var cos2SigmaM = cos(2 * sigma1 + sigma)
        for (round in 0 until 200) {
            cos2SigmaM = cos(2 * sigma1 + sigma)
            sinSigma = sin(sigma)
            cosSigma = cos(sigma)
            val deltaSigma = bigB * sinSigma * (
                cos2SigmaM + bigB / 4 * (
                    cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM) -
                        bigB / 6 * cos2SigmaM * (-3 + 4 * sinSigma * sinSigma) * (-3 + 4 * cos2SigmaM * cos2SigmaM)
                    )
                )
            val previous = sigma
            sigma = distance / (B * bigA) + deltaSigma
            if (abs(sigma - previous) < 1e-12) break
        }
        sinSigma = sin(sigma)
        cosSigma = cos(sigma)
        cos2SigmaM = cos(2 * sigma1 + sigma)
        val across = sinU1 * sinSigma - cosU1 * cosSigma * cosAlpha1
        val latitude = atan2(sinU1 * cosSigma + cosU1 * sinSigma * cosAlpha1, (1 - F) * sqrt(sinAlpha * sinAlpha + across * across))
        val lambda = atan2(sinSigma * sinAlpha1, cosU1 * cosSigma - sinU1 * sinSigma * cosAlpha1)
        val c = F / 16 * cos2Alpha * (4 + F * (4 - 3 * cos2Alpha))
        val l = lambda - (1 - c) * F * sinAlpha * (sigma + c * sinSigma * (cos2SigmaM + c * cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)))
        val longitude = ((from.x + Math.toDegrees(l) + 180) % 360 + 360) % 360 - 180
        return Xy(longitude, Math.toDegrees(latitude))
    }

    /** The length of [line] (longitude, latitude), each edge the shortest way on the ellipsoid, in metres. */
    fun length(line: List<Xy>): Double = line.zipWithNext().sumOf { (a, b) -> distance(a, b) }
}
