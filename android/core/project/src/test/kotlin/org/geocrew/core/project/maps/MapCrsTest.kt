package org.geocrew.core.project.maps

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MapCrsTest {
    /** Against PROJ 9 (pyproj's Transformer from EPSG:4490 or 4326): within a millimetre. */
    @Test
    fun positionsAreAsProjHasThem() {
        for ((code, degrees, metres) in listOf(
            Triple("EPSG:4491", 76.3 to 39.1, 13612457.6320 to 4330410.3157),
            Triple("EPSG:4501", 134.2 to 47.9, 23440184.6287 to 5307618.5117),
            Triple("EPSG:4502", 74.2 to 30.0, 422809.7123 to 3320382.8538),
            Triple("EPSG:4547", 112.5 to 28.25, 352789.7645 to 3127059.3257),
            Triple("EPSG:4547", 114.0 to 30.0, 500000.0000 to 3320113.3978),
            Triple("EPSG:4547", 120.0 to 53.0, 902619.8121 to 5891483.1734),
            Triple("EPSG:4513", 75.4 to 38.9, 25534699.3433 to 4307478.5938),
            Triple("EPSG:4533", 135.9 to 48.1, 45567032.6253 to 5329938.6001),
            Triple("EPSG:4554", 134.3 to 48.2, 447964.6200 to 5340903.0159),
            Triple("EPSG:4522", 101.7 to 26.6, 34470118.8202 to 2943345.1686),
            Triple("EPSG:32649", 111.0 to 22.5, 500000.0000 to 2488171.6442),
            Triple("EPSG:32749", 110.4 to -7.8, 433847.4916 to 9137765.3427),
            Triple("EPSG:32760", -179.5 to -20.0, 866294.0087 to 7784688.8956),
            Triple("EPSG:3857", 103.8 to 36.06, 11554963.1443 to 4308880.4233),
        )) {
            val out = DoubleArray(2)
            assertNotNull(MapCrs.of(code), code).of(degrees.first, degrees.second, out)
            assertTrue(abs(out[0] - metres.first) < 1e-3 && abs(out[1] - metres.second) < 1e-3, "$code $degrees: ${out.toList()}, not $metres")
        }
    }

    @Test
    fun aSystemIsKnownHoweverAServiceWritesIt() {
        for (name in listOf("EPSG:4490", "urn:ogc:def:crs:EPSG::4490", "urn:ogc:def:crs:EPSG:6.18.3:4490", "urn:x-ogc:def:crs:EPSG:4490", "http://www.opengis.net/def/crs/EPSG/0/4490", "http://www.opengis.net/gml/srs/epsg.xml#4490", " epsg:4490 ")) {
            assertEquals("EPSG:4490", MapCrs.of(name)?.code, name)
        }
        for (name in listOf("EPSG:3857", "urn:ogc:def:crs:EPSG:6.18:3:3857", "EPSG:900913", "OSGEO:900913", "EPSG:102100")) assertEquals(MapCrs.MERCATOR, MapCrs.of(name), name)
        for (name in listOf("urn:ogc:def:crs:OGC:1.3:CRS84", "CRS:84", "http://www.opengis.net/def/crs/OGC/1.3/CRS84")) assertEquals(false, assertNotNull(MapCrs.of(name), name).northFirst)
        // Xi'an 80 and Beijing 54 are hundreds of metres off; the others this app has no formula for.
        for (name in listOf("EPSG:2383", "EPSG:2435", "EPSG:4610", "EPSG:4214", "EPSG:27700", "EPSG:32600", "EPSG:32661", "", "EPSG:", "EPSG:99999999999", "4490", "AUTO:42001,1,113,30")) assertNull(MapCrs.of(name), name)
    }
}
