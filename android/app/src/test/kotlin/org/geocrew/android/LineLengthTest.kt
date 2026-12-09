package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.storage.Workspace

class LineLengthTest {
    @Test
    fun anAreaLayerWithNoAreaIsSaidSoNotTakenForAFailure() {
        assertEquals(R.string.count_points_no_area, lineLengthProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.clip_unsaved, lineLengthProblem("unsaved"))
        assertEquals(R.string.line_length_failed, lineLengthProblem(Workspace.NOT_LINES))
        assertEquals(R.string.line_length_failed, lineLengthProblem(Workspace.NOT_AREAS))
    }
}
