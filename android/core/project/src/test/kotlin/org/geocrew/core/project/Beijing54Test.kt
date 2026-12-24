package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Xy

// The boxes are those of EPSG:15918 to 15921, 15935 and 15936 in PROJ 9.9's database.
class Beijing54Test {
    @Test
    fun whereItsPlacesAre() {
        assertEquals(Beijing54.ORDOS, Beijing54.of(Xy(108.5, 37.5)))
        assertEquals(Beijing54.TARIM, Beijing54.of(Xy(82.0, 39.0)))
        assertEquals(Beijing54.PEARL_RIVER, Beijing54.of(Xy(114.0, 21.0)))
        assertEquals(Beijing54.BEIBU_GULF, Beijing54.of(Xy(108.5, 20.0)))
        assertEquals(Beijing54.YELLOW_SEA, Beijing54.of(Xy(122.0, 35.0)))
        assertNull(Beijing54.of(Xy(116.39, 39.91)), "北京")
        assertNull(Beijing54.of(Xy(75.98, 39.47)), "喀什, west of the Tarim's box")
    }

    @Test
    fun whatLiesAcrossAnEdgeIsTorn() {
        assertNull(Beijing54.lie(emptyList()))
        val inside = Beijing54.lie(listOf(Xy(108.0, 36.0), Xy(109.0, 37.0)))!!
        assertTrue(!inside.torn && inside.metres == 1)
        val across = Beijing54.lie(listOf(Xy(109.9, 36.0), Xy(110.1, 36.0)))!!
        assertTrue(across.torn && across.metres == null && across.places == setOf(Beijing54.ORDOS))
        val outside = Beijing54.lie(listOf(Xy(116.0, 40.0)))!!
        assertTrue(!outside.torn && outside.metres == null)
        assertTrue((inside + outside).torn)
        assertEquals(15, (Beijing54.lie(listOf(Xy(108.5, 20.0)))!! + Beijing54.lie(listOf(Xy(114.0, 21.0)))!!).metres)
    }

    @Test
    fun itGoesByWayOfWgs84AndTheOthersStay() {
        for (name in listOf("Beijing 1954", "GCS_Beijing_1954", "Beijing_1954_3_Degree_GK_CM_117E")) assertTrue(Beijing54.on(name), name)
        for (name in listOf("New Beijing", "Xian 1980", "WGS 84", null)) assertFalse(Beijing54.on(name), name)
        val cgcs = "China Geodetic Coordinate System 2000"
        val zone = "Beijing 1954 / 3-degree Gauss-Kruger CM 108E"
        assertTrue(Datums.byWgs84(zone, cgcs) && Datums.byWgs84("CGCS2000 / 3-degree Gauss-Kruger CM 108E", "Beijing 1954"))
        // On the map Xian 1980 is where CGCS2000 is: from Beijing 1954 to it, as to CGCS2000.
        assertTrue(Datums.byWgs84(zone, "Xian 1980") && Datums.byWgs84("New Beijing", "Beijing 1954"))
        assertFalse(Datums.byWgs84(zone, "Beijing 1954") || Datums.byWgs84("Beijing 1954", "WGS 84"))
        assertFalse(Datums.byWgs84("Xian 1980", cgcs) || Datums.byWgs84("Xian 1980", "New Beijing"))
    }
}
