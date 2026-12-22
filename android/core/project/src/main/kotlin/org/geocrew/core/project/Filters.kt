package org.geocrew.core.project

import java.math.BigDecimal

/**
 * A layer's filter (ADR 0007): one SQLite expression that is true for the
 * features to show. The simple editor writes it from conditions on fields,
 * all to be met or any one of them, and reads back only what it wrote; any
 * other expression stays text for the user to edit as it is.
 */
object Filters {
    /** How a condition compares a field with its value. */
    enum class Op { EQUALS, NOT_EQUALS, CONTAINS, GREATER, LESS, EMPTY }

    /** One condition: [field] compared by [op] with [value] (none for [Op.EMPTY]). */
    data class Condition(val field: String, val op: Op, val value: String = "")

    /** Conditions joined: [all] to be met, or any one of them. */
    data class Simple(val conditions: List<Condition>, val all: Boolean = true)

    /**
     * The expression for [simple]; [numeric] says whether a field holds
     * numbers, so that a number is compared as a number there. Each condition
     * stands alone in it, so joining them changes none of them. In a text
     * field a value that is a number compares as a number with [Op.GREATER]
     * and [Op.LESS], and one that is not ("<0.05", 未检出, 12D, nothing) is
     * neither greater nor less, where SQLite's CAST alone would take it for 0
     * or for the number it starts with. [Op.NOT_EQUALS] keeps the features
     * with no value, as a field worker reading "not limestone" expects.
     */
    fun sql(simple: Simple, numeric: (String) -> Boolean = { false }): String {
        require(simple.conditions.isNotEmpty()) { "a filter needs a condition" }
        return simple.conditions.joinToString(if (simple.all) " AND " else " OR ") { c -> condition(c, numeric(c.field)) }
    }

    /**
     * Whether condition [c] says enough to filter by: a field and, but for
     * [Op.EMPTY], a value, which has to be a number where the field holds
     * numbers ([numeric]) and is compared as one. Without, it would let
     * nothing through and the layer would seem gone.
     */
    fun complete(c: Condition, numeric: Boolean): Boolean = c.field.isNotEmpty() && when (c.op) {
        Op.EMPTY -> true
        Op.CONTAINS -> c.value.isNotBlank()
        else -> c.value.isNotBlank() && (!numeric || Numbers.double(c.value) != null)
    }

    private fun condition(c: Condition, numeric: Boolean): String {
        require(c.field.isNotEmpty()) { "a condition needs a field" }
        val f = name(c.field)
        val number = Numbers.double(c.value)?.let(::plain)
        return when (c.op) {
            Op.EQUALS -> "$f = ${if (numeric && number != null) number else text(c.value)}"
            Op.NOT_EQUALS -> "($f IS NULL OR $f <> ${if (numeric && number != null) number else text(c.value)})"
            Op.CONTAINS -> "$f LIKE ${text("%" + like(c.value) + "%")} ESCAPE '\\'"
            Op.GREATER, Op.LESS -> {
                val sign = if (c.op == Op.GREATER) ">" else "<"
                when {
                    number == null -> "$f $sign ${text(c.value)}"
                    numeric -> "$f $sign $number"
                    // The text is a number when it equals what it casts to: SQLite then compares the two as numbers.
                    else -> "(CAST(trim($f) AS REAL) = trim($f) AND CAST(trim($f) AS REAL) $sign $number)"
                }
            }
            Op.EMPTY -> "($f IS NULL OR trim($f) = '')"
        }
    }

    /**
     * The names in double quotes in [sql], as SQLite reads them: a doubled
     * quote is one quote, and a double quote inside a text in single quotes
     * belongs to the text. SQLite takes a quoted name that is no column for a
     * piece of text, so a filter that names a field the layer has not would
     * quietly compare a word; the caller checks these names against the
     * fields. A quote left open gives what follows it.
     */
    fun quotedNames(sql: String): List<String> = names(sql).filter { it.quoted }.map { it.name }

    /**
     * [sql] with field [from], renamed, called [to]: each name in double
     * quotes that is [from], in any case, as SQLite takes a column's name.
     * Nothing else changes: not the same word in a piece of text, nor written
     * without quotes, where there is no telling what it is ([bareName]).
     */
    fun renamed(sql: String, from: String, to: String): String {
        val out = StringBuilder(sql)
        for (n in names(sql).asReversed()) if (n.quoted && n.closed && n.name.equals(from, ignoreCase = true)) out.replace(n.start, n.end, name(to))
        return out.toString()
    }

    /**
     * Whether [sql], written by hand, seems to name field [field] without
     * double quotes: as a word of its own, or in SQLite's other quotes, [..]
     * and `..`. A word before a bracket is a function, and SQL's own words
     * name no field.
     */
    fun bareName(sql: String, field: String): Boolean = names(sql).any { !it.quoted && it.name.equals(field, ignoreCase = true) }

    /** Whether [sql] uses field [field], as far as can be told: its name in double quotes, or [bareName]. */
    fun uses(sql: String, field: String): Boolean = names(sql).any { it.name.equals(field, ignoreCase = true) }

    // A name in an expression, from [start] to before [end]: in double quotes ([quoted]), which may be left open
    // (not [closed]), or otherwise.
    private class Named(val name: String, val start: Int, val end: Int, val quoted: Boolean, val closed: Boolean = true)

