package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals

class RasterOrderTest {
    @Test
    fun theMapsRasterLayersAreRedrawnOnlyWhenTheirOrderChanged() {
        // The style lists layers bottom up; the project lists rasters top first.
        assertEquals(false, outOfOrder(listOf("c", "b", "a"), listOf("a", "b", "c")))
        assertEquals(true, outOfOrder(listOf("c", "b", "a"), listOf("c", "a", "b")), "moved")
        assertEquals(false, outOfOrder(listOf("b", "a"), listOf("new", "a", "b")), "a new one is added on top, the rest as they were")
        assertEquals(false, outOfOrder(listOf("gone", "b", "a"), listOf("a", "b")), "a removed one is taken away, the rest as they were")
        assertEquals(false, outOfOrder(emptyList(), listOf("a")))
    }
}
