package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals

class LayerCopyTest {
    @Test
    fun aCopyIsNamedAfterItsLayerWithTheFirstFreeNumber() {
        assertEquals("野外点 副本", freeCopyName("野外点 副本", listOf("野外点")))
        assertEquals("野外点 副本 2", freeCopyName("野外点 副本", listOf("野外点", "野外点 副本")))
        assertEquals("Points copy 3", freeCopyName("Points copy", listOf("Points", "points COPY", "Points copy 2")), "in any case")
    }
}
