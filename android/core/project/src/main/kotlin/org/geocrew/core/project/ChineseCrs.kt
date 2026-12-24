package org.geocrew.core.project

/**
 * What China's CRSs are called in Chinese, made from the name PROJ, or a file
 * ArcGIS wrote, gives them: the datum, the width of its zones, the zone and
 * the central meridian. Files and exports keep the English name.
 */
object ChineseCrs {
    private val DATUMS = listOf(
        "CGCS2000" to "国家 2000", "China Geodetic Coordinate System 2000" to "国家 2000", "Xian 1980" to "西安 80", "New Beijing" to "新北京 54", "Beijing 1954" to "北京 54",
    )
    private val GAUSS = Regex("""(?:([36])[ -]degree )?(?:Gauss[- ]Kruger|GK) (?:CM (\d{2,3})E|zone (\d{1,2})N?)""", RegexOption.IGNORE_CASE)

    /** "国家 2000 · 3 度带 · 中央经线 114°E" for "CGCS2000 / 3-degree Gauss-Kruger CM 114E"; null for a CRS that is none of China's, or on another projection. */
    fun of(name: String): String? {
        val plain = name.replace('_', ' ').replace(" / ", " ").trim().let { if (it.startsWith("GCS ", ignoreCase = true)) it.drop(4) else it }
        val (english, chinese) = DATUMS.firstOrNull { plain.startsWith(it.first, ignoreCase = true) } ?: return null
        val rest = plain.drop(english.length)
        if (rest.isEmpty()) return "$chinese 经纬度"
        if (!rest.startsWith(' ')) return null
        val (width, meridian, zone) = GAUSS.matchEntire(rest.trim())?.destructured ?: return null
        val degrees = if (width == "3") 3 else 6
        if (meridian.isNotEmpty()) return "$chinese · $degrees 度带 · 中央经线 $meridian°E"
        // A zone's number says its meridian, and stands before the eastings: 38 500 000.
        val number = zone.toInt()
        return "$chinese · $degrees 度带 · $number 带（中央经线 ${if (degrees == 3) number * 3 else number * 6 - 3}°E）"
    }
}
