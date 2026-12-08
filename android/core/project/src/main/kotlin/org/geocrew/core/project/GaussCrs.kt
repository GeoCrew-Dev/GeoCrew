package org.geocrew.core.project

import java.math.BigDecimal

/**
 * A Gauss-Krüger (transverse Mercator) projection on CGCS2000 with a central
 * meridian of its own, for a local system. Written as WKT2 on EPSG:4490, as
 * the CGCS2000 zones (EPSG:4491 to 4554) are, and named, so GDAL, QGIS and
 * this app all know its datum; easting first, as the app writes coordinates.
 */
object GaussCrs {
    /** The false easting of China's Gauss-Krüger zones, without the zone number in front. */
    const val EASTING = 500000.0

    /** The projection with central meridian [meridian] in degrees, [falseEasting] and [falseNorthing] in metres, and [scale] on the meridian. */
    fun wkt(meridian: Double, falseEasting: Double = EASTING, falseNorthing: Double = 0.0, scale: Double = 1.0): String {
        val cm = if (meridian >= 0) "${plain(meridian)}E" else "${plain(-meridian)}W"
        val unusual = listOfNotNull(
            "k=${plain(scale)}".takeIf { scale != 1.0 },
            "x0=${plain(falseEasting)}".takeIf { falseEasting != EASTING },
            "y0=${plain(falseNorthing)}".takeIf { falseNorthing != 0.0 },
        )
        val name = "CGCS2000 / Gauss-Kruger CM $cm" + if (unusual.isEmpty()) "" else " (${unusual.joinToString(", ")})"
        val degree = """ANGLEUNIT["degree",0.0174532925199433]"""
        val metre = """LENGTHUNIT["metre",1]"""
        return """PROJCRS["$name",""" +
            """BASEGEOGCRS["China Geodetic Coordinate System 2000",""" +
            """DATUM["China 2000",ELLIPSOID["CGCS2000",6378137,298.257222101,$metre]],""" +
            """PRIMEM["Greenwich",0,$degree],ID["EPSG",4490]],""" +
            """CONVERSION["Gauss-Kruger CM $cm",METHOD["Transverse Mercator",ID["EPSG",9807]],""" +
            """PARAMETER["Latitude of natural origin",0,$degree,ID["EPSG",8801]],""" +
            """PARAMETER["Longitude of natural origin",${plain(meridian)},$degree,ID["EPSG",8802]],""" +
            """PARAMETER["Scale factor at natural origin",${plain(scale)},SCALEUNIT["unity",1],ID["EPSG",8805]],""" +
            """PARAMETER["False easting",${plain(falseEasting)},$metre,ID["EPSG",8806]],""" +
            """PARAMETER["False northing",${plain(falseNorthing)},$metre,ID["EPSG",8807]]],""" +
            """CS[Cartesian,2],AXIS["easting (E)",east,ORDER[1],$metre],AXIS["northing (N)",north,ORDER[2],$metre]]"""
    }

    private fun plain(x: Double): String = BigDecimal.valueOf(x).stripTrailingZeros().toPlainString()
}
