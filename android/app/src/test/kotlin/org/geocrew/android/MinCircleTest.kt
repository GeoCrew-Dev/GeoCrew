package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.storage.Workspace

class MinCircleTest {
    @Test
    fun linesAndAreasWithNoLengthAreSaidSoNotTakenForAFailure() {
        assertEquals(R.string.min_circle_none, minCircleProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertNull(minCircleProblems["unsaved"], "said as for any new layer")
    }

    @Test
    fun aLayerOfNoLongLinesIsSaidSoForLineEnds() {
        assertEquals(R.string.endpoints_none, endpointsProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertNull(endpointsProblems["unsaved"], "said as for any new layer")
    }

    @Test
    fun straightLinesAloneAreSaidSoForTurnedRectangles() {
        assertEquals(R.string.oriented_box_none, orientedBoxProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertNull(orientedBoxProblems["unsaved"], "said as for any new layer")
    }
}
