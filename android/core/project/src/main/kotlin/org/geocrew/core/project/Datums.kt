package org.geocrew.core.project

/**
 * The datums PROJ's database can take to CGCS2000 or WGS 84 over most of
 * China only by estimate: Xian 1980, Beijing 1954 and New Beijing (the
 * backlog's datum item). A CRS is known by its name as PROJ gives it, which
 * starts with its datum's.
 */
object Datums {
    private val ROUGH = listOf("New Beijing", "Beijing 1954", "Xian 1980")

    /** The rough datum a CRS named [name] is on, or null for any other; ArcGIS writes GCS_Beijing_1954 and Xian_1980_3_Degree_GK_CM_117E. */
    fun rough(name: String?): String? = name?.let(::plain)?.let { n -> ROUGH.firstOrNull { n.startsWith(it, ignoreCase = true) } }

    private fun plain(name: String) = name.replace('_', ' ').trim().let { if (it.startsWith("GCS ", ignoreCase = true)) it.drop(4) else it }

    /**
     * Whether going from a CRS named [from] to one named [to] is only an
     * estimate: one of them is on a rough datum and the other is not on the
     * same one. Between two CRSs of one datum (Xian 1980 longitude and
     * latitude to a Xian 1980 Gauss-Kruger zone) it is exact.
     */
    fun estimate(from: String?, to: String?): Boolean {
        val a = rough(from)
        val b = rough(to)
        return (a != null || b != null) && a != b
    }

    /**
     * Whether to go from a CRS named [from] to one named [to] by way of WGS 84: they are on two datums, neither of
     * them WGS 84. PROJ's database has the shifts of nearly every datum to WGS 84 (Hong Kong 1980's 300 m, VN-2000's
     * 225 m) but few between any other two, next to none to CGCS2000, and PROJ then leaves them out without a word.
     * The projections in metres that tools make for themselves, on no datum by name, count as WGS 84 this way, so
     * that two layers come together in them. For Beijing 1954 it has them for a few places only ([Beijing54]), and
     * there they are used: what else is drawn on the map by way of WGS 84, imagery on Beijing 1954 too, lies so.
     * It has none for Xian 1980 and New Beijing, which stay as they were with CGCS2000 and each other.
     */
    fun byWgs84(from: String?, to: String?): Boolean {
        if (from == null || to == null) return false
        if (Beijing54.on(from) != Beijing54.on(to)) return !datum(if (Beijing54.on(from)) to else from).startsWith("WGS 84", ignoreCase = true)
        if (rough(from) != null && rough(to) != null) return false
        val a = datum(from)
        val b = datum(to)
        if ((rough(from) != null || rough(to) != null) && CGCS[0] in listOf(a, b)) return false
        // "Hong Kong 1980 Grid System" is on Hong Kong 1980.
        return !a.startsWith(b, ignoreCase = true) && !b.startsWith(a, ignoreCase = true) && listOf(a, b).none { it.startsWith("WGS 84", ignoreCase = true) }
    }

    /** Whether a CRS named [name] is as good as on WGS 84: on it, on CGCS2000, or on no datum by name, as the tools' own projections are ("unknown"). */
    fun asWgs84(name: String?): Boolean = name == null || name == "unknown" || datum(name).let { it == CGCS[0] || it.startsWith("WGS 84", ignoreCase = true) }

    /** What stands for the datum in a CRS's name: what is before the slash, and one name for CGCS2000. */
    private fun datum(name: String): String {
        val before = plain(name).substringBefore(" / ")
        return if (CGCS.any { before.startsWith(it, ignoreCase = true) }) CGCS[0] else before
    }

    private val CGCS = listOf("CGCS2000", "China Geodetic Coordinate System 2000", "China 2000")
}

/**
 * CRSs that carry their own way to WGS 84 in their text: the seven (or three)
 * parameters of a TOWGS84, as [SevenParameters.wkt] and MapInfo's files write
 * them. PROJ uses them only on the way to WGS 84 itself; to any other datum,
 * CGCS2000 too, it leaves them out without a word, a hundred metres off.
 */
object OwnShifts {
    private val hub = Regex("""TARGETCRS\s*\[""", RegexOption.IGNORE_CASE)
    private val wgs84 = Regex("""(GEOGCRS|GEODCRS|BASEGEOGCRS)\s*\[\s*"WGS\s?_?(19)?84"""", RegexOption.IGNORE_CASE)

    /** Whether [srs] (WKT 1 or 2, or a PROJ string) says how to come from it to WGS 84. */
    fun has(srs: String): Boolean {
        if (srs.contains("+towgs84=", ignoreCase = true) || Regex("""TOWGS84\s*\[""", RegexOption.IGNORE_CASE).containsMatchIn(srs)) return true
        if (!srs.trimStart().startsWith("BOUNDCRS", ignoreCase = true)) return false
        val at = hub.findAll(srs).lastOrNull() ?: return false
        return wgs84.find(srs, at.range.last)?.let { it.range.first <= at.range.last + 40 } == true
    }

    /** Whether to go from [from] to [to] by way of WGS 84: one has its own shifts and the other has none. Two that both have them PROJ takes right. */
    fun byWgs84(from: String, to: String): Boolean = has(from) != has(to)
}