    // The names in [sql], as SQLite reads it, in order.
    private fun names(sql: String): List<Named> {
        val names = ArrayList<Named>()
        var i = 0
        while (i < sql.length) {
            val c = sql[i]
            when {
                c == '\'' || c == '"' || c == '`' || c == '[' -> {
                    val close = if (c == '[') ']' else c
                    val inside = StringBuilder()
                    var j = i + 1
                    while (j < sql.length) {
                        if (sql[j] == close) {
                            if (close == ']' || sql.getOrNull(j + 1) != close) break
                            j++ // doubled, it is one of the name's or the text's own
                        }
                        inside.append(sql[j])
                        j++
                    }
                    val end = minOf(j + 1, sql.length)
                    if (c != '\'') names += Named(inside.toString(), i, end, quoted = c == '"', closed = j < sql.length)
                    i = end
                }
                letter(c) -> {
                    var j = i + 1
                    while (j < sql.length && letter(sql[j])) j++
                    val word = sql.substring(i, j)
                    val function = sql.substring(j).trimStart().startsWith("(")
                    if (!c.isDigit() && !function && word.lowercase() !in RESERVED) names += Named(word, i, j, quoted = false)
                    i = j
                }
                else -> i++
            }
        }
        return names
    }

    // What SQLite takes in a word: letters, digits, _ and $, and every character beyond ASCII.
    private fun letter(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '$' || c.code > 0x7F

    // Words of SQL that cannot name a column without quotes.
    private val RESERVED = setOf(
        "and", "or", "not", "null", "is", "in", "isnull", "notnull", "between", "case", "when", "then", "else", "exists",
        "select", "distinct", "from", "where", "as", "on", "join", "group", "order", "having", "limit", "union", "collate",
    )

    /**
     * Whether [sql] may let other features through later with the layer as it
     * is: it asks for the time or for chance, or looks in another table. Said
     * of some that would not (the word in a piece of text), never the other
     * way round.
     */
    fun changing(sql: String): Boolean = CHANGING.containsMatchIn(sql)

    private val CHANGING = Regex(
        "\\b(now|current_\\w+|select|last_insert_rowid)\\b|\\b(random\\w*|date|time|datetime|julianday|strftime|unixepoch|timediff|\\w*changes)\\W*\\(",
        RegexOption.IGNORE_CASE,
    )

    /** What [Filters.sql] wrote, read back; null for an expression it does not write, which is then edited as text. */
    fun parse(sql: String): Simple? {
        var rest = sql.trim()
        val conditions = ArrayList<Condition>()
        var all: Boolean? = null
        while (true) {
            val (c, left) = first(rest) ?: return null
            conditions += c
            rest = left
            if (rest.isEmpty()) break
            val and = rest.startsWith(" AND ")
            val or = rest.startsWith(" OR ")
            if (!and && !or) return null
            if (all != null && all != and) return null // AND and OR together need brackets the editor does not write
            all = and
            rest = rest.substring(if (and) 5 else 4)
        }
        return Simple(conditions, all ?: true)
    }

    // The first condition of [s] and what follows it.
    private fun first(s: String): Pair<Condition, String>? {
        for ((pattern, make) in PATTERNS) {
            val m = pattern.find(s) ?: continue
            return make(m) to s.substring(m.range.last + 1)
        }
        return null
    }

    private const val NAME = "\"((?:[^\"]|\"\")+)\""
    private const val TEXT = "'((?:[^']|'')*)'"
    private const val NUMBER = "(-?\\d+(?:\\.\\d+)?)"

    private fun unname(s: String) = s.replace("\"\"", "\"")

    private fun untext(s: String) = s.replace("''", "'")

    // A value as written: text in quotes, or a number.
    private fun valueOf(m: MatchResult, text: Int, number: Int) = m.groups[text]?.value?.let(::untext) ?: m.groupValues[number]

    private val PATTERNS: List<Pair<Regex, (MatchResult) -> Condition>> = listOf(
        Regex("^\\($NAME IS NULL OR \"\\1\" <> (?:$TEXT|$NUMBER)\\)") to { m ->
            Condition(unname(m.groupValues[1]), Op.NOT_EQUALS, valueOf(m, 2, 3))
        },
        Regex("^\\($NAME IS NULL OR trim\\(\"\\1\"\\) = ''\\)") to { m -> Condition(unname(m.groupValues[1]), Op.EMPTY) },
        Regex("^$NAME LIKE '%((?:[^']|'')*)%' ESCAPE '\\\\'") to { m ->
            Condition(unname(m.groupValues[1]), Op.CONTAINS, unlike(untext(m.groupValues[2])))
        },
        Regex("^\\(CAST\\(trim\\($NAME\\) AS REAL\\) = trim\\(\"\\1\"\\) AND CAST\\(trim\\(\"\\1\"\\) AS REAL\\) ([<>]) $NUMBER\\)") to { m ->
            Condition(unname(m.groupValues[1]), if (m.groupValues[2] == ">") Op.GREATER else Op.LESS, m.groupValues[3])
        },
        Regex("^$NAME (=|<|>) (?:$TEXT|$NUMBER)") to { m ->
            val op = when (m.groupValues[2]) { "=" -> Op.EQUALS; ">" -> Op.GREATER; else -> Op.LESS }
            Condition(unname(m.groupValues[1]), op, valueOf(m, 3, 4))
        },
    )

    private fun name(field: String) = "\"" + field.replace("\"", "\"\"") + "\""

    private fun text(value: String) = "'" + value.replace("'", "''") + "'"

    private fun like(value: String) = value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun unlike(value: String) = Regex("\\\\(.)").replace(value) { it.groupValues[1] }

    // A number without exponent or trailing zeros: 12, 1.5, -0.003.
    private fun plain(d: Double): String = BigDecimal(d.toString()).stripTrailingZeros().toPlainString().let { if (it == "-0") "0" else it }
}
