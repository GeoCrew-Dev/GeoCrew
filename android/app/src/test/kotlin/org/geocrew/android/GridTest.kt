package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.storage.Workspace

class GridTest {
    @Test
    fun aSquareIsFromOneMetreTo100Kilometres() {
        assertEquals(1.0, gridMetres("1"))
        assertEquals(250.5, gridMetres("250.5"))
        assertEquals(100_000.0, gridMetres("100000"))
        assertNull(gridMetres("0.5"))
        assertNull(gridMetres("100001"))
        assertNull(gridMetres("百"))
    }

    @Test
    fun tooManySquaresIsSaidSoNotTakenForAFailure() {
        assertEquals(R.string.grid_too_many, gridProblem(Workspace.TOO_MANY_CELLS))
        assertEquals(R.string.buffer_nothing, gridProblem(Workspace.NOTHING_TO_BUFFER))
        assertEquals(R.string.buffer_unsaved, gridProblem("unsaved"))
        assertEquals(R.string.grid_failed, gridProblem(null))
    }
}
