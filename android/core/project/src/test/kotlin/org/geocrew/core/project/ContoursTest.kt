package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ContoursTest {
    @Test
    fun levelsAreTheMultiplesAboveTheLowestUpToTheHighest() {
        // Counted by hand: 100, 200, 300, 400 lie in 0..450 (0 itself is the lowest, not above it).
        assertEquals(4, Contours.levels(0.0, 450.0, 100.0))
        // Across 0: -200, -100, 0, 100 lie above -250 and at or below 130.
        assertEquals(4, Contours.levels(-250.0, 130.0, 100.0))
        // A tiny interval on a tiny range: 3.2e-7 to 9.9e-7 every 1e-7 holds 4e-7 .. 9e-7, six levels.
        assertEquals(6, Contours.levels(3.2e-7, 9.9e-7, 1e-7))
        // Flat ground on a level, and the highest below the lowest.
        assertEquals(0, Contours.levels(300.0, 300.0, 100.0))
        assertEquals(0, Contours.levels(10.0, 5.0, 1.0))
        assertFailsWith<IllegalArgumentException> { Contours.levels(0.0, 1.0, 0.0) }
        assertFailsWith<IllegalArgumentException> { Contours.levels(0.0, Double.NaN, 1.0) }
        assertEquals(Long.MAX_VALUE, Contours.levels(-1e300, 1e300, 1e-300), "too many to count saturates")
    }

    @Test
    fun verticesAreTwiceTheSidesALevel() {
        // A 5 by 5 pixel DEM with 4 levels: 4 × 2 × 10 = 80.
        assertEquals(80, Contours.vertices(5, 5, 4))
        // 1500 by 500 pixels, 600 levels: 600 × 2 × 2000 = 2 400 000, over the limit.
        assertEquals(2_400_000, Contours.vertices(1500, 500, 600))
        assertEquals(true, Contours.vertices(1500, 500, 600) > Contours.MAX_VERTICES)
        assertEquals(Long.MAX_VALUE, Contours.vertices(100_000, 100_000, Long.MAX_VALUE / 2))
        assertEquals(0, Contours.vertices(5, 5, 0))
    }

    @Test
    fun aBandsScaleAndOffsetAreUsedBothWays() {
        // Heights kept in decimetres above 100 m: stored 0..4500 are 100 m .. 550 m.
        assertEquals(100.0 to 550.0, Contours.heights(0.0, 4500.0, 0.1, 100.0))
        // A scale below 0 turns them round: stored 10..20 at -2 + 5 are -35 .. -15.
        assertEquals(-35.0 to -15.0, Contours.heights(10.0, 20.0, -2.0, 5.0))
        // Every 50 m: stored levels every 500 from -1000 (height 0); stored 1000 is 200 m, a multiple of 50.
        assertEquals(500.0 to -1000.0, Contours.stored(50.0, 0.1, 100.0))
        assertEquals(200.0, Contours.height(1000.0, 0.1, 100.0, 50.0))
        // The sum in doubles is 223.40000000000003; the height is the multiple of 0.1 it stands for.
        assertEquals(223.4, Contours.height(1234.0, 0.1, 100.0, 0.1))
        assertEquals(-25.0, Contours.height(15.0, -2.0, 5.0, 5.0))
        assertFailsWith<IllegalArgumentException> { Contours.stored(50.0, 0.0, 1.0) }
    }
}
