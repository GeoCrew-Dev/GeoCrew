package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * A sum on rasters, pixel by pixel, as people write one: (A - B) * 0.3048,
 * if(A > 30, 1, 0), min(A, B). A, B, C are the rasters, in either case; + - *
 * / ^ and %, comparisons (1 when they hold, else 0; = and == alike, <> and !=),
 * and, or, not, and the functions of [FUNCTIONS]. Angles are in degrees, as
 * slopes and aspects are. A pixel without data makes a result without data,
 * but where nodata(A) asks for it or fill(A, 0) puts a number there; so does a
 * division by nothing. Digits, brackets, commas and signs typed full width, as
 * a Chinese keyboard gives them, count as the plain ones.
 */
class RasterFormula(text: String) {
    /** A formula that cannot be read: [why], and [what] stands where it goes wrong ("" at its end). */
    class Bad(val why: Why, val what: String) : Exception("$why: $what")

    enum class Why { EMPTY, UNKNOWN_NAME, UNEXPECTED, ARGUMENTS }

    private fun interface Node {
        fun at(v: DoubleArray): Double
    }

    private val tokens: List<String>
    private var next = 0
    private val asked = java.util.TreeSet<Int>()
    private val root: Node

    /** Which rasters it takes: 0 for A, 1 for B, 2 for C. */
    val rasters: Set<Int> get() = asked

    init {
        val plain = text.map { if (it in '\uFF01'..'\uFF5E') it - 0xFEE0 else if (it == '\u3000' || it == '\u00A0') ' ' else if (it == '×') '*' else if (it == '÷') '/' else if (it == '\u2212') '-' else if (it == '≤') '\u0001' else if (it == '≥') '\u0002' else if (it == '≠') '\u0003' else it }
            .joinToString("").replace("\u0001", "<=").replace("\u0002", ">=").replace("\u0003", "!=")
        tokens = TOKEN.findAll(plain).map { it.value.trim() }.filter { it.isNotEmpty() }.toList()
        if (tokens.isEmpty()) throw Bad(Why.EMPTY, "")
        root = either()
        if (next < tokens.size) throw Bad(Why.UNEXPECTED, tokens[next])
    }

    /** Its value where the rasters have [values], in their order; NaN stands for no data, both ways. */
    fun at(values: DoubleArray): Double = root.at(values).let { if (it.isInfinite()) Double.NaN else it }

    private fun peek(): String? = tokens.getOrNull(next)?.lowercase()

    private fun take(vararg any: String): String? = peek()?.takeIf { it in any }?.also { next++ }

    private fun need(token: String) {
        if (take(token) == null) throw Bad(Why.UNEXPECTED, tokens.getOrNull(next).orEmpty())
    }

    private fun either(): Node {
        var a = both()
        while (take("or", "||") != null) {
            val l = a
            val r = both()
            a = Node { v -> truth(l.at(v), r.at(v)) { x, y -> x || y } }
        }
        return a
    }

    private fun both(): Node {
        var a = negated()
        while (take("and", "&&") != null) {
            val l = a
            val r = negated()
            a = Node { v -> truth(l.at(v), r.at(v)) { x, y -> x && y } }
        }
        return a
    }

    private fun negated(): Node {
        if (take("not", "!") == null) return compared()
        val a = negated()
        return Node { v -> a.at(v).let { if (it.isNaN()) it else if (it == 0.0) 1.0 else 0.0 } }
    }

    private fun compared(): Node {
        var a = sum()
        while (true) {
            val sign = take("<=", ">=", "<>", "!=", "==", "=", "<", ">") ?: return a
            val l = a
            val r = sum()
            a = Node { v ->
                val x = l.at(v)
                val y = r.at(v)
                if (x.isNaN() || y.isNaN()) Double.NaN
                else if (when (sign) { "<" -> x < y; ">" -> x > y; "<=" -> x <= y; ">=" -> x >= y; "=", "==" -> x == y; else -> x != y }) 1.0 else 0.0
            }
        }
    }

    private fun sum(): Node {
        var a = product()
        while (true) {
            val sign = take("+", "-") ?: return a
            val l = a
            val r = product()
            a = if (sign == "+") Node { v -> l.at(v) + r.at(v) } else Node { v -> l.at(v) - r.at(v) }
        }
    }

    private fun product(): Node {
        var a = signed()
        while (true) {
            val sign = take("*", "/", "%") ?: return a
            val l = a
            val r = signed()
            a = when (sign) {
                "*" -> Node { v -> l.at(v) * r.at(v) }
                "/" -> Node { v -> l.at(v) / r.at(v) }
                else -> Node { v -> l.at(v) % r.at(v) }
            }
        }
    }

