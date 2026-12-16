package org.geocrew.core.project

import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ClimbsTest {
    @Test
    fun aLineUpAndBackDownClimbsAndFallsAndTakesToblersTime() {
        // 0 → 100 m along rising 30 m, then 100 → 300 m falling 50 m. Speeds worked out by hand from Tobler's
        // 6 e^(-3.5 |s + 0.05|): up 30% 6 e^-1.225 km/h, down 25% 6 e^-0.70, and the other way round coming back.
        val c = assertNotNull(Climbs.of(listOf(listOf(0.0 to 500.0, 100.0 to 530.0, 300.0 to 480.0))))
        assertEquals(30.0, c.up, 1e-12)
        assertEquals(50.0, c.down, 1e-12)
        assertEquals(480.0, c.lowest)
        assertEquals(530.0, c.highest)
        assertEquals(300.0, c.length)
        assertEquals(-20.0 / 300 * 100, c.grade!!, 1e-12)
        val there = 0.1 / (6 * exp(-1.225)) * 60 + 0.2 / (6 * exp(-3.5 * 0.2)) * 60
        val back = 0.1 / (6 * exp(-3.5 * 0.25)) * 60 + 0.2 / (6 * exp(-3.5 * 0.3)) * 60
        assertEquals(there, c.there, 1e-9)
        assertEquals(back, c.back, 1e-9)
    }

    @Test
    fun levelGroundUnknownStretchesAndPartsAndNoHeightsAtAll() {
        // Level all along: no climb, and 3 km at Tobler's level speed (6 e^-0.175 km/h) each way.
        val flat = Climbs.of(listOf((0..300).map { it * 10.0 to 1234.5 }))!!
        assertEquals(0.0, flat.up)
        assertEquals(0.0, flat.down)
        assertEquals(3.0 / (6 * exp(-0.175)) * 60, flat.there, 1e-9)
        assertEquals(0.0, flat.grade!!, 1e-12)
        // A stretch with no height (off the raster) and a height that is not a number count as level between the
        // known ones; the end with no height leaves the grade unknown.
        val gap = Climbs.of(listOf(listOf(0.0 to 100.0, 50.0 to null, 100.0 to Double.NaN, 200.0 to 110.0, 400.0 to null)))!!
        assertEquals(10.0, gap.up, 1e-12)
        assertEquals(0.0, gap.down)
        assertNull(gap.grade)
        assertEquals(100.0, gap.start)
        assertNull(gap.end)
        assertEquals(400.0, gap.length)
        val walked = 0.2 / (6 * exp(-3.5 * 0.1)) * 60 + 0.2 / (6 * exp(-0.175)) * 60
        assertEquals(walked, gap.there, 1e-9)
        // Two parts: each climbs on its own, no jump from the end of one to the start of the other.
        val two = Climbs.of(listOf(listOf(0.0 to 100.0, 10.0 to 101.0), listOf(0.0 to 900.0, 10.0 to 899.0)))!!
        assertEquals(1.0, two.up, 1e-12)
        assertEquals(1.0, two.down, 1e-12)
        assertEquals(20.0, two.length)
        // Tiny steps: millimetres along, micrometres up.
        val tiny = Climbs.of(listOf((0..10).map { it * 0.001 to 7.0 + it * 1e-6 }))!!
        assertEquals(1e-5, tiny.up, 1e-15)
        // No height anywhere: none.
        assertNull(Climbs.of(listOf(listOf(0.0 to null, 10.0 to null))))
        assertNull(Climbs.of(emptyList()))
    }

    // Tobler: 6 e^(−3.5 |rise + 0.05|) km/h. Worked out by hand: 6 on a 5 % fall, 6 e^−0.175 = 5.0367 on the flat,
    // 6 e^−3.675 = 0.1521 up a 45° slope; the same either side of the 5 % fall.
    @Test
    fun toblersSpeedPeaksOnASlightFallAndIsTheSameEitherSideOfIt() {
        assertEquals(6.0, Climbs.tobler(-0.05), 1e-12)
        assertEquals(5.036742, Climbs.tobler(0.0), 1e-6)
        assertEquals(5.036742, Climbs.tobler(1e-12), 1e-6)
        assertEquals(0.152096, Climbs.tobler(1.0), 1e-6)
        assertEquals(Climbs.tobler(0.1), Climbs.tobler(-0.2), 1e-12)
        assertEquals(0.0, Climbs.tobler(Double.POSITIVE_INFINITY))
    }
}
