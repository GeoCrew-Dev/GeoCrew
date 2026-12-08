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
}