    // -2^2 is -4, as on paper.
    private fun signed(): Node {
        if (take("+") != null) return signed()
        if (take("-") == null) return power()
        val a = signed()
        return Node { v -> -a.at(v) }
    }

    private fun power(): Node {
        val a = atom()
        if (take("^", "**") == null) return a
        val r = signed()
        return Node { v -> a.at(v).pow(r.at(v)) }
    }

    private fun atom(): Node {
        val token = tokens.getOrNull(next) ?: throw Bad(Why.UNEXPECTED, "")
        next++
        if (token == "(") return either().also { need(")") }
        if (token[0].isDigit() || token[0] == '.') return token.toDoubleOrNull()?.let { n -> Node { n } } ?: throw Bad(Why.UNEXPECTED, token)
        val name = token.lowercase()
        if (peek() == "(") {
            val function = FUNCTIONS[name] ?: throw Bad(Why.UNKNOWN_NAME, token)
            next++
            val given = ArrayList<Node>()
            if (take(")") == null) {
                do given += either() while (take(",", ";") != null)
                need(")")
            }
            if (given.size !in function) throw Bad(Why.ARGUMENTS, token)
            return call(name, given)
        }
        val raster = NAMES.indexOf(name)
        if (raster >= 0) {
            asked += raster
            return Node { v -> v[raster] }
        }
        if (name == "pi") return Node { Math.PI }
        throw Bad(if (token[0].isLetter()) Why.UNKNOWN_NAME else Why.UNEXPECTED, token)
    }

    private fun call(name: String, given: List<Node>): Node {
        val a = given[0]
        fun one(f: (Double) -> Double) = Node { v -> f(a.at(v)) }
        return when (name) {
            "if" -> {
                val (_, yes, no) = given
                Node { v -> a.at(v).let { if (it.isNaN()) it else if (it != 0.0) yes.at(v) else no.at(v) } }
            }
            "nodata" -> one { if (it.isNaN()) 1.0 else 0.0 }
            "fill" -> Node { v -> a.at(v).let { if (it.isNaN()) given[1].at(v) else it } }
            "min" -> Node { v -> given.fold(Double.POSITIVE_INFINITY) { m, n -> Math.min(m, n.at(v)) } }
            "max" -> Node { v -> given.fold(Double.NEGATIVE_INFINITY) { m, n -> Math.max(m, n.at(v)) } }
            "abs" -> one(::abs)
            "sqrt" -> one(::sqrt)
            "exp" -> one(Math::exp)
            "ln" -> one(::ln)
            "log10" -> one(::log10)
            "floor" -> one(::floor)
            "ceil" -> one(::ceil)
            // Half goes away from nothing, as people round; a number of the decimals asked for.
            "round" -> Node { v ->
                val x = a.at(v)
                val unit = if (given.size > 1) 10.0.pow(given[1].at(v)) else 1.0
                if (x.isNaN()) x else Math.signum(x) * floor(abs(x) * unit + 0.5) / unit
            }
            "sin" -> one { Math.sin(Math.toRadians(it)) }
            "cos" -> one { Math.cos(Math.toRadians(it)) }
            "tan" -> one { Math.tan(Math.toRadians(it)) }
            "asin" -> one { Math.toDegrees(Math.asin(it)) }
            "acos" -> one { Math.toDegrees(Math.acos(it)) }
            else -> one { Math.toDegrees(Math.atan(it)) }
        }
    }

    companion object {
        private val NAMES = listOf("a", "b", "c")

        private val TOKEN = Regex("""\d+\.?\d*(?:[eE][+-]?\d+)?|\.\d+(?:[eE][+-]?\d+)?|[\p{L}_][\p{L}\p{N}_]*|<=|>=|<>|!=|==|&&|\|\||\*\*|\S""")

        /** The functions a formula may call, each with how many things it takes. */
        val FUNCTIONS: Map<String, IntRange> = mapOf(
            "if" to 3..3, "min" to 1..9, "max" to 1..9, "abs" to 1..1, "sqrt" to 1..1, "round" to 1..2, "floor" to 1..1, "ceil" to 1..1,
            "exp" to 1..1, "ln" to 1..1, "log10" to 1..1, "sin" to 1..1, "cos" to 1..1, "tan" to 1..1, "asin" to 1..1, "acos" to 1..1, "atan" to 1..1,
            "nodata" to 1..1, "fill" to 2..2,
        )

        private inline fun truth(x: Double, y: Double, join: (Boolean, Boolean) -> Boolean): Double =
            if (x.isNaN() || y.isNaN()) Double.NaN else if (join(x != 0.0, y != 0.0)) 1.0 else 0.0
    }
}
