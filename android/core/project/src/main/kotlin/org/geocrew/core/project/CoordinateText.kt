package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.floor

/**
 * A pair of coordinates as people write, paste and say them: longitude and latitude in degrees, minutes and seconds in
 * either order, or the metres of a Gauss-Krüger or UTM zone, with the zone's number in front of the easting or not. What
 * could be read in two ways is not guessed at: it is refused with what is missing, for the user to be asked.
 */
object CoordinateText {
    sealed interface Place

    /** Longitude and latitude in degrees. */
    data class Geographic(val longitude: Double, val latitude: Double) : Place

    /** Metres in [zone]: [east] with no zone number in front. */
    data class Projected(val north: Double, val east: Double, val zone: Zone) : Place

    /** A projection's zone. */
    sealed interface Zone {
        val meridian: Double
    }

    /** Gauss-Krüger with [meridian] in the middle; [width] degrees wide where it is one of China's zones, else 0. */
    data class Gauss(override val meridian: Double, val width: Int = 0) : Zone {
        /** The CGCS2000 system's EPSG code (easting with no zone number), null for a meridian that is no zone's. */
        val epsg: Int? get() = when {
            meridian % 3 != 0.0 -> null
            width == 6 && meridian in 75.0..135.0 -> 4502 + ((meridian - 75) / 6).toInt()
            meridian in 75.0..135.0 -> 4534 + ((meridian - 75) / 3).toInt()
            else -> null
        }
    }

    data class Utm(val number: Int, val south: Boolean = false) : Zone {
        override val meridian get() = number * 6.0 - 183
        val epsg: Int get() = (if (south) 32700 else 32600) + number
        override fun toString() = "$number" + if (south) "S" else "N"
    }

    /** The text cannot be read, or in more than one way; the message says what is wrong or missing. */
    class Unread(message: String) : IllegalArgumentException(message)

    private enum class Axis { LONGITUDE, LATITUDE, EAST, NORTH, X, Y }

    private val LABEL = Regex("""^(经度|纬度|东坐标|北坐标|横坐标|纵坐标|longitude|latitude|easting|northing|long|lng|lon|lat|[xy]|[en](?=\s*[=:]))\s*[=:]?\s*""", RegexOption.IGNORE_CASE)
    private val AXES = mapOf(
        "经度" to Axis.LONGITUDE, "longitude" to Axis.LONGITUDE, "long" to Axis.LONGITUDE, "lng" to Axis.LONGITUDE, "lon" to Axis.LONGITUDE,
        "纬度" to Axis.LATITUDE, "latitude" to Axis.LATITUDE, "lat" to Axis.LATITUDE,
        "东坐标" to Axis.EAST, "横坐标" to Axis.EAST, "easting" to Axis.EAST, "e" to Axis.EAST,
        "北坐标" to Axis.NORTH, "纵坐标" to Axis.NORTH, "northing" to Axis.NORTH, "n" to Axis.NORTH, "x" to Axis.X, "y" to Axis.Y,
    )
    private val UTM = Regex("""^(?:UTM\s*)?(?:zone\s*)?(\d{1,2})\s*([C-HJ-NP-X])(?=[\s,;:]|$)[\s,;:]*""", RegexOption.IGNORE_CASE)
    private val PARTS = Regex("""\s*[,;、\n]\s*""")
    private const val HEMISPHERES = "NSEW东西南北"

    /**
     * What [text] says. The zone of metres comes from the number in front of the easting, from the text itself ("49N ..."),
     * or from [system] (gauss3, gauss6 or utm) with its [zone], or from the central [meridian] of a Gauss-Krüger zone.
     */
    fun read(text: String, system: String? = null, zone: Int? = null, meridian: Double? = null): Place {
        // Full-width marks and digits as their usual ones; what a keyboard puts for degrees stays for Degrees to read.
        var t = buildString { for (c in text.trim()) append(if (c in '！'..'～') (c.code - 0xFEE0).toChar() else if (c == '\u3000') ' ' else c) }.trim('(', ')', '[', ']', ' ')
        val said = UTM.find(t)?.takeIf { it.groupValues[1].toInt() in 1..60 && metres(t.substring(it.range.last + 1)) }
        if (said != null) t = t.substring(said.range.last + 1)
        val pairs = halves(t)
        if (pairs.isEmpty()) throw Unread("no pair of coordinates in \"$text\"")
        val read = pairs.flatMap { (a, b) -> geographic(a, b) + metres(a, b) }.distinct()
        val place = read.singleOrNull() ?: china(read) ?: throw Unread(
            if (read.isEmpty()) "\"$text\" is no longitude and latitude, nor metres north and east" else "\"$text\" can be read in two ways: say which number is the longitude (or the easting)",
        )
        return when (place) {
            is Degree -> Geographic(place.longitude, place.latitude)
            is Metre -> inZone(place, said, system?.lowercase(), zone, meridian)
        }
    }

    private sealed interface Pair2
    private data class Degree(val longitude: Double, val latitude: Double) : Pair2
    private data class Metre(val north: Double, val east: Double) : Pair2

    // Whether what is left of a text is metres: "49 N 34 12" could else be taken for a zone and a place.
    private fun metres(rest: String) = Regex("""\d{5,}""").findAll(rest).count() >= 2

