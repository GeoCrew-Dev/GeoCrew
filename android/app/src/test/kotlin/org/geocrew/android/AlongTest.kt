package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.storage.Workspace

class AlongTest {
    @Test
    fun theDistanceIsFromOneMetreTo100Kilometres() {
        assertEquals(1.0, alongMetres("1"))
        assertEquals(12.5, alongMetres("12.5"))
        assertEquals(100_000.0, alongMetres("100000"))
        assertNull(alongMetres("0.5"))
        assertNull(alongMetres("100001"))
        assertNull(alongMetres("五十"))
    }

    @Test
    fun tooManyPointsIsSaidSoNotTakenForAFailure() {
        assertEquals(R.string.along_too_many, alongProblem(Workspace.TOO_MANY_POINTS))
        assertEquals(R.string.simplify_nothing, alongProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.simplify_no_layers, alongProblem(Workspace.ONLY_POINTS))
        assertEquals(R.string.buffer_unsaved, alongProblem("unsaved"))
        assertEquals(R.string.along_failed, alongProblem(null))
    }
}
