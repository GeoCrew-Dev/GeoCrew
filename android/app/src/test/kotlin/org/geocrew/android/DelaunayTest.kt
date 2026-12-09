package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.storage.Workspace

class DelaunayTest {
    @Test
    fun pointsThatMakeNoTriangleAndTooManyPointsAreSaidSoNotTakenForAFailure() {
        assertEquals(R.string.delaunay_no_area, delaunayProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertEquals(R.string.voronoi_too_many, delaunayProblems[Workspace.TOO_MANY_POINTS])
        assertNull(delaunayProblems["unsaved"], "said as for any new layer")
    }
}
