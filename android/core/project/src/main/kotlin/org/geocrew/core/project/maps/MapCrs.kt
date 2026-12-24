package org.geocrew.core.project.maps

import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.atanh
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * A coordinate system map services cut their tiles in, that this app can turn
 * into the map's own: longitude and latitude (WGS 84, CGCS2000), Web Mercator,
 * and the transverse Mercator zones of CGCS2000 and of UTM. WGS 84 and
 * CGCS2000 are taken for one datum here, being centimetres apart.
 */
class MapCrs private constructor(
    /** AUTHORITY:CODE. */
    val code: String,
    val geographic: Boolean,
    /** Whether the system itself puts north (latitude, northing) first, as WMTS and WMS 1.3.0 then do. */
    val northFirst: Boolean,
    /** Its central meridian, for a zone. */
    val meridian: Double?,
    private val zone: Zone?,
) {
    private class Zone(val falseEasting: Double, val falseNorthing: Double, val scale: Double, val flattening: Double)

    /** How many metres one of its units is, as WMTS reckons scales. */
    val metresPerUnit: Double get() = if (geographic) RADIUS * PI / 180 else 1.0

    /** Where [longitude], [latitude] (degrees) is: east first, then north; into [out]. */
    fun of(longitude: Double, latitude: Double, out: DoubleArray) {
        when {
            geographic -> {
                out[0] = longitude
                out[1] = latitude
            }
            zone == null -> {
                out[0] = RADIUS * longitude * PI / 180
                out[1] = RADIUS * ln(tan(PI / 4 + latitude * PI / 360))
            }
            else -> transverse(longitude, latitude, zone, out)
        }
    }

    // The transverse Mercator projection by Krüger's series in the third flattening, to the fourth power: good to a millimetre
    // or better anywhere near its meridian.
    private fun transverse(longitude: Double, latitude: Double, zone: Zone, out: DoubleArray) {
        val n = zone.flattening / (2 - zone.flattening)
        val n2 = n * n
        val n3 = n2 * n
        val n4 = n3 * n
        val a = RADIUS / (1 + n) * (1 + n2 / 4 + n4 / 64)
        val series = doubleArrayOf(
            n / 2 - 2 * n2 / 3 + 5 * n3 / 16 + 41 * n4 / 180,
            13 * n2 / 48 - 3 * n3 / 5 + 557 * n4 / 1440,
            61 * n3 / 240 - 103 * n4 / 140,
            49561 * n4 / 161280,
        )
        val phi = latitude * PI / 180
        // Taken the short way round, so that a zone near the date line holds together.
        val lambda = (((longitude - meridian!!) % 360 + 540) % 360 - 180) * PI / 180
        val e = 2 * sqrt(n) / (1 + n)
        val t = sinh(asinh(tan(phi)) - e * atanh(e * sin(phi)))
        val xi = atan2(t, cos(lambda))
        val eta = asinh(sin(lambda) / sqrt(t * t + cos(lambda) * cos(lambda)))
        var x = eta
        var y = xi
        for ((i, s) in series.withIndex()) {
            val k = 2.0 * (i + 1)
            x += s * cos(k * xi) * sinh(k * eta)
            y += s * sin(k * xi) * cosh(k * eta)
        }
        out[0] = zone.falseEasting + zone.scale * a * x
        out[1] = zone.falseNorthing + zone.scale * a * y
    }

    override fun equals(other: Any?) = other is MapCrs && other.code == code
    override fun hashCode() = code.hashCode()
    override fun toString() = code

    companion object {
        const val RADIUS = 6_378_137.0
        private const val CGCS2000 = 1 / 298.257222101
        private const val WGS84 = 1 / 298.257223563

        /** The Web Mercator the map itself is in. */
        val MERCATOR = MapCrs("EPSG:3857", geographic = false, northFirst = false, meridian = null, zone = null)

        // The names Web Mercator went by before it had a code of its own, and what ArcGIS calls it.
        private val MERCATORS = setOf(3857, 900913, 3785, 102100, 102113)

        /** The system [name] says, written in any of the ways services do; null for one this app cannot turn into the map's. */
        fun of(name: String): MapCrs? {
            val said = name.trim()
            if (said.endsWith("CRS84", ignoreCase = true) || said.equals("CRS:84", ignoreCase = true)) {
                return MapCrs("CRS:84", geographic = true, northFirst = false, meridian = null, zone = null)
            }
            // EPSG:4490, urn:ogc:def:crs:EPSG::4490, urn:ogc:def:crs:EPSG:6.18.3:4490, http://www.opengis.net/def/crs/EPSG/0/4490, .../epsg.xml#4490.
            if (!said.contains("EPSG", ignoreCase = true) && !said.contains("ESRI", ignoreCase = true) && !said.contains("OSGEO", ignoreCase = true)) return null
            val code = Regex("""[:/#](\d+)$""").find(said)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            fun gauss(meridian: Int, easting: Double) =
                MapCrs("EPSG:$code", geographic = false, northFirst = true, meridian = meridian.toDouble(), zone = Zone(easting, 0.0, 1.0, CGCS2000))
            return when (code) {
                in MERCATORS -> MERCATOR
                4326, 4490 -> MapCrs("EPSG:$code", geographic = true, northFirst = true, meridian = null, zone = null)
                // CGCS2000's Gauss-Krüger zones: six degrees with the zone's number before the easting, and without; three degrees, the same.
                in 4491..4501 -> (code - 4491 + 13).let { gauss(it * 6 - 3, it * 1e6 + 500_000) }
                in 4502..4512 -> gauss(75 + (code - 4502) * 6, 500_000.0)
                in 4513..4533 -> (code - 4513 + 25).let { gauss(it * 3, it * 1e6 + 500_000) }
                in 4534..4554 -> gauss(75 + (code - 4534) * 3, 500_000.0)
                in 32601..32660, in 32701..32760 -> MapCrs(
                    "EPSG:$code", geographic = false, northFirst = false, meridian = (code % 100) * 6.0 - 183,
                    zone = Zone(500_000.0, if (code >= 32700) 1e7 else 0.0, 0.9996, WGS84),
                )
                else -> null
            }
        }

        /** The longitude of Web Mercator's [x], in degrees. */
        fun longitude(x: Double): Double = x / RADIUS * 180 / PI

        /** The latitude of Web Mercator's [y], in degrees. */
        fun latitude(y: Double): Double = atan(sinh(y / RADIUS)) * 180 / PI
    }
}
