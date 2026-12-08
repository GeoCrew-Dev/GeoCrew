package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.storage.Workspace

class SummaryTest {
    @Test
    fun anAreaLayerWithNoAreaIsSaidSoNotTakenForAFailure() {
        assertEquals(R.string.count_points_no_area, summaryProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.clip_unsaved, summaryProblem("unsaved"))
        assertEquals(R.string.summary_failed, summaryProblem(Workspace.NOT_POINTS))
        assertEquals(R.string.summary_failed, summaryProblem(Workspace.NOT_AREAS))
    }
}
