package org.geocrew.core.project

/**
 * The datums PROJ's database can take to CGCS2000 or WGS 84 over most of
 * China only by estimate: Xian 1980, Beijing 1954 and New Beijing (the
 * backlog's datum item). A CRS is known by its name as PROJ gives it, which
 * starts with its datum's.
 */
object Datums {
    private val ROUGH = listOf("New Beijing", "Beijing 1954", "Xian 1980")

    /** The rough datum a CRS named [name] is on, or null for any other. */
    fun rough(name: String?): String? = name?.trim()?.let { n -> ROUGH.firstOrNull { n.startsWith(it, ignoreCase = true) } }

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
