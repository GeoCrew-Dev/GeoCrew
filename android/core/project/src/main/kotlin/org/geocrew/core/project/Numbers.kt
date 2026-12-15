package org.geocrew.core.project

/**
 * Numbers as people type them on a phone. A Chinese keyboard gives full-width
 * digits and marks (１２３．５), an ideographic full stop for the decimal point
 * (114。3) and full-width signs (－5), none of which Kotlin reads as a number.
 */
object Numbers {
    /**
     * [text] trimmed, with full-width digits, letters, signs and marks made
     * plain, and the ideographic and full-width full stops read as the decimal
     * point. A comma, full-width or plain, stays a comma: 1，500 may be a
     * thousand and a half, and is better refused than read as 1.5.
     */
    fun plain(text: String): String = buildString(text.length) {
        for (c in text) {
            append(
                when (c) {
                    '。', '｡', '．' -> '.'
                    '－', '−', '﹣' -> '-'
                    '＋', '﹢' -> '+'
                    '　' -> ' '
                    in '！'..'～' -> c - FULL_WIDTH
                    else -> c
                },
            )
        }
    }.trim()

    /**
     * The finite number [text] says, typed either way; null for anything
     * else. Only digits with a sign, a decimal point and an exponent count:
     * Kotlin would read 12D, 1.5f and 0x1p3 as numbers too, and a sample
     * called 12D is no number.
     */
    fun double(text: String): Double? = plain(text).takeIf { DECIMAL.matches(it) }?.toDoubleOrNull()?.takeIf { it.isFinite() }

    /** Whether [text], as it is, is a decimal number: digits with a sign, a decimal point and an exponent, nothing else. */
    fun isDecimal(text: String): Boolean = DECIMAL.matches(text)

    private val DECIMAL = Regex("""[+-]?(\d+(\.\d*)?|\.\d+)([eE][+-]?\d+)?""")

    /**
     * [value] to [digits] significant digits, as people write it: 3.2e-7
     * stays 3.2e-7 and is not rounded to 0, 1234.5678 is 1234.57, trailing
     * zeros go (2.50 is 2.5); plain digits from 1e-4 to below 1e15, an
     * exponent beyond.
     */
    fun significant(value: Double, digits: Int = 6): String {
        require(digits in 1..17) { "1 to 17 digits" }
        if (!value.isFinite()) return value.toString()
        if (value == 0.0) return "0"
        val rounded = java.math.BigDecimal(value).round(java.math.MathContext(digits, java.math.RoundingMode.HALF_EVEN)).stripTrailingZeros()
        val size = kotlin.math.abs(rounded.toDouble())
        if (size >= 1e-4 && size < 1e15) return rounded.toPlainString()
        val unscaled = rounded.unscaledValue().abs().toString()
        val exponent = unscaled.length - 1 - rounded.scale()
        val mantissa = if (unscaled.length == 1) unscaled else unscaled[0] + "." + unscaled.substring(1)
        return (if (rounded.signum() < 0) "-" else "") + mantissa + "e" + exponent
    }

    /** The whole number [text] says, typed either way; null for anything else. */
    fun long(text: String): Long? = plain(text).toLongOrNull()

    /** The whole number [text] says, typed either way, when it fits an Int; null for anything else. */
    fun int(text: String): Int? = plain(text).toIntOrNull()

    // How far the full-width forms of ASCII's ! to ~ (U+FF01 to U+FF5E) are from their plain ones.
    private const val FULL_WIDTH = 0xFEE0
}
