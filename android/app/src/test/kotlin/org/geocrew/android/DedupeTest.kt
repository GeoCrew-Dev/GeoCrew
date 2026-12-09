package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.storage.Workspace

class DedupeTest {
    @Test
    fun noRepeatAndAnEmptyLayerAreSaidSoNotTakenForAFailure() {
        assertEquals(R.string.dedupe_none, dedupeProblems[Workspace.NO_DUPLICATES])
        assertEquals(R.string.dedupe_empty, dedupeProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertNull(dedupeProblems["unsaved"], "said as for any new layer")
    }
}
