package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.storage.RasterActions
import org.geocrew.storage.contourLevels

class ContoursTest {
    @Test
    fun anIntervalIsMoreThanNothing() {
        assertEquals(10.0, contourInterval("10"))
        assertEquals(2.5, contourInterval("２．５"), "typed on a Chinese keyboard")
        assertNull(contourInterval("0"))
        assertNull(contourInterval("-20"))
        assertNull(contourInterval("米"))
    }

    @Test
    fun theLevelsAreTheMultiplesBetweenTheLowestAndHighest() {
        assertEquals(4L, contourLevels(0.0, 450.0, 100.0), "100, 200, 300, 400")
        assertEquals(0L, contourLevels(410.0, 450.0, 100.0))
        assertEquals(2L, contourLevels(-150.0, 20.0, 100.0), "-100 and 0")
        assertEquals(900L, contourLevels(0.0, 450.0, 0.5))
    }

    @Test
    fun eachFailureSaysWhatToDo() {
        assertEquals(R.string.contour_too_many, contourProblem(RasterActions.TOO_MANY_CONTOURS))
        assertEquals(R.string.contour_none, contourProblem(RasterActions.NO_CONTOURS))
        assertEquals(R.string.contour_not_heights, contourProblem(RasterActions.NOT_HEIGHTS))
        assertEquals(R.string.contour_failed, contourProblem("error"))
        assertEquals(R.string.contour_failed, contourProblem(null))
    }
}
