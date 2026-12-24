package org.geocrew.core.project

/**
 * An SQL expression taken apart by the calls of [Functions.OWN] in it, which
 * SQLite does not know: [text] with each replaced by what has been worked out
 * for it. [calls] are in the order to work them out, one within another's
 * arguments before that.
 */
class Calls private constructor(private val whole: Template, val calls: List<Call>) {
    /** A call of [function] with arguments that are expressions themselves, in which earlier calls may stand. */
    class Call(val function: Functions.Function, private val args: List<Template>) {
        /** The arguments, with each earlier call in them written as [name] says by its place in [Calls.calls]. */
        fun args(name: (Int) -> String): List<String> = args.map { it.text(name) }
    }

    /** Text with calls standing in it, each by its place in the list. */
    class Template(private val parts: List<Any>) {
        fun text(name: (Int) -> String): String = parts.joinToString("") { if (it is Int) name(it) else it as String }
    }

    /** The expression with each call written as [name] says. */
    fun text(name: (Int) -> String): String = whole.text(name)

    companion object {
        /**
         * [sql] taken apart; refused ([BadFunction]) for a call with too many
         * or too few arguments, one with a bracket left open, and one in an
         * expression that looks into a table of its own (SELECT), whose rows
         * it could not be worked out for.
         */
        fun of(sql: String): Calls {
            val calls = ArrayList<Call>()
            val whole = Reader(sql, calls).template(0, sql.length)
            if (calls.isNotEmpty() && words(sql).any { it.equals("select", ignoreCase = true) }) throw BadFunction(BadFunction.SELECT, "${calls.first().function.name}() cannot be used together with SELECT")
            return Calls(whole, calls)
        }

        /**
         * Whether [sql] has, outside any quoted piece, a bracket, a comma, a quotation mark or a sign as a Chinese
         * keyboard gives it, which SQL reads as part of a name.
         */
        fun wide(sql: String): Boolean = plain(sql).any { it in WIDE }

        /** Whether a bracket of [sql], outside any quoted piece, is left open. */
        fun open(sql: String): Boolean = plain(sql).fold(0) { depth, c -> if (c == '(') depth + 1 else if (c == ')') depth - 1 else depth } > 0

        // The characters of [sql] outside its quoted pieces.
        private fun plain(sql: String): Sequence<Char> = sequence {
            var i = 0
            while (i < sql.length) {
                val c = sql[i]
                if (c == '\'' || c == '"' || c == '`' || c == '[') {
                    i = quoted(sql, i)
                } else {
                    yield(c)
                    i++
                }
            }
        }

        private const val WIDE = "（），；‘’“”＞＜＝！＋－＊／％｜《》"

        /** The layers named by functions of [sql] that look at another layer (in_area('工作区')). */
        fun layers(sql: String): Set<String> = layerNames(sql).mapTo(LinkedHashSet()) { it.second }

        /** [sql] with layer [from], renamed, called [to] where a function of it names it. */
        fun layerRenamed(sql: String, from: String, to: String): String {
            val out = StringBuilder(sql)
            for ((at, name) in layerNames(sql).asReversed()) if (name == from) out.replace(at.first, at.last + 1, "'" + to.replace("'", "''") + "'")
            return out.toString()
        }

        // Each text that is the one argument of such a function: where it is, with its quotes, and what it says.
        private fun layerNames(sql: String): List<Pair<IntRange, String>> {
            val found = ArrayList<Pair<IntRange, String>>()
            eachToken(sql, 0, sql.length) { start, end, word ->
                if (word != null && Functions.OWN[word.lowercase()]?.layer == true) {
                    var open = end
                    while (open < sql.length && sql[open].isWhitespace()) open++
                    var from = open + 1
                    while (from < sql.length && sql[from].isWhitespace()) from++
                    if (sql.getOrNull(open) == '(' && sql.getOrNull(from) == '\'') {
                        val to = quoted(sql, from)
                        if (to > from + 1 && sql[to - 1] == '\'') found += (from until to) to sql.substring(from + 1, to - 1).replace("''", "'")
                    }
                }
                start
            }
            return found
        }

        private fun words(sql: String): List<String> {
            val found = ArrayList<String>()
            eachToken(sql, 0, sql.length) { start, _, word ->
                word?.let(found::add)
                start
            }
            return found
        }

        // Where the quoted piece of [sql] that starts at [from] ends: after its closing quote, a doubled one being its own.
        private fun quoted(sql: String, from: Int): Int {
            val close = if (sql[from] == '[') ']' else sql[from]
            var i = from + 1
            while (i < sql.length) {
                if (sql[i] == close) {
                    if (close == ']' || sql.getOrNull(i + 1) != close) return i + 1
                    i++
                }
                i++
            }
            return sql.length
        }

        // Every quoted piece (no word) and every word of [sql] between [from] and [to], as [take] hears of it.
        private fun eachToken(sql: String, from: Int, to: Int, take: (start: Int, end: Int, word: String?) -> Unit) {
            var i = from
            while (i < to) {
                val c = sql[i]
                if (c == '\'' || c == '"' || c == '`' || c == '[') {
                    val end = quoted(sql, i)
                    take(i, end, null)
                    i = end
                } else if (letter(c)) {
                    var j = i + 1
                    while (j < to && letter(sql[j])) j++
                    take(i, j, sql.substring(i, j))
                    i = j
                } else {
                    i++
                }
            }
        }

        private fun letter(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '$' || c.code > 0x7F
    }

    private class Reader(private val sql: String, private val calls: ArrayList<Call>) {
        // [sql] from [from] to before [to], its calls worked into the list.
        fun template(from: Int, to: Int): Template {
            val parts = ArrayList<Any>()
            var done = from
            var i = from
            while (i < to) {
                val c = sql[i]
                if (c == '\'' || c == '"' || c == '`' || c == '[') {
                    i = quoted(sql, i)
                    continue
                }
                if (!letter(c)) {
                    i++
                    continue
                }
                var j = i + 1
                while (j < to && letter(sql[j])) j++
                val function = Functions.OWN[sql.substring(i, j).lowercase()]
                var open = j
                while (open < to && sql[open].isWhitespace()) open++
                if (function == null || open >= to || sql[open] != '(') {
                    i = j
                    continue
                }
                val (args, close) = arguments(open, to) ?: throw BadFunction(BadFunction.OPEN, "${function.name}( has no closing bracket")
                if (args.size !in function.args) {
                    throw BadFunction(BadFunction.ARGUMENTS, "${function.name} takes ${function.args.first}${if (function.args.last > function.args.first) " to ${function.args.last}" else ""} arguments, not ${args.size}")
                }
                val templates = args.map { (a, b) -> template(a, b) }
                parts += sql.substring(done, i)
                calls += Call(function, templates)
                parts += calls.size - 1
                i = close + 1
                done = i
            }
            parts += sql.substring(done, to)
            return Template(parts)
        }

        // Where each argument of the call whose bracket opens at [open] starts and ends, and where the bracket closes.
        private fun arguments(open: Int, to: Int): Pair<List<Pair<Int, Int>>, Int>? {
            val found = ArrayList<Pair<Int, Int>>()
            var depth = 0
            var start = open + 1
            var i = open
            while (i < to) {
                val c = sql[i]
                when {
                    c == '\'' || c == '"' || c == '`' || c == '[' -> {
                        i = quoted(sql, i)
                        continue
                    }
                    c == '(' -> depth++
                    c == ',' && depth == 1 -> {
                        found += start to i
                        start = i + 1
                    }
                    c == ')' -> if (--depth == 0) {
                        if (found.isNotEmpty() || sql.substring(start, i).isNotBlank()) found += start to i
                        return found to i
                    }
                }
                i++
            }
            return null
        }
    }
}
