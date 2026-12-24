package org.geocrew.core.project.gnss

import java.time.Instant
import kotlin.random.Random
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NmeaTest {
    private val now = Instant.parse("2026-12-24T05:30:00Z")
    private fun reader(clock: Instant = now) = NmeaReader { clock }

    // A sentence with its checksum worked out, for those written here.
    private fun s(body: String) = "$" + body + "*" + "%02X".format(body.fold(0) { x, c -> x xor c.code }) + "\r\n"
    private fun gga(time: String, solution: Int = 4, talker: String = "GN", latitude: String = "3036.1234567,N", longitude: String = "11418.7654321,E", rest: String = "18,0.7,45.123,M,-12.345,M,1.0,0123") =
        s("${talker}GGA,$time,$latitude,$longitude,$solution,$rest")

    private fun NmeaReader.all(text: String): List<ReceiverFix> = feed(text.toByteArray(Charsets.ISO_8859_1)) + listOfNotNull(flush())
    private fun time(text: String): Instant = Instant.parse(text)

    /** The sentence every description of NMEA shows, with the checksum it has there: 48°07.038′ N, 11°31.000′ E. */
    @Test
    fun theWellKnownSentenceIsRead() {
        val fix = reader(time("2026-03-23T12:00:00Z")).all("\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47\r\n").single()
        assertEquals(48 + 7.038 / 60, fix.latitude, 1e-12)
        assertEquals(11 + 31.0 / 60, fix.longitude, 1e-12)
        assertEquals(listOf<Any?>(Solution.SINGLE, 545.4, 46.9, 8, 0.9, null, null), listOf(fix.solution, fix.altitude, fix.undulation, fix.satellites, fix.hdop, fix.accuracy, fix.correctionAge))
        assertEquals(592.3, fix.ellipsoidal!!, 1e-9)
        assertEquals(time("2026-03-23T12:35:19Z"), fix.time)
        assertEquals("\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47", fix.gga)
    }

    @Test
    fun aMomentIsGivenWholeOnceTheNextBegins() {
        val r = reader()
        // Errors north 0.012, east 0.016: 0.020 on the ground by hand (3, 4, 5).
        val first = gga("053000.00") + s("GNGST,053000.00,0.5,0.02,0.01,45,0.012,0.016,0.031") + s("GNRMC,053000.00,A,3036.1234567,N,11418.7654321,E,0.0,,241226,,,R")
        assertEquals(emptyList(), r.feed(first.toByteArray()))
        val fix = r.feed(gga("053001.00", solution = 5).toByteArray()).single()
        assertEquals(Solution.FIXED, fix.solution)
        assertEquals(0.020, fix.accuracy!!, 1e-12)
        assertEquals(0.031 to 1.0, fix.up to fix.correctionAge)
        assertEquals("0123", fix.station)
        assertEquals(30 + 36.1234567 / 60, fix.latitude, 1e-13)
        assertEquals(time("2026-12-24T05:30:00Z"), fix.time)
        // The errors of the moment before are not the next one's.
        assertNull(assertNotNull(r.flush()).also { assertEquals(Solution.FLOAT, it.solution) }.accuracy)
        assertNull(r.flush())
    }

    @Test
    fun errorsMayComeBeforeThePlaceAndWithGaps() {
        assertEquals(0.05, reader().all(s("GNGST,053000.00,,,,,0.03,0.04,") + gga("053000.00")).single().let { assertNull(it.up); it.accuracy!! }, 1e-12)
        assertNull(reader().all(gga("053000.00") + s("GNGST,053000.00,,,,,,,")).single().accuracy)
    }

    @Test
    fun whatIsSpoiltOnTheWayIsLeftOut() {
        val whole = gga("053000.00")
        val r = reader()
        // Cut short, run into the next one; one letter wrong; no checksum; a checksum that is no number; binary between; other line ends; none at all.
        val spoilt = whole.take(30) + whole.replace("3036", "3037") + whole.substringBefore('*') + "\r\n" + whole.dropLast(4) + "ZZ\r\n" + "\u00d3\u0000\u0013>\u00d0\u0000\n\r\n\n" + "\u00b5b\u0001\u0007$\u0000\u0001"
        val fixes = r.feed((spoilt + whole.replace("\r\n", "\n") + gga("053001.00").replace("\r\n", "\r") + gga("053002.00").trim() + gga("053003.00")).toByteArray(Charsets.ISO_8859_1)) + listOfNotNull(r.flush())
        assertEquals(listOf("05:30:00", "05:30:01", "05:30:02", "05:30:03"), fixes.map { it.time.toString().substring(11, 19) })
        assertTrue(fixes.all { it.latitude == fixes[0].latitude })
        assertEquals(4, r.good)
        assertTrue(r.bad >= 4, "${r.bad}")
    }

    @Test
    fun piecesOfAnySizeComeToTheSame() {
        val text = (0..40).joinToString("") { i -> gga("0530%02d.00".format(i)) + s("GNGST,0530%02d.00,,,,,0.012,0.016,0.031".format(i)) + "\u0003\u00ff$" }.toByteArray(Charsets.ISO_8859_1)
        val whole = reader().let { r -> r.feed(text) + listOfNotNull(r.flush()) }
        assertEquals(41, whole.size)
        assertTrue(whole.all { it.accuracy != null })
        val random = Random(7)
        repeat(20) {
            val r = reader()
            val out = ArrayList<ReceiverFix>()
            var at = 0
            while (at < text.size) {
                val n = minOf(1 + random.nextInt(60), text.size - at)
                out += r.feed(text.copyOfRange(at, at + n))
                at += n
            }
            r.flush()?.let { out += it }
            assertEquals(whole, out)
        }
    }

    @Test
    fun ofSystemsThatEachSpeakForThemselvesTheOneWithAllOrTheBestIsTaken() {
        val all = "3036.0000000,N"
        val alone = "3037.0000000,N"
        for (order in listOf(listOf("GP", "GN", "GB"), listOf("GN", "GP", "GB"), listOf("GB", "GP", "GN"))) {
            val text = order.joinToString("") { t -> gga("053000.00", if (t == "GN") 2 else 4, t, latitude = if (t == "GN") all else alone) }
            assertEquals(30.6, reader().all(text).single().latitude, 1e-12, "$order")
        }
        // None with them all: the settled one, in whichever order.
        for (order in listOf(1 to 4, 4 to 1)) assertEquals(Solution.FIXED, reader().all(gga("053000.00", order.first, "GP") + gga("053000.00", order.second, "BD")).single().solution)
    }

    @Test
    fun midnightTakesTheNextDayAndALeapSecondStaysInItsOwn() {
        val r = reader(time("2017-06-30T00:00:00Z"))
        val text = s("GNRMC,235958.00,A,,,,,,,311226,,,A") + listOf("235959.00", "235960.00", "235960.50", "000000.00", "000001.00").joinToString("") { gga(it) } +
            // The date said for the new day comes after its place, and for the old one's again out of order.
            s("GNZDA,000001.00,01,01,2027,00,00") + gga("000002.00")
        assertEquals(
            listOf("2026-12-31T23:59:59Z", "2026-12-31T23:59:59.999Z", "2026-12-31T23:59:59.999Z", "2027-01-01T00:00:00Z", "2027-01-01T00:00:01Z", "2027-01-01T00:00:02Z"),
            r.all(text).map { it.time.toString() },
        )
        // With no date said, the phone's clock just past midnight and the receiver just before, and the other way.
        assertEquals("2026-12-23T23:59:59Z", reader(time("2026-12-24T00:00:03Z")).all(gga("235959.00")).single().time.toString())
        assertEquals("2026-12-25T00:00:01Z", reader(time("2026-12-24T23:59:58Z")).all(gga("000001.00")).single().time.toString())
    }

    /** 24 December 2026 less 1024 weeks is 10 May 2007, by the calendar. */
    @Test
    fun aReceiverWhoseWeeksWentOverIsPutRight() {
        assertEquals("2026-12-24T05:30:00Z", reader().all(gga("053000.00") + s("GPRMC,053000.00,A,,,,,,,100507,,,A")).single().time.toString())
    }

    @Test
    fun aReceiverWithoutAPlaceSaysSo() {
        for (body in listOf("GNGGA,053000.00,,,,,0,00,99.99,,M,,M,,", "GNGGA,,,,,,0,,,,,,,,", "GNGGA,053000.00,3036.1,N,11418.7,E,0,03,,,M,,M,,", "GNGGA,053000.00,,,,,4,12,0.7,,M,,M,,", "GNGGA,053000.00,3076.1,N,11418.7,E,4,12,0.7,1,M,,M,,", "GNGGA,053000.00,9136.1,N,11418.7,E,4,12,0.7,1,M,,M,,", "GNGGA,053000.00,3036.1,X,11418.7,E,4,12,0.7,1,M,,M,,")) {
            val fix = reader().all(s(body)).single()
            assertEquals(Solution.NONE, fix.solution, body)
            assertTrue(fix.longitude.isNaN() && fix.latitude.isNaN(), body)
        }
        assertEquals(listOf(Solution.MANUAL, Solution.SIMULATED), listOf(7, 8).map { reader().all(gga("053000.00", it)).single().solution })
        assertTrue(listOf(Solution.NONE, Solution.MANUAL, Solution.SIMULATED).none { it.real })
    }

    @Test
    fun southAndWestAreLessThanNothingAndNoUndulationNoHeight() {
        val fix = reader().all(gga("053000.00", latitude = "3036.0,S", longitude = "00030.0,W", rest = "9,1.1,10.5,M,,M,,")).single()
        assertEquals(-30.6 to -0.5, fix.latitude to fix.longitude)
        assertEquals(10.5 to null, fix.altitude to fix.ellipsoidal)
    }

    @Test
    fun aReceiverWithOnlyGnsIsReadToo() {
        val gns = s("GNGNS,053000.00,3036.0,N,11418.0,E,RRFN,20,0.6,45.1,-12.3,1.2,0001,V")
        val fix = reader().all(gns).single()
        assertEquals(listOf<Any?>(Solution.FIXED, 45.1, -12.3, 1.2), listOf(fix.solution, fix.altitude, fix.undulation, fix.correctionAge))
        // With a GGA of the same moment it adds nothing, whichever comes first.
        for (text in listOf(gga("053000.00") + gns, gns + gga("053000.00"))) assertNotNull(reader().all(text).single().gga)
    }

    @Test
    fun satellitesAreListedOnceWhateverSignalsTheyAreHeardOn() {
        val r = reader()
        r.all(
            s("GPGSV,2,1,05,01,40,083,46,02,17,308,41,12,07,344,,14,22,228,45,1") + s("GPGSV,2,2,05,20,10,100,33,1") + s("GPGSV,1,1,02,01,40,083,49,02,17,308,30,6") +
                s("BDGSV,1,1,02,07,60,120,50,19,20,200,38") + s("GBGSV,1,1,01,07,60,120,44"),
        )
        assertEquals(listOf(1 to 49, 2 to 41, 12 to null, 14 to 45, 20 to 33), r.satellites.filter { it.system == "GP" }.map { it.number to it.signal }.sortedBy { it.first })
        // Beidou by its old letters and by its new.
        assertEquals(listOf(7 to 44), r.satellites.filter { it.system == "GB" }.map { it.number to it.signal })
    }

    @Test(timeout = 20_000)
    fun rubbishWithoutEndTakesNoMemory() {
        val r = reader()
        val random = Random(3)
        repeat(2_000) { r.feed(random.nextBytes(8_192)) }
        r.feed(ByteArray(1_000_000) { 'A'.code.toByte() })
        r.feed("$".toByteArray() + ByteArray(1_000_000) { 'A'.code.toByte() })
        assertEquals(1, r.all("\r\n" + gga("053000.00")).size)
    }

}
