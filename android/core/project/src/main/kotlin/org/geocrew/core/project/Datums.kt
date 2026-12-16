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
