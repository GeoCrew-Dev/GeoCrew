package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.storage.Workspace

class CutLinesTest {
    @Test
    fun aPointMayLieUpTo100MetresFromTheLine() {
        assertEquals(0.0, cutMetres("0"))
        assertEquals(2.5, cutMetres("2.5"))
        assertEquals(100.0, cutMetres("100"))
        assertNull(cutMetres("-1"))
        assertNull(cutMetres("101"))
        assertNull(cutMetres("一米"))
    }

    @Test
    fun noPointNearALineIsSaidSoNotTakenForAFailure() {
        assertEquals(R.string.cut_none, cutProblem(Workspace.NO_CUT))
        assertEquals(R.string.cut_nothing, cutProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.crossings_unsaved, cutProblem("unsaved"))
        assertEquals(R.string.cut_failed, cutProblem(null))
    }
}
