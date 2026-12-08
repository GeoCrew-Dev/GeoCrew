package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.storage.Workspace

class ReprojectTest {
    @Test
    fun aCrsTheLayerIsInOrCannotReadAndAnEmptyLayerAreSaidSoNotTakenForAFailure() {
        assertEquals(R.string.reproject_same, reprojectProblems[Workspace.SAME_CRS])
        assertEquals(R.string.reproject_unknown, reprojectProblems[Workspace.UNKNOWN_CRS])
        assertEquals(R.string.reproject_empty, reprojectProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertNull(reprojectProblems["unsaved"], "said as for any new layer")
    }
}
