package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertTrue

class GaussCrsTest {
    @Test
    fun aMeridianOfItsOwnIsANamedProjectionOnCgcs2000() {
        val wkt = GaussCrs.wkt(114.5)
        assertTrue(wkt.startsWith("""PROJCRS["CGCS2000 / Gauss-Kruger CM 114.5E","""), wkt)
        assertTrue("""ID["EPSG",4490]""" in wkt, "on CGCS2000, as its zones are")
        assertTrue("""PARAMETER["Longitude of natural origin",114.5,""" in wkt, wkt)
        assertTrue("""PARAMETER["Scale factor at natural origin",1,""" in wkt, wkt)
        assertTrue("""PARAMETER["False easting",500000,""" in wkt, wkt)

        // Numbers other than the zones' are in its name, so two such systems are not taken for one.
        val other = GaussCrs.wkt(120.0, 38_500_000.0, -100.0, 0.9996)
        assertTrue(other.startsWith("""PROJCRS["CGCS2000 / Gauss-Kruger CM 120E (k=0.9996, x0=38500000, y0=-100)","""), other)
        assertTrue("""PARAMETER["Scale factor at natural origin",0.9996,""" in other, other)
        assertTrue("""PARAMETER["False northing",-100,""" in other, other)
    }
}
