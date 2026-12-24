package org.geocrew.core.ai.tools

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.ChronoField

/** Dates and times worked out for the model, which does not know today and miscounts days: from now, a date added to, the days between two. */
object Days {
    /** What a question about time comes to: [at], and when it was asked [until] another, how long that is. */
    data class Answer(val at: LocalDateTime, val until: LocalDateTime?, val days: Long?, val minutes: Long?)

    /**
     * [from] (now unless given) with [years], [months], [days], [hours] and [minutes] added, months ending on their last day where
     * they are shorter (31 January and a month: 28 or 29 February); with [until], the whole days by the calendar and the minutes to it.
     */
    fun work(now: ZonedDateTime, from: String?, until: String?, years: Long = 0, months: Long = 0, days: Long = 0, hours: Long = 0, minutes: Long = 0): Answer = try {
        val at = (from?.let { read(it, now) } ?: now.toLocalDateTime().truncatedTo(ChronoUnit.SECONDS))
            .plusMonths(Math.addExact(Math.multiplyExact(years, 12L), months)).plusDays(days).plusHours(hours).plusMinutes(minutes)
        // A year past 9999 has no ISO date of four digits.
        if (at.get(ChronoField.YEAR) !in 1..9999) throw BadSum("outside the years 1 to 9999")
        val end = until?.let { read(it, now) }
        Answer(at, end, end?.let { ChronoUnit.DAYS.between(at.toLocalDate(), it.toLocalDate()) }, end?.let { ChronoUnit.MINUTES.between(at, it) })
    } catch (e: DateTimeException) {
        throw BadSum("that date cannot be worked out: ${e.message}")
    } catch (_: ArithmeticException) {
        throw BadSum("too many to add")
    }

    // 2026-12-24, 2026-12-24T08:30(:00), with a space for the T, or 08:30 for today.
    private fun read(text: String, now: ZonedDateTime): LocalDateTime {
        val t = text.trim().replace(' ', 'T')
        return runCatching { LocalDateTime.parse(t) }.recoverCatching { LocalDate.parse(t).atStartOfDay() }.recoverCatching { now.toLocalDate().atTime(LocalTime.parse(t)) }
            .getOrElse { throw BadSum("not a date or a time: \"$text\"; write 2026-12-24, 2026-12-24T08:30 or 08:30") }
    }
}
