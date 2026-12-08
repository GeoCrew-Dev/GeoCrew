package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.storage.Workspace

class FillHolesTest {
    @Test
    fun nothingTypedFillsEveryHoleAndOnlyAnAreaInRangeIsTaken() {
        assertNull(holeArea(""), "every hole")
        assertNull(holeArea("  "))
        assertEquals(500.0, holeArea("500"))
        assertEquals(0.5, holeArea("0.5"))
        assertTrue(holeArea("0")!!.isNaN(), "more than 0")
        assertTrue(holeArea("-3")!!.isNaN())
        assertTrue(holeArea("200000000")!!.isNaN(), "at most 100 km²")
        assertTrue(holeArea("几百")!!.isNaN())
    }

    @Test
    fun noHoleAndAnEmptyLayerAreSaidSoNotTakenForAFailure() {
        assertEquals(R.string.fill_holes_none, fillHolesProblems[Workspace.NO_HOLES])
        assertEquals(R.string.fill_holes_empty, fillHolesProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertNull(fillHolesProblems["unsaved"], "said as for any new layer")
    }
}
