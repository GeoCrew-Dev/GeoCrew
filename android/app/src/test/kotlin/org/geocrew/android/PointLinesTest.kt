package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.storage.Workspace

class PointLinesTest {
    @Test
    fun tooFewPointsAreSaidSoNotTakenForAFailure() {
        assertEquals(R.string.point_lines_nothing, pointLinesProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.buffer_unsaved, pointLinesProblem("unsaved"))
        assertEquals(R.string.point_lines_failed, pointLinesProblem(Workspace.NOT_POINTS))
        assertEquals(R.string.point_lines_failed, pointLinesProblem(null))
    }
}
