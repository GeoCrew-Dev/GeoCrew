package org.geocrew.core.ai.tools

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.pow

/** A sum that cannot be worked out; [message] says why, for the model to put right or tell the user. */
class BadSum(message: String) : IllegalArgumentException(message)

/**
 * Works out sums, so that no model does (ADR 0011): + - * / ^, brackets, and the functions of [FUNCTIONS]. 5% is 0.05, as people
 * write it in the field; what is left of a division is mod(a, b). Angles are in degrees. Written as on paper too: × ÷ −, full-width digits and signs, and 1,234.5 (not inside a function, where a comma parts two numbers). Decimal arithmetic, so that
 * 0.1 + 0.2 is 0.3; powers that are not whole and functions go through the usual 15 to 16 digits.
 */
object Calculator {
    val FUNCTIONS = listOf("sqrt", "abs", "sin", "cos", "tan", "asin", "acos", "atan", "atan2", "ln", "log10", "exp", "round", "floor", "ceil", "min", "max", "sum", "avg", "mod", "azimuth")

    /** What [sum] comes to, to 12 digits, with no zeros at the end: 0.3, 1200, 1.5E+20. */
    fun work(sum: String): String = shown(value(sum))

    fun value(sum: String): BigDecimal {
        if (sum.length > MOST) throw BadSum("too long: at most $MOST characters")
        val r = Reader(plain(sum))
        val v = r.sum(0)
        r.end()
        return v
    }

    /** [value] as it is said: to 12 significant digits. */
    fun shown(value: BigDecimal): String {
        val v = value.round(MathContext(12, RoundingMode.HALF_UP)).stripTrailingZeros()
        if (v.signum() == 0) return "0"
        return if (v.precision() - v.scale() in -5..15) v.toPlainString() else v.toString()
    }

    private fun plain(sum: String): String = buildString {
        for (c in sum) append(when (c) { in '！'..'～' -> (c.code - 0xFEE0).toChar(); '×' -> '*'; '÷' -> '/'; '−', '–' -> '-'; '，' -> ','; '\u3000' -> ' '; else -> c })
    }

    private val EXACT = MathContext.DECIMAL128
    private const val MOST = 500
    private const val DEEPEST = 60

    private class Reader(val s: String) {
        var at = 0

        // How many functions' brackets it is in: there a comma parts two numbers, max(100,200), and none has one in it.
        var calls = 0

        fun skip() { while (at < s.length && s[at].isWhitespace()) at++ }
        fun next(): Char? { skip(); return s.getOrNull(at) }
        fun take(c: Char): Boolean = (next() == c).also { if (it) at++ }
        fun end() { next()?.let { throw BadSum("did not expect \"${s.substring(at).take(12)}\"") } }

        fun sum(depth: Int): BigDecimal {
            if (depth > DEEPEST) throw BadSum("too many brackets in brackets")
            var v = product(depth)
            while (true) v = if (take('+')) v.add(product(depth), EXACT) else if (take('-')) v.subtract(product(depth), EXACT) else return v
        }

        fun product(depth: Int): BigDecimal {
            var v = signed(depth)
            while (true) {
                v = when {
                    take('*') -> v.multiply(signed(depth), EXACT)
                    take('/') -> v.divide(divisor(depth), EXACT)
                    else -> return v
                }
            }
        }

        fun divisor(depth: Int): BigDecimal = signed(depth).also { if (it.signum() == 0) throw BadSum("division by zero") }

        // -2^2 is -4, and 2^-1 a half, as on paper.
        fun signed(depth: Int): BigDecimal = if (take('-')) signed(depth + 1).negate() else if (take('+')) signed(depth + 1) else power(depth)

        fun power(depth: Int): BigDecimal {
            if (depth > DEEPEST) throw BadSum("too many signs")
            val base = one(depth)
            skip()
            if (s.startsWith("**", at)) at++ else if (s.getOrNull(at) != '^') return base
            at++
            val to = signed(depth + 1)
            val whole = runCatching { to.intValueExact() }.getOrNull()
            if (whole != null && abs(whole) <= 999) {
                if (whole < 0 && base.signum() == 0) throw BadSum("division by zero")
                return base.pow(whole, EXACT)
            }
            return real(base.toDouble().pow(to.toDouble()), "a power")
        }

        fun one(depth: Int): BigDecimal {
            var v = bare(depth)
            while (take('%')) v = v.movePointLeft(2)
            return v
        }

        fun bare(depth: Int): BigDecimal {
            if (take('(')) return sum(depth + 1).also { if (!take(')')) throw BadSum("a bracket is left open") }
            val c = next() ?: throw BadSum("the sum stops before its end")
            if (c.isDigit() || c == '.') return number()
            if (c == 'π') { at++; return PI }
            if (c.isLetter()) {
                val from = at
                while (at < s.length && (s[at].isLetterOrDigit() || s[at] == '_')) at++
                val name = s.substring(from, at).lowercase()
                if (name == "pi") return PI
                if (name !in FUNCTIONS) throw BadSum("there is no function \"$name\"; there are ${FUNCTIONS.joinToString()}")
                if (!take('(')) throw BadSum("$name needs a bracket after it")
                val args = ArrayList<BigDecimal>()
                calls++
                do args += sum(depth + 1) while (take(','))
                calls--
                if (!take(')')) throw BadSum("a bracket is left open")
                return function(name, args)
            }
            throw BadSum("did not expect \"$c\"")
        }

