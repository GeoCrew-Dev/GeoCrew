package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.geocrew.core.project.CoordinateText.Gauss
import org.geocrew.core.project.CoordinateText.Projected
import org.geocrew.core.project.CoordinateText.Utm

class CoordinateTextTest {
    private fun degrees(text: String): Pair<Double, Double> = assertIs<CoordinateText.Geographic>(CoordinateText.read(text), text).let { it.longitude to it.latitude }

    private fun near(longitude: Double, latitude: Double, text: String) {
        val (x, y) = degrees(text)
        assertTrue(kotlin.math.abs(x - longitude) < 1e-9 && kotlin.math.abs(y - latitude) < 1e-9, "$text: $x, $y")
    }

    // 108°45′30″ is 108.758333…, 34°12′30″ 34.208333…: worked out by hand.
    @Test
    fun readsLongitudeAndLatitudeAsTheyAreWritten() {
        val (x, y) = 108 + 45.5 / 60 to 34 + 12.5 / 60
        for (t in listOf(
            "108°45′30″E, 34°12′30″N", "34°12′30″N 108°45′30″E", "N34°12′30″ E108°45′30″", "N34°12'30\"E108°45'30\"", "34°12′30″N108°45′30″E",
            "东经108°45′30″，北纬34°12′30″", "北纬34度12分30秒东经108度45分30秒", "经度：108°45′30″ 纬度：34°12′30″", "34 12 30 108 45 30", "34 12.5, 108 45.5", "108：45：30，34：12：30",
            "（１０８°４５′３０″，３４°１２′３０″）", "lat 34°12.5' lon 108°45.5'",
        )) near(x, y, t)
        near(108.9, 34.2, "34.2, 108.9")
        near(108.9, 34.2, "108.9 34.2")
        near(108.9, 34.2, "x=34.2 y=108.9")
        near(-70.5, -33.4, "33.4S 70.5W")
        near(16.3, 48.2, "lat=48.2, lon=16.3")
        near(116.0, 39.0, "39N, 116E")
    }

    @Test
    fun asksWhenItCanBeReadInTwoWays() {
        // Vienna or somewhere at sea.
        assertTrue("two ways" in assertFailsWith<CoordinateText.Unread> { CoordinateText.read("48.2, 16.3") }.message!!)
        for (t in listOf("", "你好", "34.2", "34°72′, 108°", "200, 95", "1, 2, 3", "108.9E, 34.2E", "3765432.1, 34.2")) assertFailsWith<CoordinateText.Unread>(t) { CoordinateText.read(t) }
    }

    @Test
    fun readsMetresInTheirZone() {
        val zone36 = Projected(3765432.1, 501234.5, Gauss(108.0, 3))
        for (t in listOf("3765432.1, 36501234.5", "X=3765432.1 Y=36501234.5", "36501234.5 3765432.1", "x: 36501234.5, y: 3765432.1", "北坐标 3765432.1 东坐标 36501234.5", "3765432.1m, 36501234.5m")) {
            assertEquals(zone36, CoordinateText.read(t), t)
        }
        assertEquals(Projected(3765432.0, 360000.0, Gauss(111.0, 6)), CoordinateText.read("3765432 19360000"))
        assertEquals(zone36, CoordinateText.read("3765432.1 501234.5", system = "gauss3", zone = 36))
        assertEquals(zone36, CoordinateText.read("501234.5,3765432.1", zone = 36))
        assertEquals(zone36, CoordinateText.read("501234.5,3765432.1", meridian = 108.0))
        assertEquals(Gauss(109.5, 0), assertIs<Projected>(CoordinateText.read("501234.5,3765432.1", meridian = 109.5)).zone)
        // Neither size tells which is north: by X and Y as Chinese maps have them, or by name, else asked.
        assertEquals(Projected(612345.0, 512345.0, Gauss(111.0, 3)), CoordinateText.read("X=612345 Y=512345", meridian = 111.0))
        assertEquals(Projected(612345.0, 512345.0, Gauss(111.0, 3)), CoordinateText.read("Easting: 512345, Northing: 612345", meridian = 111.0))
        assertFailsWith<CoordinateText.Unread> { CoordinateText.read("612345, 512345", meridian = 111.0) }
        // No zone is said: asked for; 45 may be of three degrees or UTM's.
        for ((s, z) in listOf<Pair<String?, Int?>>(null to null, "gauss3" to null, null to 45, "gauss3" to 19, "utm" to null, "gauss6" to 36)) {
            assertFailsWith<CoordinateText.Unread>("$s $z") { CoordinateText.read("3765432.1 501234.5", system = s, zone = z) }
        }
        assertFailsWith<CoordinateText.Unread> { CoordinateText.read("3765432.1 24501234.5") }
    }

    @Test
    fun readsUtmWithItsBand() {
        assertEquals(Projected(3812345.0, 321123.0, Utm(49)), CoordinateText.read("49N 321123 3812345"))
        // The band S lies in the northern half; far from it, S is the southern half.
        assertEquals(Projected(3812345.0, 321123.0, Utm(49)), CoordinateText.read("49S 321123, 3812345"))
        assertEquals(Projected(5812345.0, 321123.0, Utm(55, south = true)), CoordinateText.read("UTM zone 55S 321123 5812345"))
        assertEquals(Projected(5812345.0, 321123.0, Utm(55, south = true)), CoordinateText.read("55H 321123 5812345"))
        assertEquals(Projected(3812345.0, 321123.0, Utm(49)), CoordinateText.read("321123, 3812345", system = "utm", zone = 49))
        // No zone, but a place.
        near(108.0, 49.0, "49N 108E")
    }

    @Test
    fun namesTheSystem() {
        // EPSG:4545 is CGCS2000 / 3-degree Gauss-Kruger CM 108E, 4508 the six-degree CM 111E, by EPSG's registry.
        assertEquals(listOf(4545, 4508, null, 4534, 4554), listOf(Gauss(108.0, 3), Gauss(111.0, 6), Gauss(109.5), Gauss(75.0, 3), Gauss(135.0, 3)).map { it.epsg })
        assertEquals(listOf(32649, 32755), listOf(Utm(49), Utm(55, true)).map { it.epsg })
    }
}
