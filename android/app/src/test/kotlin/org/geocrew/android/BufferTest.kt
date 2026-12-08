package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BufferTest {
    @Test
    fun aBufferIsMoreThanNothingAndAtMostAHundredKilometres() {
        assertEquals(100.0, bufferMetres("100"))
        assertEquals(2.5, bufferMetres("２．５"), "typed on a Chinese keyboard")
        assertEquals(100_000.0, bufferMetres("100000"))
        assertNull(bufferMetres("0"))
        assertNull(bufferMetres("-5"))
        assertNull(bufferMetres("100001"))
        assertNull(bufferMetres("米"))
        assertEquals("2.5", metresText(2.5))
        assertEquals("100", metresText(100.0))
    }
}
