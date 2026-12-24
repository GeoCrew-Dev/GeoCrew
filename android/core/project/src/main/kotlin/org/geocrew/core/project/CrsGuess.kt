package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.cos

/**
 * Which coordinate systems the coordinates of a file that does not say its
 * own may be in, told by how big they are, for China's. What they cannot
 * tell is left open: they are nearly alike on every datum ([Datum]), and an
 * easting without a zone's number ([Kind.UNZONED]) says nothing of its
 * meridian.
 */
data class CrsGuess(
    val kind: Kind,
    /** Whether the file has the northing (or latitude) where others have the easting. */
    val swapped: Boolean = false,
    /** For [Kind.ZONED]: the zone's number in front of the eastings, and how many degrees wide it is. */
    val zone: Int = 0,
    val width: Int = 0,
    /** Whether the zones are the six degree ones for sure: so far from its meridian no three degree zone goes. */
    val wide: Boolean = false,
    /** Whether it may as well be Web Mercator, whose eastings look like those of zones 13 to 15. */
    val mercatorToo: Boolean = false,
) {
    enum class Kind {
        /** Longitude and latitude. */
        DEGREES,

        /** Gauss-Krüger with the zone's number in front of the easting: 36 500 000. */
        ZONED,

        /** Gauss-Krüger, or UTM, with none: 500 000. */
        UNZONED,

        /** Web Mercator, as online maps have it. */
        MERCATOR,

        /** None of these: a site's own grid, a drawing, another country's. */
        UNKNOWN,
    }

    enum class Datum { CHINA_2000, XIAN_80, BEIJING_54, WGS_84 }

    /** The datums to choose from: without WGS 84 where nobody has it so. */
    val datums: List<Datum> get() = when (kind) {
        Kind.DEGREES, Kind.UNZONED -> Datum.entries
        Kind.ZONED -> Datum.entries - Datum.WGS_84
        Kind.MERCATOR, Kind.UNKNOWN -> emptyList()
    }

    /** The central meridian of a [Kind.ZONED] one. */
    val meridian: Int get() = if (width == 3) zone * 3 else zone * 6 - 3

    /** The central meridians a [Kind.UNZONED] one on [datum] may have, those nearest to longitude [near] first when it is known. */
    fun meridians(datum: Datum?, near: Double?): List<Int> {
        if (kind != Kind.UNZONED) return emptyList()
        val all = MERIDIANS.filter { !wide && datum != Datum.WGS_84 || it % 6 == 3 }
        return if (near == null) all else all.sortedBy { abs(it - near) }
    }

    /** The CRS of this on [datum], and for a [Kind.UNZONED] one with central meridian [meridian]; null when there is none such. */
    fun srs(datum: Datum?, meridian: Int? = null): String? {
        val code = when (kind) {
            Kind.MERCATOR -> 3857
            Kind.UNKNOWN -> return null
            Kind.DEGREES -> when (datum) { Datum.CHINA_2000 -> 4490; Datum.XIAN_80 -> 4610; Datum.BEIJING_54 -> 4214; Datum.WGS_84 -> 4326; null -> return null }
            Kind.ZONED -> when (datum) {
                Datum.CHINA_2000 -> if (width == 3) 4513 + zone - 25 else 4491 + zone - 13
                Datum.XIAN_80 -> if (width == 3) 2349 + zone - 25 else 2327 + zone - 13
                Datum.BEIJING_54 -> if (width == 3) 2401 + zone - 25 else 21413 + zone - 13
                Datum.WGS_84, null -> return null
            }
            Kind.UNZONED -> {
                val step = (meridian?.takeIf { it in MERIDIANS } ?: return null) / 3 - 25
                when (datum) {
                    Datum.CHINA_2000 -> 4534 + step
                    Datum.XIAN_80 -> 2370 + step
                    Datum.BEIJING_54 -> 2422 + step
                    // UTM's zones are six degrees wide: 43 has meridian 75.
                    Datum.WGS_84 -> if (meridian % 6 == 3) 32643 + step / 2 else return null
                    null -> return null
                }
            }
        }
        return "EPSG:$code"
    }

    companion object {
        /** From Kashgar's to Heilongjiang's. */
        private val MERIDIANS = 75..135 step 3

        /**
         * What coordinates like ([x], [y]), as the file has them, may be in: those
         * in the middle of the file's, which a few strayed ones do not move.
         */
        fun of(x: Double, y: Double): CrsGuess {
            val asIs = looks(x, y)
            // Latitudes of 73 and more are the Arctic Ocean's there, and the other way round Xinjiang's.
            val arctic = asIs.kind == Kind.DEGREES && x in 34.0..50.0 && y in 73.0..90.0
            if (asIs.kind != Kind.UNKNOWN && !arctic) return asIs
            val turned = looks(y, x)
            return if (turned.kind == Kind.UNKNOWN) asIs else turned.copy(swapped = true)
        }

        private fun looks(x: Double, y: Double): CrsGuess {
            if (!x.isFinite() || !y.isFinite()) return CrsGuess(Kind.UNKNOWN)
            if (abs(x) <= 180 && abs(y) <= 90) return CrsGuess(Kind.DEGREES)
            val northing = y in NORTHINGS
            if (northing && x in EASTINGS) return CrsGuess(Kind.UNZONED, wide = wide(x, y))
            val zone = (x / ZONE).toInt()
            val mercator = x in MERCATOR_X && y in MERCATOR_Y
            if (northing && x - zone * ZONE in EASTINGS && (zone in 13..23 || zone in 25..45)) {
                return CrsGuess(Kind.ZONED, zone = zone, width = if (zone < 24) 6 else 3, mercatorToo = mercator)
            }
            return CrsGuess(if (mercator) Kind.MERCATOR else Kind.UNKNOWN)
        }

        // Three degree zones go a degree and a half from their meridian, and a little over: more than two is another's.
        private fun wide(x: Double, y: Double): Boolean = abs(x - 500_000) / (METRES_A_DEGREE * cos(Math.toRadians(y / METRES_A_DEGREE))) > 2

        private const val ZONE = 1_000_000.0
        private const val METRES_A_DEGREE = 111_000.0
        private val EASTINGS = 100_000.0..900_000.0

        // Of latitudes 3 to 55, and longitudes 73 to 136.
        private val NORTHINGS = 330_000.0..6_110_000.0
        private val MERCATOR_X = 8_120_000.0..15_140_000.0
        private val MERCATOR_Y = 330_000.0..7_370_000.0
    }
}
