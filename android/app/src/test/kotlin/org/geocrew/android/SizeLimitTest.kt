package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals

// A server's file size limit as the team page says it (protocol v1 9.2).
class SizeLimitTest {
    @Test
    fun aLimitIsSaidInItsLargestUnitWholeWhenItIs() {
        assertEquals("1 GB", sizeLimit(1L shl 30))
        assertEquals("1.5 GB", sizeLimit(3L shl 29))
        assertEquals("500 MB", sizeLimit(500L shl 20))
        assertEquals("1 B", sizeLimit(1))
        assertEquals("0 B", sizeLimit(0))
    }
}
