package org.geocrew.core.geology

/** Numbers in the order people read them: YP2 before YP10, whatever stands between the digits. */
object NumberOrder : Comparator<String> {
    private val parts = Regex("[0-9]+|[^0-9]+")

    override fun compare(a: String, b: String): Int {
        val (x, y) = parts.findAll(a).map { it.value }.toList() to parts.findAll(b).map { it.value }.toList()
        for ((p, q) in x zip y) {
            val c = if (p[0] in '0'..'9' && q[0] in '0'..'9') p.trimStart('0').let { m -> q.trimStart('0').let { n -> compareValuesBy(m, n, { it.length }, { it }) } } else p.compareTo(q)
            if (c != 0) return c
        }
        return compareValues(x.size, y.size).takeIf { it != 0 } ?: a.compareTo(b)
    }
}
