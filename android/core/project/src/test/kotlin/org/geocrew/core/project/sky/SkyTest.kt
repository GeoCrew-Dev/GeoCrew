package org.geocrew.core.project.sky

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SkyTest {
    private val china = ZoneId.of("Asia/Shanghai")

    private fun near(time: String, at: Instant?, seconds: Long = 60) {
        val off = Duration.between(Instant.parse(time), assertNotNull(at)).seconds
        assertTrue(abs(off) <= seconds, "$at is $off s from $time")
    }

    // The values NOAA publishes with the model (WMM2025 test values): declination, inclination, strength.
    @Test
    fun `the magnetic field is the one published with the model`() {
        val first = Instant.parse("2025-01-01T00:00:00Z").toEpochMilli()
        // Half of 2027, which has 365 days.
        val middle = Instant.parse("2027-07-02T12:00:00Z").toEpochMilli()
        for ((time, height, latitude, longitude, declination, inclination, strength) in listOf(
            Published(first, 0.0, 80.0, 0.0, 1.28, 83.21, 55178.5),
            Published(first, 0.0, 0.0, 120.0, -0.16, -14.93, 41064.3),
            Published(first, 0.0, -80.0, 240.0, 68.78, -72.00, 54698.2),
            Published(first, 100_000.0, 80.0, 0.0, 0.85, 83.26, 52964.9),
            Published(first, 100_000.0, 0.0, 120.0, -0.15, -15.08, 39032.1),
            Published(first, 100_000.0, -80.0, 240.0, 68.21, -72.19, 52035.0),
            Published(middle, 0.0, 80.0, 0.0, 2.59, 83.24, 55253.9),
            Published(middle, 0.0, 0.0, 120.0, -0.24, -14.65, 41036.9),
            Published(middle, 0.0, -80.0, 240.0, 68.49, -71.92, 54474.2),
            Published(middle, 100_000.0, 80.0, 0.0, 2.16, 83.29, 53034.3),
            Published(middle, 100_000.0, 0.0, 120.0, -0.23, -14.81, 39007.4),
            Published(middle, 100_000.0, -80.0, 240.0, 67.93, -72.10, 51825.7),
        )) {
            val field = Magnetism.at(longitude, latitude, height, time)
            assertEquals(declination, field.declination, 0.0051, "$latitude $longitude")
            assertEquals(inclination, field.inclination, 0.0051)
            assertEquals(strength, field.strength, 0.06)
        }
    }

    private data class Published(val time: Long, val height: Double, val latitude: Double, val longitude: Double, val declination: Double, val inclination: Double, val strength: Double)

    // By pygeomag 1.1.0, which is written apart from this, for the end of 2026: Xi'an, Beijing, Kashgar at 1300 m, Mohe, Lhasa at 3650 m.
    @Test
    fun `the needle in China`() {
        val time = Instant.parse("2026-12-24T00:00:00Z").toEpochMilli()
        assertEquals(-4.178, Magnetism.declination(108.94, 34.26, time = time), 0.002)
        assertEquals(-7.564, Magnetism.declination(116.4, 39.9, time = time), 0.002)
        assertEquals(4.103, Magnetism.declination(75.99, 39.47, 1300.0, time), 0.002)
        assertEquals(-12.772, Magnetism.declination(122.53, 52.97, time = time), 0.002)
        assertEquals(-0.063, Magnetism.declination(91.1, 29.65, 3650.0, time), 0.002)
    }

    @Test
    fun `a pole and a phone whose clock is wrong still give an angle`() {
        for (latitude in listOf(-90.0, 90.0)) assertTrue(Magnetism.declination(0.0, latitude, time = 0).isFinite())
        assertEquals(Magnetism.declination(108.94, 34.26, time = 0), Magnetism.declination(108.94, 34.26, time = 1_000_000_000_000), "never carried back more than ten years")
        assertTrue(abs(Magnetism.declination(108.94, 34.26, time = Long.MAX_VALUE / 1_000_000)) < 10)
    }

    // The worked example of NREL's Solar Position Algorithm (NREL/TP-560-34302, table A5.1): zenith 50.11162, azimuth
    // 194.34024 at 12:30:30 in Golden, Colorado; rising at 6:12:43, seven hours behind UTC. The
    // setting it prints, 17:20:19, is the evening before's: it takes the one in the same day of UTC. On the 17th PyEphem has it at 17:18:51.
    @Test
    fun `the sun is where the published example has it`() {
        val sun = Sun.at(-105.1786, 39.742476, Instant.parse("2003-10-17T19:30:30Z"))
        assertEquals(194.3402, sun.azimuth, 0.01)
        assertEquals(90 - 50.1116, sun.altitude, 0.01)
        val day = Sun.day(-105.1786, 39.742476, LocalDate.of(2003, 10, 17), ZoneOffset.ofHours(-7))
        near("2003-10-17T13:12:43Z", day.rise, 20)
        near("2003-10-18T00:18:51Z", day.set, 20)
        near("2003-10-17T00:20:19Z", Sun.day(-105.1786, 39.742476, LocalDate.of(2003, 10, 16), ZoneOffset.ofHours(-7)).set, 20)
    }

    // By PyEphem 4.2.1 (the VSOP87 theory), the horizon at -0.833 and -6 degrees.
    @Test
    fun `a day in Xi'an, Kashgar, Mohe and Sanya`() {
        val xian = Sun.day(108.94, 34.26, LocalDate.of(2026, 12, 24), china)
        near("2026-12-23T23:19:43Z", xian.dawn)
        near("2026-12-23T23:47:36Z", xian.rise)
        near("2026-12-24T04:43:38Z", xian.noon)
        near("2026-12-24T09:39:42Z", xian.set)
        near("2026-12-24T10:07:35Z", xian.dusk)
        assertEquals(118.10, xian.riseAzimuth!!, 0.05)
        assertEquals(241.90, xian.setAzimuth!!, 0.05)
        assertEquals(32.32, xian.noonAltitude, 0.02)
        assertNull(xian.always)
        val kashgar = Sun.day(75.99, 39.47, LocalDate.of(2026, 6, 21), china)
        near("2026-06-20T23:29:02Z", kashgar.rise)
        near("2026-06-21T14:26:35Z", kashgar.set)
        val mohe = Sun.day(122.53, 52.97, LocalDate.of(2026, 6, 21), china)
        near("2026-06-20T19:23:49Z", mohe.rise)
        near("2026-06-21T12:19:27Z", mohe.set)
        assertEquals(47.18, mohe.riseAzimuth!!, 0.1)
        val sanya = Sun.day(109.5, 18.25, LocalDate.of(2026, 12, 24), china)
        near("2026-12-23T23:10:17Z", sanya.rise)
        near("2026-12-24T10:12:32Z", sanya.set)
        // In the afternoon in Xi'an, to find north by the sun; the altitude is raised by the air, 0.04 degrees there.
        val sun = Sun.at(108.94, 34.26, Instant.parse("2026-12-24T07:00:00Z"))
        assertEquals(214.21, sun.azimuth, 0.02)
        assertEquals(23.857 + 0.037, sun.altitude, 0.02)
    }

    @Test
    fun `days without a rising or a setting say which`() {
        val oslo = ZoneId.of("Europe/Oslo")
        assertEquals(false, Sun.day(18.96, 69.65, LocalDate.of(2026, 12, 21), oslo).always)
        assertEquals(true, Sun.day(18.96, 69.65, LocalDate.of(2026, 6, 21), oslo).always)
        assertNull(Sun.day(18.96, 69.65, LocalDate.of(2026, 6, 21), oslo).dawn, "never dark")
        // A day of 23 hours, when the clocks go on.
        assertNotNull(Sun.day(18.96, 69.65, LocalDate.of(2026, 3, 29), oslo).rise)
    }

    // By PROJ 9 (pyproj's meridian_convergence) in EPSG:4544, 4543 and 32649.
    @Test
    fun `the grid's north turns away from its meridian`() {
        assertEquals(2.95089006, GridNorth.convergence(110.2, 34.5, 105.0), 1e-6)
        assertEquals(1.02861894, GridNorth.convergence(106.6, 40.0, 105.0), 1e-7)
        assertEquals(0.75013049, GridNorth.convergence(103.5, 30.0, 102.0), 1e-7)
        assertEquals(-0.62656135, GridNorth.convergence(109.0, 18.25, 111.0), 1e-7)
        assertEquals(0.0, GridNorth.convergence(105.0, 40.0, 105.0))
        // Over the date line it is one degree away, not 359.
        assertEquals(GridNorth.convergence(3.0, 40.0, 2.0), GridNorth.convergence(-179.5, 40.0, 179.5), 1e-9)
        assertEquals(108, GridNorth.meridian(108.94, 3))
        assertEquals(111, GridNorth.meridian(108.94, 6))
        assertEquals(105, GridNorth.meridian(107.9, 6))
        assertEquals(-177, GridNorth.meridian(-179.5, 6))
    }
}
