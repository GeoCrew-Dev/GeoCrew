package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.storage.Workspace

class OntoLineTest {
    @Test
    fun aLayerWithNoLineIsSaidSoNotTakenForAFailure() {
        assertEquals(R.string.onto_line_no_line, ontoLineProblem(Workspace.NO_AREA))
        assertEquals(R.string.onto_line_no_point, ontoLineProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.crossings_unsaved, ontoLineProblem("unsaved"))
        assertEquals(R.string.onto_line_failed, ontoLineProblem(null))
    }
}
