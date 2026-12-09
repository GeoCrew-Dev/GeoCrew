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
        assertEquals(R.string.erase_nothing_outside, clipProblem(Workspace.NOTHING_OUTSIDE, AreaTool.ERASE))
        assertEquals(R.string.clip_no_area, clipProblem(Workspace.NO_AREA, AreaTool.ERASE), "as clipping says")
        assertEquals(R.string.erase_failed, clipProblem("failed", AreaTool.ERASE))
        assertEquals(R.string.intersect_failed, clipProblem("failed", AreaTool.INTERSECT))
        assertEquals(R.string.clip_nothing_inside, clipProblem(Workspace.NOTHING_INSIDE, AreaTool.INTERSECT))
        assertEquals(R.string.identity_failed, clipProblem("failed", AreaTool.IDENTITY))
        assertEquals(R.string.buffer_nothing, clipProblem(Workspace.NOTHING_TO_BUFFER, AreaTool.IDENTITY), "an empty layer")
        assertEquals(R.string.union_failed, clipProblem("failed", AreaTool.UNION))
        assertEquals(R.string.sym_difference_same, clipProblem(Workspace.NOTHING_OUTSIDE, AreaTool.SYM_DIFFERENCE), "not said as erasing")
        assertEquals(R.string.sym_difference_failed, clipProblem("failed", AreaTool.SYM_DIFFERENCE))
        assertEquals(R.string.clip_no_area, clipProblem(Workspace.NO_AREA, AreaTool.UNION), "the second layer has no area")
        assertEquals(
            listOf(Workspace.CLIP, Workspace.ERASE, Workspace.INTERSECT, Workspace.IDENTITY, Workspace.UNION, Workspace.SYM_DIFFERENCE),
            AreaTool.entries.map { it.action },
        )
    }
}
