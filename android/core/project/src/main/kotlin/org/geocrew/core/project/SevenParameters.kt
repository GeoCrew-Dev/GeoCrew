package org.geocrew.core.project

import java.math.BigDecimal

/**
 * The seven parameters of a place, from an old datum to CGCS2000 or WGS 84,
 * which are taken for one (they are centimetres apart): shifts [dx], [dy] and
 * [dz] in metres, turns [rx], [ry] and [rz] in seconds of arc, and scale [ds]
 * in parts per million. The turns are as the Bursa-Wolf model has them (EPSG
 * calls it position vector), the usual one in China: a turn takes the place
 * round the axes, not the axes round the place.
 */
data class SevenParameters(val dx: Double, val dy: Double, val dz: Double, val rx: Double, val ry: Double, val rz: Double, val ds: Double) {
    /** The old datums they are given for, with their ellipsoids. */
    enum class Datum(val named: String, internal val ellipsoid: String) {
        XIAN_1980("Xian 1980", """SPHEROID["IAG 1975",6378140,298.257]"""),
        BEIJING_1954("Beijing 1954", """SPHEROID["Krassowsky 1940",6378245,298.3]"""),
    }

    /** Whether they can be a place's: what is farther off is a slip, such as a scale written as 1.0000042 or a turn in degrees of a circle. */
    val plausible: Boolean
        get() = listOf(dx, dy, dz).all { it in -MOST_SHIFT..MOST_SHIFT } && listOf(rx, ry, rz).all { it in -MOST_TURN..MOST_TURN } && ds in -MOST_SCALE..MOST_SCALE

    /**
     * Longitude and latitude on [datum] with these parameters, as WKT that
     * GDAL, QGIS and GeoPackage take (WKT 1, whose TOWGS84 they are); with a
     * [meridian] in degrees, the Gauss-Krüger projection on it, eastings
     * [falseEasting] at the meridian. Its name says the shifts, so that two
     * places' are not taken for one, and does not begin as the datum's own
     * CRSs do, which convert only by estimate ([Datums]).
     */
    fun wkt(datum: Datum, meridian: Double? = null, falseEasting: Double = GaussCrs.EASTING): String {
        val which = "7-parameter ${datum.named}"
        val shifts = "(dx=${plain(dx)}, dy=${plain(dy)}, dz=${plain(dz)})"
        val seven = listOf(dx, dy, dz, rx, ry, rz, ds).joinToString(",", transform = ::plain)
        fun geographic(name: String) = """GEOGCS["$name",DATUM["${which.replace(' ', '_')}",${datum.ellipsoid},TOWGS84[$seven]],PRIMEM["Greenwich",0],UNIT["degree",0.0174532925199433]]"""
        if (meridian == null) return geographic("$which $shifts")
        val cm = if (meridian >= 0) "${plain(meridian)}E" else "${plain(-meridian)}W"
        val east = if (falseEasting == GaussCrs.EASTING) "" else ", x0=${plain(falseEasting)}"
        return """PROJCS["$which / Gauss-Kruger CM $cm ${shifts.dropLast(1)}$east)",${geographic(which)},PROJECTION["Transverse_Mercator"],""" +
            """PARAMETER["latitude_of_origin",0],PARAMETER["central_meridian",${plain(meridian)}],PARAMETER["scale_factor",1],""" +
            """PARAMETER["false_easting",${plain(falseEasting)}],PARAMETER["false_northing",0],UNIT["metre",1],AXIS["Easting",EAST],AXIS["Northing",NORTH]]"""
    }

    companion object {
        /** The farthest shift in metres, the biggest turn in seconds and the biggest scale in parts per million that [plausible] takes. */
        const val MOST_SHIFT = 5000.0
        const val MOST_TURN = 60.0
        const val MOST_SCALE = 100.0

        private fun plain(x: Double): String = BigDecimal.valueOf(x).stripTrailingZeros().toPlainString()
    }
}
