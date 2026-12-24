package org.geocrew.core.sync

import java.io.IOException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

// What the team collected (protocol v1 section 16), as the server counts it for what this member sees.

/**
 * What [member] collected on [day] in [layer]: [rows] features, [metres] of
 * lines in a layer of lines. Divided by a field, of those with [value]: null
 * for none, or with [other] all past the most frequent.
 */
data class StatCell(val day: LocalDate, val member: String, val layer: String, val rows: Long, val metres: Double?, val value: JsonPrimitive? = null, val other: Boolean = false)

/** The [cells] of an answer; [unmeasured] lines whose length is in none, and how many different [values] there are when divided. */
data class TeamStats(val cells: List<StatCell>, val unmeasured: Long, val values: Long?)

/** How many features and, of layers of lines, how many metres of them. */
data class StatSum(val rows: Long = 0, val metres: Double? = null) {
    operator fun plus(c: StatCell) = StatSum(rows + c.rows, if (c.metres == null) metres else (metres ?: 0.0) + c.metres)
}

/** The days a column of a table stands for, both ends in it. */
data class StatDays(val from: LocalDate, val to: LocalDate) {
    operator fun contains(day: LocalDate) = day in from..to
}

/** The call of protocol v1 section 16. */
class StatsClient(private val transport: Transport) {
    /** What was collected [from] a day [to] another, either null for no end, days being those of time zone [tz]; of one [layer], divided by its [field]. */
    fun read(workspace: String, token: String, tz: String, from: LocalDate?, to: LocalDate?, layer: String? = null, field: String? = null): TeamStats {
        val query = listOf("tz" to tz, "from" to from?.toString(), "to" to to?.toString(), "layer" to layer, "field" to field).mapNotNull { (k, v) -> v?.let { "$k=${segment(it)}" } }.joinToString("&")
        val path = "/api/v1/workspaces/${segment(workspace)}/stats?$query"
        val o = transport.ask("GET", path, token, null) as? JsonObject ?: throw IOException("the server's answer is not a JSON object")
        fun JsonObject.of(key: String) = this[key] as? JsonPrimitive
        return TeamStats(
            (o["cells"] as? JsonArray ?: throw IOException("the server's answer has no cells")).map { it as JsonObject }.map { c ->
                StatCell(
                    LocalDate.parse(c.of("day")?.contentOrNull ?: throw IOException("a cell without a day")), c.of("member")?.contentOrNull.orEmpty(), c.of("layer")?.contentOrNull.orEmpty(),
                    c.of("rows")?.longOrNull ?: 0, c.of("metres")?.doubleOrNull, c.of("value")?.takeIf { it !is JsonNull }, c.of("other")?.booleanOrNull == true,
                )
            },
            o.of("unmeasured")?.longOrNull ?: 0,
            o.of("values")?.longOrNull,
        )
    }
}

/** The cells summed by what [by] gives for each, those with the most features first; of as many, as [name] orders them. */
fun <K> List<StatCell>.summed(name: (K) -> String = { it.toString() }, by: (StatCell) -> K): List<Pair<K, StatSum>> {
    val sums = LinkedHashMap<K, StatSum>()
    for (c in this) by(c).let { k -> sums[k] = (sums[k] ?: StatSum()) + c }
    return sums.toList().sortedWith(compareByDescending<Pair<K, StatSum>> { it.second.rows }.thenBy { name(it.first) })
}

/**
 * The columns of a table of days from [first] to [last], the newest first,
 * days without anything in them too: days, or weeks from Monday and months
 * when there would be more than [most].
 */
fun statColumns(first: LocalDate, last: LocalDate, most: Int = 31): List<StatDays> {
    if (first > last) return emptyList()
    val days = ChronoUnit.DAYS.between(first, last) + 1
    val next: (LocalDate) -> LocalDate = when {
        days <= most -> { d -> d.plusDays(1) }
        days <= most * 7L -> { d -> d.with(TemporalAdjusters.next(DayOfWeek.MONDAY)) }
        else -> { d -> d.with(TemporalAdjusters.firstDayOfNextMonth()) }
    }
    return generateSequence(first) { d -> next(d).takeIf { it <= last } }.map { d -> StatDays(d, minOf(next(d).minusDays(1), last)) }.toList().asReversed()
}
