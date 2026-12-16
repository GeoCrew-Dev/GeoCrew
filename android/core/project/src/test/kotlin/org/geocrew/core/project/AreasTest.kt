package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Xy

class AreasTest {
    private val a = 6378137.0
    private val f = 1 / 298.257223563
    private val e2 = f * (2 - f)

    // Independently: the ellipsoid's area between two parallels over [dLon] degrees, ∫ M N cos φ dφ dλ by Simpson's rule.
    private fun band(lat0: Double, lat1: Double, dLon: Double): Double {
        val n = 2000
        val h = Math.toRadians(lat1 - lat0) / n
        fun g(phi: Double): Double {
            val w = 1 - e2 * sin(phi).pow(2)
            return a * (1 - e2) / w.pow(1.5) * (a / sqrt(w)) * cos(phi)
        }
        var s = g(Math.toRadians(lat0)) + g(Math.toRadians(lat1))
        for (i in 1 until n) s += (if (i % 2 == 1) 4 else 2) * g(Math.toRadians(lat0) + i * h)
        return s * h / 3 * Math.toRadians(dLon)
    }

    @Test
    fun aDegreeSquareAt45DegreesIsTheEllipsoidsAreaNotTheMeanSpheres() {
        val cell = listOf(Xy(114.0, 45.0), Xy(115.0, 45.0), Xy(115.0, 46.0), Xy(114.0, 46.0), Xy(114.0, 45.0))
        val expected = band(45.0, 46.0, 1.0)
        assertEquals(expected, Areas.ring(cell), expected * 1e-9)
        assertEquals(expected, Areas.ring(cell.reversed()), expected * 1e-9, "either way round")
        // The sphere of the mean radius 6 371 008.8 m: R² Δλ (sin φ1 − sin φ0), 0.2 % off.
        val sphere = 6371008.8.pow(2) * Math.toRadians(1.0) * (sin(Math.toRadians(46.0)) - sin(Math.toRadians(45.0)))
        assertTrue(abs(sphere - expected) / expected > 0.001, "the mean sphere is off: $sphere vs $expected")
    }

    @Test
    fun aMetreSquareTheAntimeridianAndHolesComeOutRight() {
        // One metre each way at 30.123° N: dφ = 1 / M, dλ = 1 / (N cos φ).
        val phi = Math.toRadians(30.123)
        val w = 1 - e2 * sin(phi).pow(2)
        val dLat = Math.toDegrees(1 / (a * (1 - e2) / w.pow(1.5)))
        val dLon = Math.toDegrees(1 / (a / sqrt(w) * cos(phi)))
        val x = 114.987654
        val small = listOf(Xy(x, 30.123), Xy(x + dLon, 30.123), Xy(x + dLon, 30.123 + dLat), Xy(x, 30.123 + dLat))
        assertEquals(1.0, Areas.ring(small), 1e-5, "not closed, and still a square metre")
        // Across 180°: from 179.5° E to 179.5° W is one degree, not 359.
        val across = listOf(Xy(179.5, -10.0), Xy(-179.5, -10.0), Xy(-179.5, -9.0), Xy(179.5, -9.0), Xy(179.5, -10.0))
        assertEquals(band(-10.0, -9.0, 1.0), Areas.ring(across), band(-10.0, -9.0, 1.0) * 1e-9)
        val hole = listOf(Xy(114.25, 45.25), Xy(114.75, 45.25), Xy(114.75, 45.75), Xy(114.25, 45.75), Xy(114.25, 45.25))
        val cell = listOf(Xy(114.0, 45.0), Xy(115.0, 45.0), Xy(115.0, 46.0), Xy(114.0, 46.0), Xy(114.0, 45.0))
        assertEquals(band(45.0, 46.0, 1.0) - band(45.25, 45.75, 0.5), Areas.area(listOf(cell, hole)), 10.0, "to 10 m² in 6 500 km²: the integral's own error is about 2")
        assertEquals(0.0, Areas.ring(listOf(Xy(114.0, 30.0), Xy(115.0, 30.0))), "a line has none")
        assertEquals(0.0, Areas.area(emptyList()))
    }

    // The authalic latitude from the series β = φ − (e²/3 + 31e⁴/180 + 59e⁶/560) sin 2φ + (17e⁴/360 + 61e⁶/1260) sin 4φ − 383e⁶/45360 sin 6φ
    // (Snyder, Map Projections, 3-18), worked out apart from the code: sin β at 45° is 0.7055216512, at 30.5° 0.5058514860, at −60° −0.8650532440.
    @Test
    fun theAuthalicSineMatchesItsSeriesAndRunsFromMinusOneToOne() {
        assertEquals(0.7055216512, Areas.authalicSine(45.0), 1e-9)
        assertEquals(0.5058514860, Areas.authalicSine(30.5), 1e-9)
        assertEquals(-0.8650532440, Areas.authalicSine(-60.0), 1e-9)
        assertEquals(0.0, Areas.authalicSine(0.0), 1e-15)
        assertEquals(1.0, Areas.authalicSine(90.0), 1e-12)
        assertEquals(-1.0, Areas.authalicSine(-90.0), 1e-12)
        assertTrue(Areas.authalicSine(45.0) < sin(Math.toRadians(45.0)), "the authalic latitude is a little nearer the equator")
        // Near the equator the logarithm in q loses relative precision (a few parts in 10⁷ at 1e-7°), but only about 1e-16 of it, far below a square millimetre of area.
        assertEquals(-Areas.authalicSine(1e-7), Areas.authalicSine(-1e-7), 1e-15)
    }
}
