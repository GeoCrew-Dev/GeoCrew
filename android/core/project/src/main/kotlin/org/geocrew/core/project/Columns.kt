package org.geocrew.core.project

import org.geocrew.core.edit.FieldType

/**
 * What a column of a file that has only texts (a KML's values) holds: numbers
 * when each of its values is one and is as good as one, so that it can be
 * sorted, compared and coloured by size; text otherwise. A number that is a
 * name stays text, or part of it would be lost: one with zeros before it
 * (007), one of more than [LONGEST] digits (a phone's, an account's), and one
 * whose last zero counts, as the tenth bed of section 12 is 12.10 and the
 * first 12.1. That is told by some having more decimals than others: 12.50
 * and 3.25 are a laboratory's numbers.
 */
object Columns {
    /** The type of a column of [values], blanks left out: INTEGER, INTEGER64, REAL or STRING; STRING too when it has none. */
    fun typeOf(values: Iterable<String>): FieldType {
        var some = false
        var whole = true
        var wide = false
        val decimals = HashSet<Int>()
        var zeroLast = false
        for (value in values) {
            val text = value.trim()
            if (text.isEmpty()) continue
            some = true
            val number = NUMBER.matchEntire(text) ?: return FieldType.STRING
            val (digits, fraction, exponent) = number.destructured
            if (digits.length > LONGEST) return FieldType.STRING
            // 12E3 is as likely a sample's number; 1.2E-4 is how software writes a small one.
            if (exponent.isNotEmpty() && (fraction.isEmpty() || text.toDoubleOrNull()?.isFinite() != true)) return FieldType.STRING
            if (fraction.isNotEmpty() && exponent.isEmpty()) {
                decimals += fraction.length
                // 5.0 is how programs write a whole number.
                if (fraction.length > 2 && fraction.endsWith('0')) zeroLast = true
            }
            if (fraction.isNotEmpty()) whole = false else if (text.toLong() !in Int.MIN_VALUE..Int.MAX_VALUE) wide = true
        }
        return if (!some || zeroLast && decimals.size > 1) FieldType.STRING else if (!whole) FieldType.REAL else if (wide) FieldType.INTEGER64 else FieldType.INTEGER
    }

    /** The most digits before the decimal point a number has here: a mobile phone's in China has 11. */
    const val LONGEST = 10

    private val NUMBER = Regex("""-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d{1,3})?""")
}
