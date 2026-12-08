package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.storage.Workspace

class ClipTest {
    @Test
    fun aLayerIsClippedByTheOtherAreaLayers() {
        assertEquals(listOf("工作区", "矿区"), clipAreas(listOf("工作区", "矿区"), "野外点"))
        assertEquals(listOf("矿区"), clipAreas(listOf("工作区", "矿区"), "工作区"), "not by itself")
        assertEquals(emptyList<String>(), clipAreas(listOf("工作区"), "工作区"))
    }

    @Test
    fun eachFailureHasItsOwnWords() {
        assertEquals(R.string.clip_unsaved, clipProblem("unsaved"))
        assertEquals(R.string.clip_no_area, clipProblem(Workspace.NO_AREA))
        assertEquals(R.string.clip_nothing_inside, clipProblem(Workspace.NOTHING_INSIDE))
        assertEquals(R.string.clip_failed, clipProblem("failed"))
        assertEquals(R.string.erase_nothing_outside, clipProblem(Workspace.NOTHING_OUTSIDE, erase = true))
        assertEquals(R.string.clip_no_area, clipProblem(Workspace.NO_AREA, erase = true), "as clipping says")
        assertEquals(R.string.erase_failed, clipProblem("failed", erase = true))
    }
}