    // The two halves the text may be meant to have: parted by a comma, or anywhere there is a space or a hemisphere ends one.
    private fun halves(t: String): List<Pair<String, String>> {
        val parts = t.split(PARTS).filter { it.isNotBlank() }
        if (parts.size == 2) return listOf(parts[0] to parts[1])
        if (parts.size != 1) return emptyList()
        val cuts = t.indices.drop(1).filter { i ->
            t[i].isWhitespace() || (t[i - 1].uppercaseChar() in HEMISPHERES && !t[i].isWhitespace() && t.substring(0, i).any { it.isDigit() }) ||
                (t[i].uppercaseChar() in HEMISPHERES && t[i - 1] !in "经纬" && t.substring(0, i).any { it.isDigit() })
        }
        return cuts.map { t.substring(0, it).trim() to t.substring(it).trim() }.filter { (a, b) -> a.any(Char::isDigit) && b.any(Char::isDigit) }.distinct()
    }

    private fun labelled(half: String): Pair<Axis?, String> = LABEL.find(half)?.let { AXES.getValue(it.groupValues[1].lowercase()) to half.substring(it.range.last + 1) } ?: (null to half)

    private fun geographic(a: String, b: String): List<Pair2> {
        val (axisA, textA) = labelled(a)
        val (axisB, textB) = labelled(b)
        fun degrees(text: String, axis: Axis?, wanted: Axis): Double? {
            // X and Y say nothing sure of degrees: some write longitude as X, some latitude.
            if (axis != null && axis != wanted && axis != Axis.X && axis != Axis.Y) return null
            return Degrees.parse(text, if (wanted == Axis.LONGITUDE) Degrees.Axis.LONGITUDE else Degrees.Axis.LATITUDE)?.takeIf { abs(it) <= if (wanted == Axis.LONGITUDE) 180.0 else 90.0 }
        }
        fun one(lon: Pair<Axis?, String>, lat: Pair<Axis?, String>): Pair2? {
            // A letter for a hemisphere must be of the right one; without any letter or label, both orders are tried.
            val x = degrees(lon.second, lon.first, Axis.LONGITUDE) ?: return null
            val y = degrees(lat.second, lat.first, Axis.LATITUDE) ?: return null
            return Degree(x, y)
        }
        return listOfNotNull(one(axisA to textA, axisB to textB), one(axisB to textB, axisA to textA))
    }

    private fun metres(a: String, b: String): List<Pair2> {
        fun number(half: String): Pair<Axis?, Double>? {
            val (axis, text) = labelled(half)
            val bare = text.trim().removeSuffix("米").removeSuffix("m").removeSuffix("M").trim().removeSuffix("E").removeSuffix("N").removeSuffix("e").removeSuffix("n")
            return Numbers.double(bare)?.takeIf { abs(it) > 1000 }?.let { axis to it }
        }
        val first = number(a) ?: return emptyList()
        val second = number(b) ?: return emptyList()
        fun one(north: Pair<Axis?, Double>, east: Pair<Axis?, Double>): Pair2? {
            if (north.first in EASTS || east.first in NORTHS) return null
            val inZone = east.second - floor(east.second / 1e6) * 1e6
            val number = floor(east.second / 1e6).toInt()
            if (north.second !in 0.0..1e7 || inZone !in 1e5..9e5 || (number != 0 && number !in 13..45)) return null
            return Metre(north.second, east.second)
        }
        val both = listOfNotNull(one(first, second), one(second, first))
        // On Chinese maps X is north and Y east: heeded only where the size of the numbers does not tell.
        return if (both.size == 2 && first.first in listOf(Axis.X, Axis.Y)) listOf(if (first.first == Axis.X) both[0] else both[1]) else both
    }

    private val EASTS = setOf(Axis.EAST, Axis.LONGITUDE)
    private val NORTHS = setOf(Axis.NORTH, Axis.LATITUDE)

    // Two readings, one of them in China: that one, as 34.2, 108.9 is meant by everyone here who writes it.
    private fun china(read: List<Pair2>): Pair2? = read.filter { it is Degree && it.longitude in 73.0..136.0 && it.latitude in 3.0..54.0 }.singleOrNull()

    private fun inZone(p: Metre, said: MatchResult?, system: String?, zone: Int?, meridian: Double?): Projected {
        val number = floor(p.east / 1e6).toInt()
        val east = p.east - number * 1e6
        fun at(z: Zone) = Projected(p.north, east, z)
        if (said != null) {
            val letter = said.groupValues[2].uppercase()
            // S is a band of latitudes 32 to 40 north, and is written for the southern half too: by how far north it is.
            return at(Utm(said.groupValues[1].toInt(), south = letter[0] < 'N' || (letter == "S" && p.north !in 3.5e6..4.5e6)))
        }
        if (number in 25..45) return at(Gauss(number * 3.0, 3))
        if (number in 13..23) return at(Gauss(number * 6.0 - 3, 6))
        if (number != 0) throw Unread("there is no zone $number: three-degree zones are 25 to 45 in China, six-degree ones 13 to 23")
        if (system == "utm") {
            val z = zone ?: throw Unread("which UTM zone? China has 43 to 53")
            if (z !in 1..60) throw Unread("there is no UTM zone $z")
            return at(Utm(z))
        }
        if (meridian != null) {
            if (meridian !in -180.0..180.0) throw Unread("a central meridian is in degrees")
            return at(Gauss(meridian, if (system == "gauss6" && (meridian - 3) % 6 == 0.0) 6 else if (meridian % 3 == 0.0) 3 else 0))
        }
        return when {
            zone != null && zone in 13..23 && system != "gauss3" -> at(Gauss(zone * 6.0 - 3, 6))
            zone != null && zone in 25..45 && (system == "gauss3" || (system == null && zone < 43)) -> at(Gauss(zone * 3.0, 3))
            zone != null && system != null -> throw Unread("there is no such zone $zone: three-degree zones are 25 to 45 in China, six-degree ones 13 to 23")
            else -> throw Unread("metres need their zone: ask whether they are in a three-degree, a six-degree or a UTM zone and which, or for the central meridian")
        }
    }
}
