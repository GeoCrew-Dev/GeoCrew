package org.geocrew.core.project

import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Xy

class GeodesicTest {
    private fun dms(d: Int, m: Int, s: Double) = (if (d < 0) -1 else 1) * (kotlin.math.abs(d) + m / 60.0 + s / 3600)

    @Test
    fun flindersPeakToBuninyongIsVincentysOwnExample() {
        // Vincenty (1975) and Geoscience Australia's worked example: 54 972.271 m on GRS80, the same to the millimetre on WGS 84.
        val flinders = Xy(dms(144, 25, 29.52440), -dms(37, 57, 3.72030))
        val buninyong = Xy(dms(143, 55, 35.38390), -dms(37, 39, 10.15610))
        assertEquals(54972.271, Geodesic.distance(flinders, buninyong), 0.002)
        assertEquals(Geodesic.distance(flinders, buninyong), Geodesic.distance(buninyong, flinders), 1e-6)
    }

    @Test
    fun aMetreIsAMetreAndAntipodesStillGiveAnAnswer() {
        // One metre north at 30.123° N: dφ = 1 / M.
        val a = 6378137.0
        val e2 = (1 / 298.257223563) * (2 - 1 / 298.257223563)
        val phi = Math.toRadians(30.123)
        val m = a * (1 - e2) / (1 - e2 * sin(phi).pow(2)).pow(1.5)
        val n = a / sqrt(1 - e2 * sin(phi).pow(2))
        val start = Xy(114.987654, 30.123)
        assertEquals(1.0, Geodesic.distance(start, Xy(114.987654, 30.123 + Math.toDegrees(1 / m))), 1e-6)
        assertEquals(1.0, Geodesic.distance(start, Xy(114.987654 + Math.toDegrees(1 / (n * cos(phi))), 30.123)), 1e-6)
        assertEquals(0.0, Geodesic.distance(start, start))
        // Nearly antipodal, where Vincenty does not settle: about half the way round, 20 000 km.
        val far = Geodesic.distance(Xy(0.0, 0.0), Xy(179.7, 0.5))
        assertTrue(far > 19_900_000 && far < 20_040_000, "$far")
        assertEquals(2.0, Geodesic.length(listOf(start, Xy(114.987654, 30.123 + Math.toDegrees(1 / m)), start)), 1e-6)
        assertEquals(0.0, Geodesic.length(listOf(start)))
    }
}
