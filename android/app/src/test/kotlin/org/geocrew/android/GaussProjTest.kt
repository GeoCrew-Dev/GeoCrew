package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals

class GaussProjTest {
    @Test
    fun aMeridianOfItsOwnIsWrittenAsProjWritesTheZones() {
        // The form of the CGCS2000 3-degree zones, such as EPSG:4549 (central meridian 120°E).
        assertEquals(
            "+proj=tmerc +lat_0=0 +lon_0=120 +k=1 +x_0=500000 +y_0=0 +ellps=GRS80 +units=m +no_defs",
            gaussProj(120.0),
        )
        assertEquals(
            "+proj=tmerc +lat_0=0 +lon_0=114.5 +k=0.9996 +x_0=38500000 +y_0=-100 +ellps=GRS80 +units=m +no_defs",
            gaussProj(114.5, 38_500_000.0, -100.0, 0.9996),
        )
    }
}
