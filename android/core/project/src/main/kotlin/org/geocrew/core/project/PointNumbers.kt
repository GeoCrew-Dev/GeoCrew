package org.geocrew.core.project

/** Numbers for field points, D001, D002 and so on (the field-point flow, ADR 0004). */
object PointNumbers {
    /**
     * The number after the highest of [existing] that is [prefix] and digits,
     * as wide as the widest of them and at least three digits.
     */
    fun next(existing: Iterable<String?>, prefix: String = "D"): String {
        val pattern = Regex(Regex.escape(prefix) + "(\\d+)")
        var highest = 0L
        var width = 3
        for (number in existing) {
            val digits = pattern.matchEntire(number ?: continue)?.groupValues?.get(1) ?: continue
            val value = digits.toLongOrNull() ?: continue
            highest = maxOf(highest, value)
            width = maxOf(width, digits.length)
        }
        return prefix + (highest + 1).toString().padStart(width, '0')
    }

    /**
     * The number after the last of [existing] (in the order they were made),
     * in that one's own way: after 24TY-009 comes 24TY-010, after 3 comes 4. Never one that is
     * there already. Without any that ends in digits, [first] and 001.
     */
    fun following(existing: List<String?>, first: String): String {
        val last = existing.asReversed().firstNotNullOfOrNull { NUMBERED.matchEntire(it?.trim() ?: "") } ?: return first + "001"
        val prefix = last.groupValues[1]
        var highest = 0L
        for (e in existing) NUMBERED.matchEntire(e?.trim() ?: "")?.takeIf { it.groupValues[1] == prefix }?.let { highest = maxOf(highest, it.groupValues[2].toLong()) }
        return prefix + (highest + 1).toString().padStart(last.groupValues[2].length, '0')
    }

    // Anything, then the digits it ends in, no more than a number holds.
    private val NUMBERED = Regex("(|.*?[^0-9]|.*?)([0-9]{1,18})", RegexOption.DOT_MATCHES_ALL)
}
