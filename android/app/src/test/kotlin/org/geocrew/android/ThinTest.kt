package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.storage.Workspace

class ThinTest {
    @Test
    fun thePointsKeptLieMoreThan0AndUpTo10KilometresApart() {
        assertEquals(5.0, thinMetres("5"))
        assertEquals(0.5, thinMetres("0.5"))
        assertEquals(10_000.0, thinMetres("10000"))
        assertNull(thinMetres("0"))
        assertNull(thinMetres("-1"))
        assertNull(thinMetres("10001"))
        assertNull(thinMetres("五米"))
    }

    @Test
    fun aLayerWithNoPointIsSaidSoNotTakenForAFailure() {
        assertEquals(R.string.thin_nothing, thinProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.clip_unsaved, thinProblem("unsaved"))
        assertEquals(R.string.join_fields_no_field, thinProblem(Workspace.NO_FIELD))
        assertEquals(R.string.thin_failed, thinProblem(Workspace.NOT_POINTS))
        assertEquals(R.string.thin_failed, thinProblem(null))
    }
}
