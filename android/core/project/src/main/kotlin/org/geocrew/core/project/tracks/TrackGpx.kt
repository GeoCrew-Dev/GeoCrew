package org.geocrew.core.project.tracks

import java.io.IOException
import java.io.InputStream
import java.io.Writer
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import org.geocrew.core.project.maps.XmlScan

/** A place on a track: WGS 84 degrees, the [height] in metres and how far off it may be ([accuracy]), when known, and when it was, in milliseconds since 1970. */
data class TrackSpot(val longitude: Double, val latitude: Double, val height: Double? = null, val accuracy: Double? = null, val time: Long? = null)

/** A track as recorded: its [parts] in the order walked, a new one after each pause. */
data class RecordedTrack(val name: String?, val parts: List<List<TrackSpot>>) {
    val spots: Int get() = parts.sumOf { it.size }

    /** Whether each spot has its time, so that something can be looked up by it. */
    val timed: Boolean get() = spots > 0 && parts.all { part -> part.all { it.time != null } }
}

/**
 * Tracks with the time and height of each spot as GPX 1.1, the file GeoCrew
 * keeps with a track's line (ADR 0004) and any track software reads. The
 * accuracy is in a namespace of GeoCrew's own, which others skip.
 */
object TrackGpx {
    /** The MIME type of such a file. */
    const val TYPE = "application/gpx+xml"

    /** A day's track at a spot a second is 86 400. */
    private const val MOST_SPOTS = 1_000_000
    private const val OWN = "urn:geocrew:track:1"

    /** More spots than any track has, or a file that is not XML at all. */
    class NotATrack(message: String) : IOException(message)

    fun write(out: Writer, track: RecordedTrack) {
        out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.write("<gpx version=\"1.1\" creator=\"GeoCrew\" xmlns=\"http://www.topografix.com/GPX/1/1\" xmlns:g=\"$OWN\">\n<trk>")
        track.name?.let { out.write("<name>${escaped(it)}</name>") }
        // Phones give heights over the ellipsoid; most software takes ele for the one above the sea.
        out.write("<cmt>ele: height above the WGS 84 ellipsoid</cmt>\n")
        for (part in track.parts) {
            out.write("<trkseg>\n")
            for (s in part) {
                out.write("<trkpt lat=\"${plain(s.latitude, 9)}\" lon=\"${plain(s.longitude, 9)}\">")
                s.height?.let { out.write("<ele>${plain(it, 3)}</ele>") }
                s.time?.let { out.write("<time>${Instant.ofEpochMilli(it).truncatedTo(ChronoUnit.MILLIS)}</time>") }
                s.accuracy?.let { out.write("<extensions><g:accuracy>${plain(it, 3)}</g:accuracy></extensions>") }
                out.write("</trkpt>\n")
            }
            out.write("</trkseg>\n")
        }
        out.write("</trk>\n</gpx>\n")
    }

    /**
     * The tracks in a GPX file, of any version and from any software, in their
     * order; routes and waypoints are not tracks. A spot with no sound place is
     * left out, a time or height that cannot be read is not known. A file cut
     * short gives what came. [stop] is asked now and then.
     */
    fun read(input: InputStream, stop: () -> Boolean = { false }): List<RecordedTrack> {
        val scan = XmlScan(input, stop)
        val tracks = ArrayList<RecordedTrack>()
        var parts = ArrayList<List<TrackSpot>>()
        var part = ArrayList<TrackSpot>()
        var name: String? = null
        var spot: TrackSpot? = null
        var seen = 0
        var any = false
        fun endPart() {
            if (part.isNotEmpty()) parts.add(part)
            part = ArrayList()
        }
        fun endTrack() {
            endPart()
            if (parts.isNotEmpty()) tracks.add(RecordedTrack(name, parts))
            parts = ArrayList()
            name = null
        }
        while (true) {
            when (scan.next()) {
                XmlScan.Event.OPEN -> {
                    any = true
                    if (scan.name == "trkpt") {
                        val lat = scan.attributes["lat"]?.trim()?.toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
                        val lon = scan.attributes["lon"]?.trim()?.toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
                        spot = if (lat != null && lon != null) TrackSpot(lon, lat) else null
                        if (++seen > MOST_SPOTS) throw NotATrack("more than $MOST_SPOTS spots")
                    }
                }
                XmlScan.Event.TEXT -> {
                    val path = scan.path
                    val inside = path.getOrNull(path.size - 2)
                    val s = spot
                    when (path.lastOrNull()) {
                        "ele" -> if (inside == "trkpt" && s != null) spot = s.copy(height = scan.text.toDoubleOrNull()?.takeIf { it.isFinite() })
                        "time" -> if (inside == "trkpt" && s != null) spot = s.copy(time = time(scan.text))
                        "accuracy" -> if (s != null && "trkpt" in path) spot = s.copy(accuracy = scan.text.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 })
                        "name" -> if (inside == "trk") name = scan.text
                    }
                }
                XmlScan.Event.CLOSE -> when (scan.name) {
                    "trkpt" -> {
                        spot?.let(part::add)
                        spot = null
                    }
                    "trkseg" -> endPart()
                    "trk" -> endTrack()
                }
                XmlScan.Event.END -> {
                    endTrack()
                    if (!any) throw NotATrack("no XML")
                    return tracks
                }
            }
        }
    }

    /** What [text] says as a time; one with no zone is UTC, as GPX has it. */
    private fun time(text: String): Long? = try {
        OffsetDateTime.parse(text).toInstant().toEpochMilli()
    } catch (_: DateTimeException) {
        try {
            LocalDateTime.parse(text.replace(' ', 'T')).toInstant(ZoneOffset.UTC).toEpochMilli()
        } catch (_: DateTimeException) {
            null
        }
    }

    private fun plain(x: Double, places: Int): String = BigDecimal.valueOf(x).setScale(places, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    private fun escaped(text: String): String = buildString {
        for (c in text) when {
            c == '&' -> append("&amp;")
            c == '<' -> append("&lt;")
            c == '>' -> append("&gt;")
            // Control characters have no place in XML at all.
            c < ' ' && c != '\t' && c != '\n' && c != '\r' -> Unit
            else -> append(c)
        }
    }
}
