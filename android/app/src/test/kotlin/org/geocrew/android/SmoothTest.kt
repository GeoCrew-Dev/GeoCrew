package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.storage.Workspace

class SmoothTest {
    @Test
    fun aLayerOfPointsIsSaidToNeedLinesOrAreas() {
        assertEquals(R.string.simplify_no_layers, smoothProblem(Workspace.ONLY_POINTS))
        assertEquals(R.string.simplify_nothing, smoothProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.buffer_unsaved, smoothProblem("unsaved"))
        assertEquals(R.string.smooth_failed, smoothProblem(null))
    }
}
