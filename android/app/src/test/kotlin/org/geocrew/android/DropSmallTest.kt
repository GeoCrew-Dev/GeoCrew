package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.storage.Workspace

class DropSmallTest {
    @Test
    fun noAreaThatSmallAndAnEmptyLayerAreSaidSoNotTakenForAFailure() {
        assertEquals(R.string.drop_small_none, dropSmallProblems[Workspace.NO_SMALL_AREAS])
        assertEquals(R.string.fill_holes_empty, dropSmallProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertNull(dropSmallProblems["unsaved"], "said as for any new layer")
    }
}
