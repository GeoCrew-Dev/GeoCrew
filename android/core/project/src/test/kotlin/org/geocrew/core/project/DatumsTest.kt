package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DatumsTest {
    @Test
    fun aConversionIsAnEstimateWhenOnlyOneSideIsOnBeijingOrXian() {
        // The names as PROJ gives them for EPSG:2383, 4214, 4555 and 4490.
        val xianZone = "Xian 1980 / 3-degree Gauss-Kruger CM 114E"
        val beijing = "Beijing 1954"
        val newBeijing = "New Beijing / 3-degree Gauss-Kruger CM 114E"
        val cgcs = "China Geodetic Coordinate System 2000"
        assertEquals("Xian 1980", Datums.rough(xianZone))
        assertEquals("New Beijing", Datums.rough(newBeijing), "not read as Beijing 1954")
        assertNull(Datums.rough(cgcs))
        assertNull(Datums.rough(null))
        assertNull(Datums.rough("WGS 84 / UTM zone 50N (Beijing 1954 nearby)"), "only a name that starts with the datum")
        // From them as much as to them (the last review: from gave no word).
        assertTrue(Datums.estimate(xianZone, cgcs))
        assertTrue(Datums.estimate(cgcs, beijing))
        assertTrue(Datums.estimate(beijing, xianZone))
        assertTrue(Datums.estimate(beijing, newBeijing), "Beijing 1954 and New Beijing are two datums")
        assertFalse(Datums.estimate("Xian 1980", xianZone), "one datum: exact")
        assertFalse(Datums.estimate(cgcs, "WGS 84"))
        assertTrue(Datums.estimate(null, " xian 1980"), "spelling and spaces aside; an unknown source still warns for a rough target")
    }
}
