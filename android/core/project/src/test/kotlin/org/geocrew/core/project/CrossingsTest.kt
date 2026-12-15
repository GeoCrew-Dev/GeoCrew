package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Xy

class CrossingsTest {
    @Test
    fun linesOffTheGridCrossWhereWorkedOutByHandAndASharedCornerIsGivenOnce() {
        // y = 0.3x + 1.7 from x = −2.1 to 9.4, and x = 4.37 straight up: by hand they cross at (4.37, 3.011).
        val a = listOf(Xy(-2.1, 0.3 * -2.1 + 1.7), Xy(9.4, 0.3 * 9.4 + 1.7))
        val b = listOf(Xy(4.37, -5.0), Xy(4.37, 12.0))
        val got = Crossings.of(a, b)
        assertEquals(1, got.size)
        assertEquals(4.37, got[0].x, 1e-12)
        assertEquals(3.011, got[0].y, 1e-12)
        // b goes through a corner of c: found on both segments meeting there, given once.
        val c = listOf(Xy(0.0, 0.0), Xy(4.37, 2.0), Xy(9.0, 0.0))
        assertEquals(listOf(Xy(4.37, 2.0)), Crossings.of(c, b))
        // Lines far apart and lines that only come close: nothing.
        assertTrue(Crossings.of(a, listOf(Xy(100.0, 100.0), Xy(101.0, 105.0))).isEmpty())
        assertTrue(Crossings.of(listOf(Xy(0.0, 0.0), Xy(10.0, 0.0)), listOf(Xy(0.0, 1e-6), Xy(10.0, 1e-6))).isEmpty())
    }

    @Test
    fun aStretchTheLinesShareGivesItsTwoEndsAndAZigzagCrossesSeveralTimesInOrder() {
        val a = listOf(Xy(0.0, 0.0), Xy(10.0, 0.0))
        // Along a from x = 3 to 7.5, then off.
        val b = listOf(Xy(3.0, 0.0), Xy(7.5, 0.0), Xy(8.0, 4.0))
        assertEquals(listOf(Xy(3.0, 0.0), Xy(7.5, 0.0)), Crossings.of(a, b))
        // A zigzag over a: by hand y from −1 to 1 crosses 0 halfway along each tooth, at x = 0.5, 1.5, 2.5.
        val zigzag = listOf(Xy(0.0, -1.0), Xy(1.0, 1.0), Xy(2.0, -1.0), Xy(3.0, 1.0))
        assertEquals(listOf(Xy(0.5, 0.0), Xy(1.5, 0.0), Xy(2.5, 0.0)), Crossings.of(a, zigzag))
    }
}
