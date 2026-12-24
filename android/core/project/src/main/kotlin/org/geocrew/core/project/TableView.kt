package org.geocrew.core.project

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.Collator
import java.util.regex.Matcher
import java.util.regex.Pattern
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** A column, by its field's name, that a table is sorted by, from the smallest up or from the greatest down. */
data class TableSort(val column: String, val ascending: Boolean = true)

/**
 * How a layer's attribute table is laid out: the columns that stay at the
 * left while the others scroll ([pinned], in their order), those not shown
 * ([hidden]), the [widths] the user gave some (dp), whether sums and means
 * stand under it ([totals]), the column its rows are grouped by ([group]) and
 * what they are sorted by, the first before the second ([sorts]). Columns go
 * by their fields' names; one that is no longer there counts for nothing.
 */
data class TableLook(
    val pinned: List<String> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val widths: Map<String, Int> = emptyMap(),
    val totals: Boolean = false,
    val group: String? = null,
    val sorts: List<TableSort> = emptyList(),
) {
    /** The places of [columns] shown, those pinned first; all of them, were none left. */
    fun places(columns: List<String>): List<Int> {
        val stay = pinned.map(columns::indexOf).filter { it >= 0 }.distinct()
        val all = stay + columns.indices.filter { it !in stay }
        return all.filter { columns[it] !in hidden }.ifEmpty { all }
    }

    /** Sorted by [column] alone: up, then down, then as the layer has its rows; a column of several is turned round where it stands, then left out. */
    fun tapped(column: String): TableLook {
        val now = sorts.firstOrNull { it.column == column } ?: return copy(sorts = listOf(TableSort(column)))
        return copy(sorts = if (now.ascending) sorts.map { if (it == now) it.copy(ascending = false) else it } else sorts - now)
    }

    /** Sorted by [column], this way, where the columns sorted by already do not tell rows apart. */
    fun then(column: String, ascending: Boolean = true): TableLook = copy(sorts = sorts.filter { it.column != column } + TableSort(column, ascending))

    /** The same with column [from] called [to]. */
    fun renamed(from: String, to: String): TableLook {
        fun of(name: String) = if (name == from) to else name
        return copy(pinned.map(::of), hidden.map(::of).toSet(), widths.mapKeys { of(it.key) }, group = group?.let(::of), sorts = sorts.map { it.copy(column = of(it.column)) })
    }

    fun json(): JsonObject = buildJsonObject {
        if (pinned.isNotEmpty()) putJsonArray("pinned") { pinned.forEach { add(JsonPrimitive(it)) } }
        if (hidden.isNotEmpty()) putJsonArray("hidden") { hidden.forEach { add(JsonPrimitive(it)) } }
        if (widths.isNotEmpty()) putJsonObject("widths") { widths.forEach { (k, w) -> put(k, w) } }
        if (totals) put("totals", true)
        if (group != null) put("group", group)
        if (sorts.isNotEmpty()) putJsonArray("sorts") { sorts.forEach { s -> add(buildJsonObject { put("column", s.column); put("ascending", s.ascending) }) } }
    }

    companion object {
        /** How narrow and how wide a column may be made, in dp. */
        val WIDTHS = 56..600

        /** What [json] says, with whatever of it is not understood left out. */
        fun of(json: JsonElement?): TableLook {
            val o = json as? JsonObject ?: return TableLook()
            fun texts(key: String) = (o[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            return TableLook(
                pinned = texts("pinned"),
                hidden = texts("hidden").toSet(),
                widths = (o["widths"] as? JsonObject).orEmpty().mapNotNull { (k, w) -> (w as? JsonPrimitive)?.intOrNull?.let { k to it.coerceIn(WIDTHS) } }.toMap(),
                totals = (o["totals"] as? JsonPrimitive)?.booleanOrNull == true,
                group = (o["group"] as? JsonPrimitive)?.contentOrNull,
                sorts = (o["sorts"] as? JsonArray).orEmpty().mapNotNull { s ->
                    val name = ((s as? JsonObject)?.get("column") as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                    TableSort(name, (s["ascending"] as? JsonPrimitive)?.booleanOrNull != false)
                }.distinctBy { it.column },
            )
        }
    }
}

/**
 * The rows of a table in the order they are shown ([rows], places in the
 * list they came from) and, when they are grouped, the [groups] they make, one
 * after the other.
 */
class TableLines(val rows: IntArray, val groups: List<Group> = emptyList()) {
    /** The rows from [from] up to [to] of [TableLines.rows], which show [text] in the column grouped by. */
    data class Group(val text: String, val from: Int, val to: Int) {
        val size: Int get() = to - from
    }

    /**
     * What a list of the rows has line by line, with the rows of the groups in
     * [closed] (by their text) left out: a row as its place in [rows], a
     * group's heading as -1 - its place in [groups], and with [totals] its sums
     * as well, as -1 - [groups].size - its place.
     */
    fun lines(closed: Set<String>, totals: Boolean): IntArray {
        if (groups.isEmpty()) return IntArray(rows.size) { it }
        val out = IntArray(groups.sumOf { g -> (if (totals) 2 else 1) + if (g.text in closed) 0 else g.size })
        var n = 0
        for ((i, g) in groups.withIndex()) {
            out[n++] = -1 - i
            if (totals) out[n++] = -1 - groups.size - i
            if (g.text !in closed) for (at in g.from until g.to) out[n++] = at
        }
        return out
    }

    companion object {
        /** A column to sort by: the text a row shows there, and, in a column of times, the [moment] that says. */
        class Column(val moment: ((Int) -> Comparable<*>?)? = null, val text: (Int) -> String)

        /**
         * [rows] sorted by [sorts], each a column and whether it goes up, and
         * under the headings of [group]'s values when given: numbers by size,
         * times by when they are, the rest as [collator] has it. A column is of
         * numbers when all that is in it are. What is empty comes last either
         * way, and rows nothing tells apart stay as they were. [check] is called
         * now and then: it may throw to stop.
         */
        fun of(rows: IntArray, sorts: List<Pair<Column, Boolean>>, group: Column? = null, collator: Collator = Collator.getInstance(), check: () -> Unit = {}): TableLines {
            // The heading's column first, whichever way it is sorted; the rest within it.
            val byGroup = sorts.firstOrNull { it.first === group }?.second != false
            val keys = (if (group == null) sorts else listOf(group to byGroup) + sorts.filter { it.first !== group })
            if (keys.isEmpty()) return TableLines(rows)
            val ranks = keys.mapIndexed { i, (c, _) -> ranks(rows, c, collator, exact = group != null && i == 0, check) }
            check()
            val ways = BooleanArray(keys.size) { keys[it].second }
            val order = rows.indices.sortedWith { a, b ->
                var d = 0
                for (k in ranks.indices) {
                    val x = ranks[k][a]
                    val y = ranks[k][b]
                    if (x == y) continue
                    d = if (ways[k] || x == EMPTY || y == EMPTY) x.compareTo(y) else y.compareTo(x)
                    break
                }
                d
            }
            val sorted = IntArray(rows.size) { rows[order[it]] }
            if (group == null) return TableLines(sorted)
            val groups = ArrayList<Group>()
            var from = 0
            for (i in 1..sorted.size) {
                if (i < sorted.size && ranks[0][order[i]] == ranks[0][order[from]]) continue
                groups += Group(group.text(sorted[from]), from, i)
                from = i
            }
            return TableLines(sorted, groups)
        }

        private const val EMPTY = Int.MAX_VALUE

        // The place of each row's value among those of [column]: the same for the same, [EMPTY] for none. Each different
        // value is read once, not at each comparison. [exact]: 1.0 and 1 are two values, one after the other.
        private fun ranks(rows: IntArray, column: Column, collator: Collator, exact: Boolean, check: () -> Unit): IntArray {
            val numbers = HashMap<Any, Int>()
            val found = ArrayList<Any>()
            var timed = column.moment != null
            val which = IntArray(rows.size)
            for ((i, r) in rows.withIndex()) {
                if (i and 0xFFF == 0) check()
                val text = column.text(r)
                if (text.isEmpty()) {
                    which[i] = -1
                    continue
                }
                // By what is shown when grouped: two moments of one minute are one group.
                val value: Any = (if (exact) null else column.moment?.invoke(r)) ?: text.also { if (!exact) timed = false }
                which[i] = numbers.getOrPut(value) { found += value; found.size - 1 }
            }
            val texts = found.filterIsInstance<String>()
            val sizes = if (texts.size == found.size) DoubleArray(texts.size) else null
            // All of them, or it is no column of numbers: the first that is none tells.
            val numeric = sizes != null && texts.withIndex().all { (i, t) -> tableNumber(t)?.also { sizes[i] = it } != null }
            val order: Comparator<Int> = when {
                exact && column.moment != null -> {
                    val first = arrayOfNulls<Comparable<*>>(found.size)
                    for ((i, r) in rows.withIndex()) if (which[i] >= 0 && first[which[i]] == null) first[which[i]] = column.moment.invoke(r)
                    Comparator { a, b -> times(first[a], first[b]) }
                }
                timed && texts.isEmpty() -> Comparator { a, b -> times(found[a] as Comparable<*>, found[b] as Comparable<*>) }
                numeric -> Comparator { a, b -> sizes!![a].compareTo(sizes[b]) }
                else -> {
                    val marks = found.map { collator.getCollationKey(it.toString()) }
                    Comparator { a, b -> marks[a].compareTo(marks[b]) }
                }
            }
            check()
            val sorted = found.indices.sortedWith(if (exact) order.thenComparing { a, b -> found[a].toString().compareTo(found[b].toString()) } else order)
            val rank = IntArray(found.size)
            for (i in sorted.indices) rank[sorted[i]] = if (i > 0 && !exact && order.compare(sorted[i - 1], sorted[i]) == 0) rank[sorted[i - 1]] else i
            return IntArray(rows.size) { if (which[it] < 0) EMPTY else rank[which[it]] }
        }

        @Suppress("UNCHECKED_CAST")
        private fun times(a: Comparable<*>?, b: Comparable<*>?): Int = if (a == null || b == null) (if (a == null) 1 else 0) - (if (b == null) 1 else 0) else (a as Comparable<Any>).compareTo(b)
    }
}

/** What the numbers of a column come to: how many there are, their [sum] and their [mean], as people write them. */
data class TableTotal(val count: Int, val sum: String, val mean: String) {
    companion object {
        /**
         * Of [values], texts as a form keeps them; those that are no number are
         * left out, and null is for none. Added as they are written, so that
         * ten times 0.1 is 1; the mean has two decimals more than they have.
         */
        fun of(values: Iterable<String>, check: () -> Unit = {}): TableTotal? {
            var sum = BigDecimal.ZERO
            var n = 0
            var decimals = 0
            for ((i, v) in values.withIndex()) {
                if (i and 0xFFF == 0) check()
                if (v.isEmpty() || tableNumber(v) == null) continue
                val number = BigDecimal(Numbers.plain(v))
                sum = sum.add(number)
                decimals = maxOf(decimals, number.stripTrailingZeros().scale())
                n++
            }
            if (n == 0) return null
            return TableTotal(n, written(sum), written(sum.divide(BigDecimal(n), MathContext.DECIMAL128).setScale(decimals + 2, RoundingMode.HALF_EVEN)))
        }

        /**
         * Whether the numbers of a field called [name] are such that a sum or a
         * mean says something: not directions, 350 and 10 being 0 on average.
         */
        fun adds(name: String): Boolean = name.trim().lowercase().let { it !in DIRECTIONS && it !in Attitudes.DIP_DIRECTION_NAMES }

        private val DIRECTIONS = setOf("走向", "方位", "方位角", "坡向", "strike", "azimuth", "bearing", "aspect", "heading")

        private fun written(n: BigDecimal): String {
            val plain = n.stripTrailingZeros()
            return if (plain.precision() - plain.scale() <= 15 && plain.scale() <= 12) (if (plain.signum() == 0) "0" else plain.toPlainString()) else Numbers.significant(n.toDouble(), 10)
        }
    }
}

// Numbers.double, at once for what is written in plain characters, as nearly all is.
private fun tableNumber(text: String): Double? = if (text.all { it in '0'..'9' || it == '.' || it == '-' || it == '+' || it == 'e' || it == 'E' }) text.toDoubleOrNull()?.takeIf { it.isFinite() } else Numbers.double(text)

/** A text to look for in values and what stands in its place: anywhere in a value or, [whole], only where it is all of it. */
class TableReplace(private val find: String, private val with: String, private val whole: Boolean = false, private val sameCase: Boolean = true) {
    init {
        require(find.isNotEmpty()) { "something to look for" }
    }

    // As it stands: a dot is a dot. Case is that of every script, not only of Latin letters.
    private val pattern = Pattern.compile(find, Pattern.LITERAL or if (sameCase) 0 else Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)

    /** [value] with every find replaced; null when there is none in it. */
    fun of(value: String): String? {
        val m = pattern.matcher(value)
        if (whole) return if (m.matches()) with else null
        return if (m.find()) m.replaceAll(Matcher.quoteReplacement(with)) else null
    }
}

/** Rows as text to paste into a spreadsheet: tabs between cells, a line a row; a cell with a tab or a line break in it, or a quote at its start, in quotes. */
fun tableText(rows: Sequence<List<String>>): Sequence<String> = rows.map { cells ->
    cells.joinToString("\t") { c -> if (c.any { it == '\t' || it == '\n' || it == '\r' } || c.startsWith('"')) "\"" + c.replace("\"", "\"\"") + "\"" else c }
}
