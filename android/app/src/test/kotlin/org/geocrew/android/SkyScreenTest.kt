package org.geocrew.android

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkyScreenTest {
    private val china = ZoneId.of("Asia/Shanghai")
    private val day = LocalDate.of(2026, 12, 24)

    @Test
    fun `times are to the nearest minute and stay in their day`() {
        assertEquals("07:48", clockText(Instant.parse("2026-12-23T23:47:36Z"), china, day))
        assertEquals("07:47", clockText(Instant.parse("2026-12-23T23:47:12Z"), china, day))
        assertEquals("24:00", clockText(Instant.parse("2026-12-24T15:59:45Z"), china, day))
    }

    @Test
    fun `angles have a sign, and nothing has none of it left`() {
        assertEquals("-4.18°", signedText(-4.1778))
        assertEquals("+4.10°", signedText(4.1031))
        assertEquals("+0.00°", signedText(-0.001))
        assertEquals("108.9400°E 34.2600°N", placeText(108.94, 34.26))
        assertEquals("71.5000°W 33.0000°S", placeText(-71.5, -33.0))
    }

    // Sunrise by PyEphem, 23:47:36 UTC the day before; the declination by pygeomag; Xi'an's 3 degree zone is about 108° E.
    @Test
    fun `asked for a place and a time, the sun and the norths`() {
        val sky = skyAt(108.94, 34.26, Instant.parse("2026-12-24T07:00:00Z"), china)
        fun said(key: String) = sky.getValue(key).jsonPrimitive.content
        assertEquals(214.21, said("sun_azimuth").toDouble(), 0.03)
        assertEquals(-4.18, said("declination").toDouble(), 0.011)
        assertEquals("108", said("meridian"))
        assertEquals("111", said("meridian_6"))
        assertTrue(said("rise"), said("rise").startsWith("2026-12-24T07:47:3"))
        assertTrue(said("set"), said("set").endsWith("+08:00"))
    }

    @Test
    fun `far north a day without the sun leaves its rising out`() {
        val sky = skyAt(18.96, 69.65, Instant.parse("2026-12-21T11:00:00Z"), ZoneId.of("Europe/Oslo"))
        assertTrue("rise" !in sky && "set" !in sky && "dawn" in sky)
        assertEquals("false", sky.getValue("sun_all_day").jsonPrimitive.content)
    }
}
