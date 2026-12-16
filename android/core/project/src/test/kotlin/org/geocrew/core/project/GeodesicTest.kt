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

    @Test
    fun goingADistanceAtABearingComesBackByTheOtherFormula() {
        // North along the meridian: 30° to 31° is 110860.9256 m (Simpson's rule on the meridian arc, as above).
        val north = Geodesic.destination(Xy(114.0, 30.0), 0.0, 110860.9256)
        assertEquals(114.0, north.x, 1e-9)
        assertEquals(31.0, north.y, 1e-7)
        // East on the equator: the semi-major axis's arc, so a degree is 6378137 × π / 180 m.
        val east = Geodesic.destination(Xy(10.0, 0.0), 90.0, 6378137.0 * Math.PI / 180)
        assertEquals(11.0, east.x, 1e-9)
        assertEquals(0.0, east.y, 1e-9)
        // Off the grid, 37.3 km at 123.4° from (114.98765, 45.1234), and 450° the same as 90°: checked by the inverse formula.
        val from = Xy(114.98765, 45.1234)
        val there = Geodesic.destination(from, 123.4, 37_300.0)
        assertEquals(37_300.0, Geodesic.distance(from, there), 1e-4)
        assertEquals(Geodesic.destination(from, 90.0, 5000.0), Geodesic.destination(from, 450.0, 5000.0))
        // Across the antimeridian: east of 179.9° comes out west of −179.9°.
        val over = Geodesic.destination(Xy(179.9, 0.0), 90.0, 6378137.0 * Math.PI / 180 * 0.2)
        assertEquals(-179.9, over.x, 1e-9)
        assertEquals(from, Geodesic.destination(from, 17.0, 0.0))
        // A centimetre still moves it.
        assertEquals(0.01, Geodesic.distance(from, Geodesic.destination(from, 300.0, 0.01)), 1e-6)
    }
}
