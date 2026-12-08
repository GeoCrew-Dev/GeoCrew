package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.storage.Workspace

class NearestTest {
    @Test
    fun eachLayerWithNothingToMeasureIsSaidSo() {
        assertEquals(R.string.nearest_no_points, nearestProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.nearest_nothing_to, nearestProblem(Workspace.NO_AREA))
        assertEquals(R.string.clip_unsaved, nearestProblem("unsaved"))
        assertEquals(R.string.nearest_failed, nearestProblem(Workspace.NOT_POINTS))
    }
}
