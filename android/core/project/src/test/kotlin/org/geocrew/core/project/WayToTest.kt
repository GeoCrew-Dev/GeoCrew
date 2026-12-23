package org.geocrew.core.project

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Xy

class WayToTest {
    /** Each place is worked out from its bearing and distance by the direct formula, on its own; the way there must read them back. */
    @Test
    fun theWayReadsBackTheBearingAndDistanceAPlaceWasMadeFrom() {
        val starts = listOf(Xy(114.3, 30.6), Xy(0.0, 0.0), Xy(179.9999, -16.5), Xy(-179.9999, 65.0), Xy(87.6, 43.8), Xy(-70.0, -54.9))
        for (from in starts) for (bearing in listOf(0.0, 0.3, 44.9, 90.0, 179.99, 200.0, 270.0, 359.7)) for (metres in listOf(0.8, 37.0, 12_345.0, 900_000.0)) {
            val way = WayTo.of(from, Geodesic.destination(from, bearing, metres), 5.0)
            assertEquals(metres, way.metres, 1e-3, "$from $bearing $metres")
            val off = abs(way.bearing!! - bearing).let { minOf(it, 360 - it) }
            // A tenth of a millimetre to the side is a hundredth of a degree at less than a metre.
            assertTrue(off < 0.01, "$from $bearing $metres reads ${way.bearing}")
            assertTrue(way.bearing!! in 0.0..<360.0)
        }
    }

    @Test
    fun atThePlaceItselfThereIsNoBearing() {
        val way = WayTo.of(Xy(114.3, 30.6), Xy(114.3, 30.6), 4.0)
        assertEquals(0.0, way.metres)
        assertNull(way.bearing)
        assertNull(way.wind)
        assertNull(way.turn(90.0))
        assertEquals(WayTo.Stage.HERE, way.stage)
    }

    /** A bad position never says one is there, however near the place seems. */
    @Test
    fun beingThereIsSaidOnlyByAPositionGoodEnough() {
        fun stage(metres: Double, accuracy: Double?) = WayTo(metres, 10.0, accuracy).stage
        assertEquals(WayTo.Stage.HERE, stage(4.9, 2.0))
        assertEquals(WayTo.Stage.AWAY, stage(5.1, 2.0))
        assertEquals(WayTo.Stage.HERE, stage(12.0, 12.0))
        assertEquals(WayTo.Stage.AWAY, stage(12.1, 12.0))
        assertEquals(WayTo.Stage.NEAR, stage(1.0, 80.0))
        assertEquals(WayTo.Stage.NEAR, stage(80.0, 80.0))
        assertEquals(WayTo.Stage.AWAY, stage(81.0, 80.0))
        assertEquals(WayTo.Stage.HERE, stage(3.0, null))
        assertEquals(WayTo.Stage.AWAY, stage(16.0, null))
        assertNull(WayTo.of(Xy(0.0, 0.0), Xy(1.0, 1.0), Double.NaN).accuracy)
        assertNull(WayTo.of(Xy(0.0, 0.0), Xy(1.0, 1.0), 0.0).accuracy, "no accuracy is not a perfect one")
    }

    @Test
    fun windsAndTurnsGoRoundTheCompass() {
        val winds = listOf(0.0 to 0, 22.4 to 0, 22.6 to 1, 90.0 to 2, 180.0 to 4, 225.0 to 5, 337.4 to 7, 337.6 to 0, 359.99 to 0)
        for ((bearing, wind) in winds) assertEquals(wind, WayTo(100.0, bearing, 5.0).wind, "$bearing")
        assertEquals(20.0, WayTo(100.0, 10.0, 5.0).turn(350.0)!!, 1e-9)
        assertEquals(340.0, WayTo(100.0, 350.0, 5.0).turn(10.0)!!, 1e-9)
        assertEquals(0.0, WayTo(100.0, 90.0, 5.0).turn(450.0)!!, 1e-9)
        assertEquals(100.0, WayTo(100.0, 90.0, 5.0).turn(-10.0)!!, 1e-9)
    }
}
