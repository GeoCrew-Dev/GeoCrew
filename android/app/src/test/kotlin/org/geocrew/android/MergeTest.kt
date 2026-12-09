package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.storage.Workspace

class MergeTest {
    private val kinds = linkedMapOf(
        "野外点" to "POINT",
        "断层" to "LINESTRING",
        "补充点" to "POINT",
        "导入点" to "MULTIPOINT",
        "地块" to "POLYGON",
        "混合" to "GEOMETRY",
        "影像" to null,
    )

    @Test
    fun aLayerIsMergedOnlyWithTheOthersOfItsKind() {
        assertEquals(listOf("补充点", "导入点"), mergeWith(kinds, "野外点"), "single and multi-part points alike, not itself")
        assertEquals(listOf("野外点", "补充点"), mergeWith(kinds, "导入点"))
        assertEquals(emptyList<String>(), mergeWith(kinds, "断层"), "the only layer of lines")
        assertEquals(emptyList<String>(), mergeWith(kinds, "混合"), "a layer of several kinds")
        assertEquals(emptyList<String>(), mergeWith(kinds, "影像"))
        assertEquals(emptyList<String>(), mergeWith(kinds, null))
    }

    @Test
    fun aFailedMergeSaysWhy() {
        assertEquals(R.string.merge_not_same_kind, mergeProblem(Workspace.NOT_SAME_KIND))
        assertEquals(R.string.merge_nothing, mergeProblem(Workspace.NOTHING_TO_BUFFER))
        assertEquals(R.string.clip_unsaved, mergeProblem("unsaved"))
        assertEquals(R.string.merge_failed, mergeProblem("failed"))
    }
}
