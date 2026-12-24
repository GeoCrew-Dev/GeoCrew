package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PositionQualityTest {
    @Test
    fun `a point counts as at the position only while the map was not moved away from it`() {
        val fix = Fix(108.760012345, 34.010012345, 0.014f, 0L)
        assertTrue(fix.at(108.760012345 + 1e-10, 34.010012345))
        // A centimetre and a half north: 1.5e-7° of 110.9 km.
        assertFalse(fix.at(108.760012345, 34.0100125))
    }

    @Test
    fun `only a position good to centimetres is kept finer than a centimetre`() {
        assertTrue(Fix(0.0, 0.0, 0.014f, 0L).fine)
        assertFalse(Fix(0.0, 0.0, 4f, 0L).fine)
        assertFalse(Fix(0.0, 0.0, null, 0L).fine)
    }

    @Test
    fun `a mean's error is said to the millimetre when it is that small`() {
        assertEquals("0.003", fineText(0.0031f))
        assertEquals("0.099", fineText(0.0994f))
        assertEquals("0.12", fineText(0.12f))
        assertEquals("2.3", fineText(2.31f))
    }
}
