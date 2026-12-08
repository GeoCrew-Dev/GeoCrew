package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RoughDatumTest {
    @Test
    fun datumsWithoutAnExactTransformationAreNamed() {
        assertTrue(roughDatum("Xian 1980"))
        assertTrue(roughDatum("Xian 1980 / 3-degree Gauss-Kruger CM 105E"))
        assertTrue(roughDatum("Beijing 1954 / Gauss-Kruger zone 18"))
        assertTrue(roughDatum("New Beijing / Gauss-Kruger CM 111E"))
        assertFalse(roughDatum("China Geodetic Coordinate System 2000"))
        assertFalse(roughDatum("CGCS2000 / 3-degree Gauss-Kruger CM 105E"))
        assertFalse(roughDatum("WGS 84 / UTM zone 48N"))
    }
}
