package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SimplifyTest {
    @Test
    fun aToleranceIsMoreThanNothingAndAtMostTenKilometres() {
        assertEquals(5.0, simplifyMetres("5"))
        assertEquals(0.5, simplifyMetres("０．５"), "typed on a Chinese keyboard")
        assertEquals(10_000.0, simplifyMetres("10000"))
        assertNull(simplifyMetres("0"))
        assertNull(simplifyMetres("-1"))
        assertNull(simplifyMetres("10001"))
        assertNull(simplifyMetres("米"))
    }
}
