package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CrsNamesTest {
    @Test
    fun `a definition without a name has none to show`() {
        // What GDAL calls the CRS of a MapInfo file, and PROJ one of a +proj string.
        assertNull(crsNamed("unnamed"))
        assertNull(crsNamed("Unnamed"))
        assertNull(crsNamed("unknown"))
        assertNull(crsNamed(null))
        assertEquals("武汉 2000", crsNamed("武汉 2000"))
        assertEquals("unnamed grid of 1978", crsNamed("unnamed grid of 1978"))
    }

    @Test
    fun `a code is told from a definition`() {
        assertTrue(isCrsCode("EPSG:4547"))
        assertTrue(isCrsCode(" ESRI:102028 "))
        assertFalse(isCrsCode("+proj=tmerc +lon_0=114"))
        assertFalse(isCrsCode("""PROJCS["unnamed",GEOGCS["WGS 84"]]"""))
        assertFalse(isCrsCode(""))
    }
}
