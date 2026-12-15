package org.geocrew.core.project

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SlopesTest {
    // The 3 by 3 heights, rows from the top (north) down, of a plane rising [east] a metre east and [north] a metre
    // north, with pixels dx by dy metres; the middle replaced by [middle] when given.
    private fun plane(east: Double, north: Double, dx: Double, dy: Double, middle: Double? = null): List<Double?> =
        (0..2).flatMap { r -> (0..2).map { c -> if (r == 1 && c == 1 && middle != null) middle else 500.0 + east * c * dx - north * r * dy } }

    @Test
    fun aPlaneGivesItsOwnSlopeAndFacesTheWayItFalls() {
        // Expected values from the plane itself: the slope is atan of how fast it rises the steepest way, and it faces
        // down that way, at atan2(-east, -north) clockwise from north.
        for ((east, north) in listOf(0.3 to 0.0, 0.0 to -0.3, -0.1 to 0.2, 1.7 to 1.7, 1e-7 to -2e-7)) {
            val (slope, aspect) = assertNotNull(Slopes.horn(plane(east, north, 30.0, 23.0), 30.0, 23.0), "$east, $north")
            assertEquals(atan(hypot(east, north)) * 180 / PI, slope, 1e-9, "$east, $north")
            val expected = (atan2(-east, -north) * 180 / PI + 360) % 360
            assertEquals(expected, assertNotNull(aspect), 1e-6, "$east, $north")
        }
        // Rising to the east, 30%, it faces west: 270°, 16.70°.
        val (s, a) = Slopes.horn(plane(0.3, 0.0, 10.0, 10.0), 10.0, 10.0)!!
        assertEquals(16.699, s, 1e-3)
        assertEquals(270.0, a!!, 1e-9)
    }

    @Test
    fun aSpikeInTheMiddleAFlatPatchAndMissingHeights() {
        // Horn's method does not use the middle pixel: a bad reading there (a spike of 9999) leaves the slope as it was.
        assertEquals(Slopes.horn(plane(0.2, 0.1, 5.0, 5.0), 5.0, 5.0), Slopes.horn(plane(0.2, 0.1, 5.0, 5.0, middle = 9999.0), 5.0, 5.0))
        // Level ground: slope 0 and no way it faces.
        assertEquals(0.0 to null, Slopes.horn(List(9) { 1234.5 }, 30.0, 30.0))
        // One height missing or not a number, or a pixel size that is not above 0: none.
        assertNull(Slopes.horn(plane(0.2, 0.1, 5.0, 5.0).toMutableList().also { it[0] = null }, 5.0, 5.0))
        assertNull(Slopes.horn(plane(0.2, 0.1, 5.0, 5.0).toMutableList().also { it[8] = Double.NaN }, 5.0, 5.0))
        assertNull(Slopes.horn(plane(0.2, 0.1, 5.0, 5.0), 0.0, 5.0))
        assertNull(Slopes.horn(plane(0.2, 0.1, 5.0, 5.0), 5.0, Double.NaN))
        assertNull(Slopes.horn(List(8) { 1.0 }, 5.0, 5.0))
    }
}
