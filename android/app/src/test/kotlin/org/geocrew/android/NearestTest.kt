package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.storage.Workspace

class NearestTest {
    @Test
    fun eachLayerWithNothingToMeasureIsSaidSo() {
        assertEquals(R.string.nearest_no_points, nearestProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.nearest_nothing_to, nearestProblem(Workspace.NO_AREA))
        assertEquals(R.string.nearest_none_within, nearestProblem(Workspace.NONE_WITHIN))
        assertEquals(R.string.nearest_bad_within, nearestProblem(Workspace.OUT_OF_RANGE))
        assertEquals(null, nearestWithin(" "), "empty keeps every point")
        assertEquals(50.0, nearestWithin("50"))
        assertEquals(true, nearestWithin("0")?.isNaN())
        assertEquals(true, nearestWithin("100001")?.isNaN())
        assertEquals(true, nearestWithin("abc")?.isNaN())
        assertEquals(R.string.clip_unsaved, nearestProblem("unsaved"))
        assertEquals(R.string.nearest_failed, nearestProblem(Workspace.NOT_POINTS))
    }
}
