package org.geocrew.core.project.tracks

import java.io.StringWriter
import java.nio.charset.Charset
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrackGpxTest {
    private fun read(text: String, charset: Charset = Charsets.UTF_8) = TrackGpx.read(text.toByteArray(charset).inputStream())

    @Test
    fun `what is written is read back, pauses, names and all`() {
        val at = Instant.parse("2026-12-24T01:02:03.456Z").toEpochMilli()
        val track = RecordedTrack(
            "北坡 <1号线> & \"补测\"\u0001",
            listOf(
                listOf(TrackSpot(108.123456789, 34.987654321, 1234.567, 3.5, at), TrackSpot(-0.000000001, -34.5, null, null, at + 5_000)),
                listOf(TrackSpot(108.2, 35.0, -12.0, 0.012, at + 600_000)),
            ),
        )
        val text = StringWriter().also { TrackGpx.write(it, track) }.toString()
        // A control character cannot be in XML; the rest is as it was.
        assertEquals(listOf(track.copy(name = "北坡 <1号线> & \"补测\"")), read(text))
        assertTrue("<time>2026-12-24T01:02:03.456Z</time>" in text)
        assertTrue("lon=\"-0.000000001\"" in text, "no 1.0E-9 in a file others read")
    }

    @Test
    fun `other software's files are read, whatever else is in them`() {
        val text = """<?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="Garmin Connect" xmlns="http://www.topografix.com/GPX/1/1" xmlns:ns3="http://www.garmin.com/xmlschemas/TrackPointExtension/v1">
            <metadata><name>not the track's</name><time>2020-01-01T00:00:00Z</time></metadata>
            <wpt lat="1" lon="2"><ele>5</ele><time>2020-01-01T00:00:00Z</time><name>a waypoint</name></wpt>
            <rte><name>a route</name><rtept lat="3" lon="4"/></rte>
            <trk><name><![CDATA[Morning & hike]]></name><type>hiking</type>
              <trkseg><trkpt lat="30.0" lon="110.0"><ele>99.5</ele><time>2026-12-24T09:00:00+08:00</time>
                <extensions><ns3:TrackPointExtension><ns3:hr>120</ns3:hr></ns3:TrackPointExtension></extensions></trkpt>
              <trkpt lat="95" lon="110"><time>2026-12-24T01:00:01Z</time></trkpt>
              <trkpt lat="30.001" lon="110.0"><ele>n/a</ele><time>2026-12-24 01:00:10</time></trkpt>
              <trkpt lat="30.002" lon="110.0"><time>noon</time></trkpt></trkseg><trkseg/></trk>
            <trk><trkseg><trkpt lat="31" lon="111"/></trkseg></trk></gpx>"""
        val first = Instant.parse("2026-12-24T01:00:00Z").toEpochMilli()
        val (a, b) = read(text)
        assertEquals("Morning & hike", a.name)
        assertEquals(listOf(listOf(TrackSpot(110.0, 30.0, 99.5, null, first), TrackSpot(110.0, 30.001, null, null, first + 10_000), TrackSpot(110.0, 30.002))), a.parts)
        assertEquals(false, a.timed)
        assertNull(b.name)
        assertEquals(1, b.spots)
    }

    @Test
    fun `a file cut short gives what came, one in GBK its name, and one that is no XML says so`() {
        val cut = "<gpx><trk><name>x</name><trkseg><trkpt lat=\"30\" lon=\"110\"><ele>5</ele></trkpt><trkpt lat=\"30.1\" lon=\"110\"><el"
        assertEquals(1, read(cut).single().spots)
        val gbk = "<?xml version=\"1.0\" encoding=\"GB2312\"?><gpx version=\"1.0\"><trk><name>老君山踏勘</name><trkseg><trkpt lat=\"30\" lon=\"110\"/></trkseg></trk></gpx>"
        assertEquals("老君山踏勘", read(gbk, Charset.forName("GBK")).single().name)
        assertEquals(emptyList(), read("<gpx/>"))
        assertFailsWith<TrackGpx.NotATrack> { read("lat,lon\n30,110\n") }
        assertFailsWith<TrackGpx.NotATrack> { read("") }
    }
}
