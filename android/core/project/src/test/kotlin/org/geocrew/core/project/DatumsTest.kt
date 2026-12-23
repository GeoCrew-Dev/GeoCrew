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

    /** A CRS's text as GDAL gives it back, as people write it, and those whose way does not lead to WGS 84. */
    @Test
    fun aCrsWithItsOwnShiftsGoesByWayOfWgs84() {
        val seven = SevenParameters(1.0, 2.0, 3.0, 0.1, 0.2, 0.3, 4.0)
        val geographic = seven.wkt(SevenParameters.Datum.XIAN_1980)
        val grid = seven.wkt(SevenParameters.Datum.BEIJING_1954, 117.0)
        fun bound(hub: String) = """BOUNDCRS[SOURCECRS[GEOGCRS["WGS 84 by hand",DATUM["x",ELLIPSOID["y",6378245,298.3]]]],TARGETCRS[$hub,DATUM["d",ELLIPSOID["e",6378137,298.257]]]],ABRIDGEDTRANSFORMATION["t"]]"""
        for (own in listOf(geographic, grid, "+proj=longlat +ellps=krass +towgs84=1,2,3 +no_defs", bound("GEOGCRS[\"WGS 84\""), bound("GEODCRS[\"WGS84\""))) {
            assertTrue(OwnShifts.has(own), own)
            assertTrue(OwnShifts.byWgs84(own, "EPSG:4490") && OwnShifts.byWgs84("EPSG:4547", own), own)
            assertFalse(OwnShifts.byWgs84(own, grid), own)
        }
        for (none in listOf("EPSG:4490", "EPSG:4610", "+proj=longlat +ellps=krass", bound("GEOGCRS[\"China Geodetic Coordinate System 2000\""), """GEOGCS["TOWGS84",DATUM["x",SPHEROID["y",6378245,298.3]]]""")) {
            assertFalse(OwnShifts.has(none), none)
        }
        assertFalse(OwnShifts.byWgs84("EPSG:4490", "EPSG:4547"))
    }

    @Test
    fun aDatumWithShiftsToWgs84OnlyGoesByWayOfIt() {
        val cgcs = "China Geodetic Coordinate System 2000"
        val zone = "CGCS2000 / 3-degree Gauss-Kruger CM 114E"
        for (other in listOf("Hong Kong 1980 Grid System", "Macao 1920 / Macao Grid", "VN-2000", "NAD27 / UTM zone 13N", "unnamed")) {
            for (china in listOf(cgcs, zone, GaussCrs.wkt(114.0).substringAfter('"').substringBefore('"'))) {
                assertTrue(Datums.byWgs84(other, china) && Datums.byWgs84(china, other), "$other, $china")
            }
            assertFalse(Datums.byWgs84(other, "WGS 84"), "$other: PROJ has its shifts")
            assertTrue(Datums.byWgs84(other, "Tokyo"), "$other: PROJ has nothing between the two")
            assertFalse(Datums.byWgs84(other, other.substringBefore(" /")), "$other: one datum")
        }
        assertFalse(Datums.byWgs84("Hong Kong 1980", "Hong Kong 1980 Grid System"))
        assertTrue(Datums.byWgs84("Beijing 1954", "Hong Kong 1980"), "Hong Kong's 300 m are known, whatever Beijing 1954's are")
        assertFalse(Datums.byWgs84("Beijing 1954", "Xian 1980 / Gauss-Kruger CM 117E") || Datums.byWgs84("Xian 1980", "WGS 84"))
        for (as_ in listOf("WGS 84 / UTM zone 50N", "Xian 1980 / Gauss-Kruger CM 117E", "Beijing 1954", zone, null)) {
            assertFalse(Datums.byWgs84(as_, cgcs) || Datums.byWgs84(cgcs, as_), "$as_ stays as it was")
        }
    }

    /** The names in the .prj files ArcGIS writes: each is the datum it says, with spaces or without. */
    @Test
    fun arcGisNamesAreKnownToo() {
        assertEquals("Beijing 1954", Datums.rough("GCS_Beijing_1954"))
        assertEquals("Xian 1980", Datums.rough("Xian_1980_3_Degree_GK_CM_117E"))
        assertEquals("New Beijing", Datums.rough("GCS_New_Beijing"))
        assertTrue(Datums.estimate("GCS_Xian_1980", "CGCS2000_3_Degree_GK_CM_117E"))
        for (as_ in listOf("Beijing_1954_3_Degree_GK_CM_117E", "GCS_Xian_1980", "CGCS2000_3_Degree_GK_CM_117E")) {
            assertFalse(Datums.byWgs84(as_, "GCS_China_Geodetic_Coordinate_System_2000"), as_)
        }
        for (as_ in listOf("unknown", "WGS 84 / UTM zone 50N", "CGCS2000_3_Degree_GK_CM_117E", null)) assertTrue(Datums.asWgs84(as_), "$as_")
        for (not in listOf("Hong Kong 1980", "Beijing 1954", "7-parameter Xian 1980 (dx=1, dy=2, dz=3)")) assertFalse(Datums.asWgs84(not), not)
        assertTrue(Datums.byWgs84("Hong_Kong_1980_Grid", "GCS_China_Geodetic_Coordinate_System_2000"))
    }
}
