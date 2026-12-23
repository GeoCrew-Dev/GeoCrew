package org.geocrew.core.project

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.Shapes.Xy

class CircledTest {
    private fun shape(type: String, coordinates: String) = Json.parseToJsonElement("""{"type": "$type", "coordinates": $coordinates}""").jsonObject

    private fun point(x: Double, y: Double) = shape("Point", "[$x, $y]")

    // An L: 4 by 4 with its upper right quarter cut out, drawn without closing it.
    private val ell = Circled(listOf(Xy(0.0, 0.0), Xy(4.0, 0.0), Xy(4.0, 2.0), Xy(2.0, 2.0), Xy(2.0, 4.0), Xy(0.0, 4.0)))

    @Test
    fun aBentRingTakesThePointsInItAndNotThoseInItsNotch() {
        assertTrue(ell.takes(point(1.0, 3.0)))
        assertTrue(ell.takes(point(3.0, 1.0)))
        assertTrue(ell.takes(point(4.0, 1.0)), "on its edge")
        assertFalse(ell.takes(point(3.0, 3.0)), "in the notch, within its box")
        assertFalse(ell.takes(point(-1.0, 3.0)))
        assertTrue(ell.takes(shape("MultiPoint", "[[9, 9], [1, 1]]")))
        assertFalse(ell.takes(null))
        assertFalse(ell.takes(shape("Point", "[]")), "no position")
        assertFalse(ell.takes(shape("Polygon", "[]")))
    }

    @Test
    fun linesAndAreasAreTakenByAnyPartOfThem() {
        assertTrue(ell.takes(shape("LineString", "[[-5, 1], [9, 1]]")), "through it, with no corner in it")
        assertFalse(ell.takes(shape("LineString", "[[2.5, 5], [5, 2.5]]")), "past the notch")
        assertFalse(ell.takes(shape("LineString", "[[2.5, 3.5], [3.5, 2.5]]")), "all in the notch")
        assertTrue(ell.takes(shape("MultiLineString", "[[[9, 9], [8, 8]], [[1, 1], [1, 1.5]]]")))
        assertTrue(ell.takes(shape("Polygon", "[[[0.5, 0.5], [0.6, 0.5], [0.6, 0.6], [0.5, 0.5]]]")), "all in it")
        assertTrue(ell.takes(shape("Polygon", "[[[-9, -9], [9, -9], [9, 9], [-9, 9], [-9, -9]]]")), "it lies in the area whole")
        assertFalse(ell.takes(shape("Polygon", "[[[-9, -9], [9, -9], [9, 9], [-9, 9], [-9, -9]], [[-1, -1], [5, -1], [5, 5], [-1, 5], [-1, -1]]]")), "in the area's hole")
        assertTrue(ell.takes(shape("MultiPolygon", "[[[[8, 8], [9, 8], [9, 9], [8, 8]]], [[[3, 1], [7, 1], [7, 1.5], [3, 1]]]]")), "one of two parts")
    }

    @Test
    fun fewerThanThreeCornersTakeNothing() {
        for (corners in listOf(emptyList(), listOf(Xy(1.0, 1.0)), listOf(Xy(0.0, 0.0), Xy(2.0, 2.0)))) assertFalse(Circled(corners).takes(point(1.0, 1.0)))
    }

    @Test
    fun overTheMeridianItGoesTheShortWay() {
        val ring = Circled(listOf(Xy(179.0, -1.0), Xy(-179.0, -1.0), Xy(-179.0, 1.0), Xy(179.0, 1.0)))
        assertTrue(ring.takes(point(179.5, 0.0)))
        assertTrue(ring.takes(point(-179.5, 0.0)))
        assertFalse(ring.takes(point(0.0, 0.0)), "the long way round")
        assertTrue(ring.takes(shape("LineString", "[[-178, 0.5], [-179.5, 0.5]]")))
        val other = Circled(listOf(Xy(-179.0, -1.0), Xy(179.0, -1.0), Xy(179.0, 1.0), Xy(-179.0, 1.0)))
        assertTrue(other.takes(point(179.5, 0.0)))
        assertTrue(other.takes(point(-179.5, 0.0)))
    }

    /** A ring of thousands of corners round a wavy shore, against the distance and angle each place was made from. */
    @Test
    fun aRingOfManyCornersAgreesWithHowItWasMade() {
        fun reach(a: Double) = 0.01 * (1 + 0.3 * sin(9 * a))
        val ring = Circled((0 until 3000).map { val a = it * 2 * Math.PI / 3000; Xy(114.3 + reach(a) * cos(a), 30.6 + reach(a) * sin(a)) })
        val random = Random(7)
        var inside = 0
        repeat(5000) {
            val x = random.nextDouble(-0.015, 0.015)
            val y = random.nextDouble(-0.015, 0.015)
            val out = hypot(x, y) - reach(Math.atan2(y, x))
            // Nearer the shore than the ring's sides bend, either answer will do.
            if (Math.abs(out) > 1e-6) {
                assertEquals(out < 0, ring.takes(point(114.3 + x, 30.6 + y)), "$x $y")
                if (out < 0) inside++
            }
        }
        assertTrue(inside in 1000..3000, "$inside")
    }
}
