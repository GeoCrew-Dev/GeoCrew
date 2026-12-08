package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.storage.Workspace

class CrossingsTest {
    @Test
    fun noCrossingIsSaidSoNotTakenForAFailure() {
        assertEquals(R.string.crossings_none, crossingsProblem(Workspace.NO_CROSSING))
        assertEquals(R.string.crossings_too_many, crossingsProblem(Workspace.TOO_MANY_POINTS))
        assertEquals(R.string.crossings_no_line, crossingsProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.crossings_unsaved, crossingsProblem("unsaved"))
        assertEquals(R.string.crossings_failed, crossingsProblem(null))
    }
}
