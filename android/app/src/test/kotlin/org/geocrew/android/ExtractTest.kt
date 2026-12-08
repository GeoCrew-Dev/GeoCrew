package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.storage.Compare
import org.geocrew.storage.Workspace

class ExtractTest {
    @Test
    fun nothingMatchingIsSaidSoNotTakenForAFailure() {
        assertEquals(R.string.extract_no_match, extractProblem(Workspace.NO_MATCH))
        assertEquals(R.string.buffer_unsaved, extractProblem("unsaved"))
        assertEquals(R.string.extract_failed, extractProblem(null))
    }

    @Test
    fun eachComparisonHasAChipOfItsOwn() {
        val labels = Compare.entries.map { compareLabel(it) }
        assertEquals(labels.size, labels.toSet().size)
        assertEquals(R.string.extract_filled, compareLabel(Compare.FILLED))
    }
}