        // 1,234.5 has commas between thousands, outside functions.
        fun number(): BigDecimal {
            val m = (if (calls == 0) NUMBER else PLAIN_NUMBER).matchAt(s, at) ?: throw BadSum("not a number at \"${s.substring(at).take(12)}\"")
            at = m.range.last + 1
            return (m.value.replace(",", "").toBigDecimalOrNull() ?: throw BadSum("not a number at \"${m.value}\"")).also { if (abs(it.scale()) > 400) throw BadSum("too great or too small a number") }
        }

        fun function(name: String, a: List<BigDecimal>): BigDecimal {
            fun count(n: IntRange) { if (a.size !in n) throw BadSum("$name takes ${if (n.first == n.last) n.first else "${n.first} or ${n.last}"} numbers, not ${a.size}") }
            fun of(f: (Double) -> Double): BigDecimal { count(1..1); return real(f(a[0].toDouble()), name) }
            return when (name) {
                "abs" -> { count(1..1); a[0].abs() }
                "sqrt" -> { count(1..1); if (a[0].signum() < 0) throw BadSum("sqrt of a number below 0"); a[0].sqrt(EXACT) }
                // Exactly 0, 0.5 and 1 where they are, not 6E-17.
                "sin" -> of { neat(StrictMath.sin(Math.toRadians(it))) }
                "cos" -> of { neat(StrictMath.cos(Math.toRadians(it))) }
                "tan" -> of { if (abs(it % 180) == 90.0) throw BadSum("tan of ${shown(a[0])}° has no value"); neat(StrictMath.tan(Math.toRadians(it))) }
                "asin" -> of { neat(Math.toDegrees(StrictMath.asin(it))) }
                "acos" -> of { neat(Math.toDegrees(StrictMath.acos(it))) }
                "atan" -> of { neat(Math.toDegrees(StrictMath.atan(it))) }
                "atan2" -> { count(2..2); real(neat(Math.toDegrees(StrictMath.atan2(a[0].toDouble(), a[1].toDouble()))), name) }
                // The bearing from north, clockwise, to a place that far east and north.
                "azimuth" -> {
                    count(2..2)
                    if (a.all { it.signum() == 0 }) throw BadSum("azimuth to the same place has no value")
                    real(neat(Math.toDegrees(StrictMath.atan2(a[0].toDouble(), a[1].toDouble()))).let { if (it < 0) it + 360 else it }, name)
                }
                "mod" -> { count(2..2); if (a[1].signum() == 0) throw BadSum("division by zero"); a[0].remainder(a[1], EXACT) }
                "ln" -> of { StrictMath.log(it) }
                "log10" -> of { StrictMath.log10(it) }
                "exp" -> of { StrictMath.exp(it) }
                "round" -> { count(1..2); a[0].setScale(a.getOrNull(1)?.let(::places) ?: 0, RoundingMode.HALF_UP) }
                "floor" -> { count(1..1); a[0].setScale(0, RoundingMode.FLOOR) }
                "ceil" -> { count(1..1); a[0].setScale(0, RoundingMode.CEILING) }
                "min" -> a.min()
                "max" -> a.max()
                "sum" -> a.fold(BigDecimal.ZERO) { x, y -> x.add(y, EXACT) }
                else -> a.fold(BigDecimal.ZERO) { x, y -> x.add(y, EXACT) }.divide(a.size.toBigDecimal(), EXACT)
            }
        }

        fun places(n: BigDecimal): Int = runCatching { n.intValueExact() }.getOrNull()?.takeIf { it in -12..12 } ?: throw BadSum("round takes 0 to 12 decimals")

        // A result a hair's breadth from one with 13 decimals is that one: sin(30) is 0.5.
        fun neat(v: Double): Double = if (abs(v) < 1e6) Math.rint(v * 1e13).let { if (abs(it / 1e13 - v) < 4e-16 * maxOf(1.0, abs(v))) it / 1e13 else v } else v

        fun real(v: Double, what: String): BigDecimal = if (v.isFinite()) v.toBigDecimal() else throw BadSum("$what of that has no value")
    }

    private val PI = Math.PI.toBigDecimal()
    private val NUMBER = Regex("""(?=[.\d])(\d{1,3}(,\d{3})+(?!\d)|\d+)?(\.\d+)?([eE][+-]?\d{1,3})?""")
    private val PLAIN_NUMBER = Regex("""(?=[.\d])(\d+)?(\.\d+)?([eE][+-]?\d{1,3})?""")
}
