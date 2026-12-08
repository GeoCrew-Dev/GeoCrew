package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.storage.Workspace

class CountPointsTest {
    @Test
    fun anAreaLayerWithNoAreaIsSaidSoNotTakenForAFailure() {
        assertEquals(R.string.count_points_no_area, countPointsProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.clip_unsaved, countPointsProblem("unsaved"))
        assertEquals(R.string.count_points_failed, countPointsProblem(Workspace.NOT_POINTS))
        assertEquals(R.string.count_points_failed, countPointsProblem(Workspace.NOT_AREAS))
    }
}
