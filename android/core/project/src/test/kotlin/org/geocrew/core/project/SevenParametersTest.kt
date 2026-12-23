package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.SevenParameters.Datum

class SevenParametersTest {
    private val seven = SevenParameters(-12.5, 108.0, 0.00001, 0.35, -1.2, 2.0, -4.5)

    @Test
    fun theDatumAndItsParametersAreInTheDefinition() {
        val degrees = seven.wkt(Datum.XIAN_1980)
        assertTrue(degrees.startsWith("""GEOGCS["7-parameter Xian 1980 (dx=-12.5, dy=108, dz=0.00001)","""), degrees)
        assertTrue("""SPHEROID["IAG 1975",6378140,298.257],TOWGS84[-12.5,108,0.00001,0.35,-1.2,2,-4.5]]""" in degrees, "in plain figures: $degrees")
        val gauss = seven.wkt(Datum.BEIJING_1954, 117.0)
        assertTrue(gauss.startsWith("""PROJCS["7-parameter Beijing 1954 / Gauss-Kruger CM 117E (dx=-12.5, dy=108, dz=0.00001)",GEOGCS["7-parameter Beijing 1954","""), gauss)
        assertTrue("6378245,298.3" in gauss && """PARAMETER["central_meridian",117]""" in gauss && """PARAMETER["false_easting",500000]""" in gauss, gauss)
        assertTrue("dz=0.00001, x0=39500000)" in seven.wkt(Datum.BEIJING_1954, 117.0, 39_500_000.0))
        for (text in listOf(degrees, gauss)) assertEquals(text.count { it == '[' }, text.count { it == ']' })
        assertNull(Datums.rough("7-parameter Xian 1980 / Gauss-Kruger CM 117E"), "these do not convert by estimate")
    }

    @Test
    fun slipsAreTold() {
        assertTrue(seven.plausible)
        assertTrue(SevenParameters(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0).plausible)
        assertFalse(seven.copy(dx = -2_148_744.0).plausible, "a coordinate, not a shift")
        assertFalse(seven.copy(rz = 180.0).plausible)
        assertFalse(seven.copy(ds = 999_995.5).plausible)
        assertFalse(seven.copy(dy = Double.NaN).plausible)
    }
}
