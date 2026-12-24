package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.CrsGuess.Datum
import org.geocrew.core.project.CrsGuess.Kind

// The numbers are places put into each system by pyproj 3.7 (PROJ 9): 西安 108.94, 34.26; 喀什 75.98, 39.47;
// 漠河 122.53, 53.0; 三亚 109.51, 18.25; 北京 116.39, 39.91. The codes were checked against the names it gives them.
class CrsGuessTest {
    @Test
    fun aZonesNumberInFrontSaysTheMeridian() {
        val three = CrsGuess.of(36586577.7, 3792901.7)
        assertEquals(listOf(Kind.ZONED, 36, 3, 108), listOf(three.kind, three.zone, three.width, three.meridian))
        assertEquals(listOf("EPSG:4524", "EPSG:2360", "EPSG:2412"), three.datums.map { three.srs(it) })
        val six = CrsGuess.of(19310329.0, 3794422.0)
        assertEquals(listOf(Kind.ZONED, 19, 6, 111), listOf(six.kind, six.zone, six.width, six.meridian))
        assertEquals(listOf("EPSG:4497", "EPSG:2333", "EPSG:21419"), six.datums.map { six.srs(it) })
        // The first and the last there are.
        assertEquals("EPSG:4513", CrsGuess.of(25586577.0, 4371000.0).srs(Datum.CHINA_2000))
        assertEquals("EPSG:4533", CrsGuess.of(45400000.0, 5371000.0).srs(Datum.CHINA_2000))
        assertNull(three.srs(null), "the datum is asked for")
        assertNull(three.srs(Datum.WGS_84))
    }

    @Test
    fun anEastingAloneLeavesTheMeridianOpen() {
        val g = CrsGuess.of(586577.7, 3792901.7)
        assertEquals(Kind.UNZONED, g.kind)
        assertNull(g.srs(Datum.CHINA_2000), "the meridian is asked for")
        assertEquals("EPSG:4545" to "EPSG:2381", g.srs(Datum.CHINA_2000, 108) to g.srs(Datum.XIAN_80, 108))
        assertEquals("EPSG:2433" to "EPSG:32649", g.srs(Datum.BEIJING_54, 108) to g.srs(Datum.WGS_84, 111))
        assertNull(g.srs(Datum.WGS_84, 108), "UTM has no zone there")
        assertEquals(listOf(108, 111, 105), g.meridians(Datum.CHINA_2000, 108.9).take(3))
        assertEquals(listOf(111, 105, 117), g.meridians(Datum.WGS_84, 109.0).take(3))
        assertEquals(21 to 75, g.meridians(null, null).let { it.size to it.first() })
        // 西安 from 105: too far off for a three degree zone, in a six degree one.
        assertEquals(listOf(105, 111, 99), CrsGuess.of(862988.8, 3799534.5).meridians(Datum.CHINA_2000, 107.9).take(3))
        // 三亚 from 108, at the edge of its zone and in the south, where degrees are long.
        assertEquals(false, CrsGuess.of(659704.6, 2019311.5).wide)
    }

    @Test
    fun degreesAndWebMercator() {
        val g = CrsGuess.of(108.94, 34.26)
        assertEquals(listOf("EPSG:4490", "EPSG:4610", "EPSG:4214", "EPSG:4326"), g.datums.map { g.srs(it) })
        assertEquals(Kind.MERCATOR to "EPSG:3857", CrsGuess.of(12127145.3, 4063767.3).let { it.kind to it.srs(null) })
        assertEquals(Kind.MERCATOR, CrsGuess.of(8458054.9, 4789220.4).kind)
        // 北京 on the web's maps looks like nothing else, 漠河 and 哈尔滨 like the west of zone 13.
        assertEquals(Kind.MERCATOR, CrsGuess.of(12956475.5, 4852872.3).kind)
        val north = CrsGuess.of(13639977.2, 5700000.0)
        assertTrue(north.kind == Kind.ZONED && north.zone == 13 && north.mercatorToo)
        assertEquals(false, CrsGuess.of(36586577.7, 3792901.7).mercatorToo)
    }

    @Test
    fun theOtherWayRound() {
        val g = CrsGuess.of(3792901.7, 36586577.7)
        assertEquals(Triple(Kind.ZONED, true, "EPSG:4524"), Triple(g.kind, g.swapped, g.srs(Datum.CHINA_2000)))
        assertEquals(Kind.UNZONED to true, CrsGuess.of(3792901.7, 586577.7).let { it.kind to it.swapped })
        assertEquals(Kind.DEGREES to true, CrsGuess.of(34.26, 108.94).let { it.kind to it.swapped })
        assertEquals(Kind.DEGREES to true, CrsGuess.of(39.47, 75.98).let { it.kind to it.swapped }, "喀什, not the Arctic Ocean")
        assertEquals(Kind.DEGREES to false, CrsGuess.of(15.6, 78.2).let { it.kind to it.swapped }, "Svalbard")
    }

    @Test
    fun whatIsNoneOfThemIsLeftToTheUser() {
        // A site's own grid, a drawing in millimetres, a zone there is not, nothing at all.
        for ((x, y) in listOf(5000.0 to 5000.0, 586577700.0 to 3792901700.0, 24500000.0 to 3792901.0, 500000.0 to -3792901.0, Double.NaN to 1.0)) {
            val g = CrsGuess.of(x, y)
            assertEquals(Kind.UNKNOWN, g.kind, "$x $y")
            assertTrue(g.datums.isEmpty() && g.srs(Datum.CHINA_2000, 108) == null && g.meridians(null, null).isEmpty())
        }
    }
}
