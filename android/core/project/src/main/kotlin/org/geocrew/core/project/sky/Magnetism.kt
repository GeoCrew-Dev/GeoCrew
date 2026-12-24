package org.geocrew.core.project.sky

import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where a compass points: the World Magnetic Model for 2025 (WMM2025, by the
 * US National Centers for Environmental Information and the British
 * Geological Survey; CC0, docs/licenses.md), worked out here and not asked
 * of the phone, whose own model is as old as its Android and up to a degree
 * off. Iron, some rocks and power lines near the phone are no part of it.
 */
object Magnetism {
    /** Which way the field goes: [declination] of the needle from true north, east of it positive, and [inclination] down from the level, both in degrees; its [strength] in nanoteslas. */
    class Field(val declination: Double, val inclination: Double, val strength: Double)

    /** The model is made to be used until then; after that it is off by more each year. */
    val until: Instant = Instant.parse("2030-01-01T00:00:00Z")

    /** The field at [longitude], [latitude] (degrees, WGS 84), [height] metres above the ellipsoid, at [time] in milliseconds since 1970. */
    fun at(longitude: Double, latitude: Double, height: Double = 0.0, time: Long): Field {
        // At the poles east is no direction; a phone's clock may be reset to 1970 or run away.
        val phi = latitude.coerceIn(-89.999, 89.999) * PI / 180
        val lambda = longitude * PI / 180
        val years = (yearOf(time) - EPOCH).coerceIn(-10.0, 10.0)
        // From the ellipsoid to the sphere: the distance from the earth's middle, and the latitude there.
        val e2 = FLATTENING * (2 - FLATTENING)
        val curve = RADIUS / sqrt(1 - e2 * sin(phi) * sin(phi))
        val km = height / 1000
        val out = (curve + km) * cos(phi)
        val up = (curve * (1 - e2) + km) * sin(phi)
        val r = hypot(out, up)
        val round = asin(up / r)
        val (p, dp) = legendre(sin(round), cos(round))
        var north = 0.0
        var east = 0.0
        var down = 0.0
        for (n in 1..DEGREE) {
            val far = Math.pow(SPHERE / r, n + 2.0)
            for (m in 0..n) {
                val i = index(n, m)
                val g = COEFFICIENTS[4 * i] + years * COEFFICIENTS[4 * i + 2]
                val h = COEFFICIENTS[4 * i + 1] + years * COEFFICIENTS[4 * i + 3]
                val along = g * cos(m * lambda) + h * sin(m * lambda)
                north -= far * along * dp[i]
                east += far * m * (g * sin(m * lambda) - h * cos(m * lambda)) * p[i] / cos(round)
                down -= far * (n + 1) * along * p[i]
            }
        }
        // Back to the level of the ellipsoid.
        val turn = round - phi
        val x = north * cos(turn) - down * sin(turn)
        val z = north * sin(turn) + down * cos(turn)
        val level = hypot(x, east)
        return Field(atan2(east, x) * 180 / PI, atan2(z, level) * 180 / PI, hypot(level, z))
    }

    /** The declination of a [Field] alone. */
    fun declination(longitude: Double, latitude: Double, height: Double = 0.0, time: Long): Double = at(longitude, latitude, height, time).declination

    // The associated Legendre functions of [s], the sine of the latitude (its cosine [c]), Schmidt's half normalized ones, and
    // how they change with the latitude.
    private fun legendre(s: Double, c: Double): Pair<DoubleArray, DoubleArray> {
        val p = DoubleArray(index(DEGREE, DEGREE) + 1)
        val dp = DoubleArray(p.size)
        fun p(n: Int, m: Int) = if (n == 0) 1.0 else if (m > n) 0.0 else p[index(n, m)]
        for (n in 1..DEGREE) for (m in 0..n) {
            p[index(n, m)] = if (n == m) (if (n == 1) 1.0 else sqrt((2.0 * n - 1) / (2.0 * n))) * c * p(n - 1, n - 1)
            else ((2 * n - 1) * s * p(n - 1, m) - (if (n > 1) sqrt((n - 1.0) * (n - 1) - m * m) * p(n - 2, m) else 0.0)) / sqrt(n * n - m * m.toDouble())
        }
        for (n in 1..DEGREE) for (m in 0..n) dp[index(n, m)] = (sqrt(n * n - m * m.toDouble()) * p(n - 1, m) - n * s * p(n, m)) / c
        return p to dp
    }

    private fun index(n: Int, m: Int) = n * (n + 1) / 2 + m - 1

    // 2026.98 for Christmas Eve of 2026.
    private fun yearOf(time: Long): Double {
        val at = Instant.ofEpochMilli(time).atOffset(ZoneOffset.UTC)
        val start = at.withDayOfYear(1).toLocalDate().atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        return at.year + (time - start) / 86_400_000.0 / at.toLocalDate().lengthOfYear()
    }

    private const val DEGREE = 12
    private const val EPOCH = 2025.0
    private const val RADIUS = 6378.137
    private const val FLATTENING = 1 / 298.257223563

    // The sphere the model is given on, in kilometres.
    private const val SPHERE = 6371.2

    // WMM.COF of 13 November 2024: n, m, g, h, and how much both change a year, in nanoteslas; n and m go up in order and are not kept.
    private val COEFFICIENTS: DoubleArray = """
        1 0 -29351.8 0.0 12.0 0.0  1 1 -1410.8 4545.4 9.7 -21.5  2 0 -2556.6 0.0 -11.6 0.0
        2 1 2951.1 -3133.6 -5.2 -27.7  2 2 1649.3 -815.1 -8.0 -12.1  3 0 1361.0 0.0 -1.3 0.0
        3 1 -2404.1 -56.6 -4.2 4.0  3 2 1243.8 237.5 0.4 -0.3  3 3 453.6 -549.5 -15.6 -4.1
        4 0 895.0 0.0 -1.6 0.0  4 1 799.5 278.6 -2.4 -1.1  4 2 55.7 -133.9 -6.0 4.1
        4 3 -281.1 212.0 5.6 1.6  4 4 12.1 -375.6 -7.0 -4.4  5 0 -233.2 0.0 0.6 0.0
        5 1 368.9 45.4 1.4 -0.5  5 2 187.2 220.2 0.0 2.2  5 3 -138.7 -122.9 0.6 0.4
        5 4 -142.0 43.0 2.2 1.7  5 5 20.9 106.1 0.9 1.9  6 0 64.4 0.0 -0.2 0.0
        6 1 63.8 -18.4 -0.4 0.3  6 2 76.9 16.8 0.9 -1.6  6 3 -115.7 48.8 1.2 -0.4
        6 4 -40.9 -59.8 -0.9 0.9  6 5 14.9 10.9 0.3 0.7  6 6 -60.7 72.7 0.9 0.9
        7 0 79.5 0.0 0.0 0.0  7 1 -77.0 -48.9 -0.1 0.6  7 2 -8.8 -14.4 -0.1 0.5
        7 3 59.3 -1.0 0.5 -0.8  7 4 15.8 23.4 -0.1 0.0  7 5 2.5 -7.4 -0.8 -1.0
        7 6 -11.1 -25.1 -0.8 0.6  7 7 14.2 -2.3 0.8 -0.2  8 0 23.2 0.0 -0.1 0.0
        8 1 10.8 7.1 0.2 -0.2  8 2 -17.5 -12.6 0.0 0.5  8 3 2.0 11.4 0.5 -0.4
        8 4 -21.7 -9.7 -0.1 0.4  8 5 16.9 12.7 0.3 -0.5  8 6 15.0 0.7 0.2 -0.6
        8 7 -16.8 -5.2 0.0 0.3  8 8 0.9 3.9 0.2 0.2  9 0 4.6 0.0 0.0 0.0
        9 1 7.8 -24.8 -0.1 -0.3  9 2 3.0 12.2 0.1 0.3  9 3 -0.2 8.3 0.3 -0.3
        9 4 -2.5 -3.3 -0.3 0.3  9 5 -13.1 -5.2 0.0 0.2  9 6 2.4 7.2 0.3 -0.1
        9 7 8.6 -0.6 -0.1 -0.2  9 8 -8.7 0.8 0.1 0.4  9 9 -12.9 10.0 -0.1 0.1
        10 0 -1.3 0.0 0.1 0.0  10 1 -6.4 3.3 0.0 0.0  10 2 0.2 0.0 0.1 0.0
        10 3 2.0 2.4 0.1 -0.2  10 4 -1.0 5.3 0.0 0.1  10 5 -0.6 -9.1 -0.3 -0.1
        10 6 -0.9 0.4 0.0 0.1  10 7 1.5 -4.2 -0.1 0.0  10 8 0.9 -3.8 -0.1 -0.1
        10 9 -2.7 0.9 0.0 0.2  10 10 -3.9 -9.1 0.0 0.0  11 0 2.9 0.0 0.0 0.0
        11 1 -1.5 0.0 0.0 0.0  11 2 -2.5 2.9 0.0 0.1  11 3 2.4 -0.6 0.0 0.0
        11 4 -0.6 0.2 0.0 0.1  11 5 -0.1 0.5 -0.1 0.0  11 6 -0.6 -0.3 0.0 0.0
        11 7 -0.1 -1.2 0.0 0.1  11 8 1.1 -1.7 -0.1 0.0  11 9 -1.0 -2.9 -0.1 0.0
        11 10 -0.2 -1.8 -0.1 0.0  11 11 2.6 -2.3 -0.1 0.0  12 0 -2.0 0.0 0.0 0.0
        12 1 -0.2 -1.3 0.0 0.0  12 2 0.3 0.7 0.0 0.0  12 3 1.2 1.0 0.0 -0.1
        12 4 -1.3 -1.4 0.0 0.1  12 5 0.6 0.0 0.0 0.0  12 6 0.6 0.6 0.1 0.0
        12 7 0.5 -0.1 0.0 0.0  12 8 -0.1 0.8 0.0 0.0  12 9 -0.4 0.1 0.0 0.0
        12 10 -0.2 -1.0 -0.1 0.0  12 11 -1.3 0.1 0.0 0.0  12 12 -0.7 0.2 -0.1 -0.1
    """.split(Regex("\\s+")).filter { it.isNotEmpty() }.map { it.toDouble() }.chunked(6).flatMap { it.drop(2) }.toDoubleArray()
}
