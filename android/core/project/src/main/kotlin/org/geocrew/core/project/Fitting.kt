package org.geocrew.core.project

import java.time.DateTimeException
import java.time.LocalDate
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType

/**
 * What an expression comes to for a feature, as a field takes it: its [value],
 * or [why] it is not written, one of the codes here. Nothing is bent to fit: 2.5
 * is no whole number, and 95 no dip of 0 to 90, for the user to put right in
 * the expression.
 */
data class Fitting(val value: JsonPrimitive?, val why: String? = null) {
    companion object {
        /** The expression comes to nothing there: a value it goes by is empty, or no function could make anything of it. */
        const val EMPTY = "empty"

        /** A text that is no number, for a number field. */
        const val NOT_NUMBER = "not_number"

        /** A number with decimals, or too great, for a field of whole numbers. */
        const val NOT_WHOLE = "not_whole"

        /** Outside the numbers the field takes. */
        const val OUT_OF_RANGE = "out_of_range"

        /** Not one of the choices of the field. */
        const val NOT_OPTION = "not_option"

        /** No date as 2026-12-24, for a date field. */
        const val NOT_DATE = "not_date"

        /** Neither yes nor no. */
        const val NOT_YES_NO = "not_yes_no"

        /** Another member's feature, which the team lets this one not edit. */
        const val NOT_YOURS = "not_yours"

        /** The field has that value already: writing it again would make an edit, and a newer one than a teammate's, of nothing. */
        const val SAME = "same"

        val REASONS = listOf(SAME, NOT_YOURS, EMPTY, NOT_NUMBER, NOT_WHOLE, OUT_OF_RANGE, NOT_OPTION, NOT_DATE, NOT_YES_NO)

        /** [value] (null, a Long, a Double or a String) for [field]. */
        fun of(field: Field, value: Any?): Fitting {
            if (value == null || value is String && value.isBlank()) return Fitting(null, EMPTY)
            val fitted: JsonPrimitive = when (field.type) {
                FieldType.STRING -> JsonPrimitive(text(value))
                FieldType.REAL -> JsonPrimitive(Functions.number(value) ?: return Fitting(null, NOT_NUMBER))
                FieldType.INTEGER, FieldType.INTEGER64 -> {
                    val n = value as? Long ?: Functions.number(value) ?: return Fitting(null, NOT_NUMBER)
                    val whole = n as? Long ?: (n as Double).takeIf { it % 1.0 == 0.0 && kotlin.math.abs(it) < 9e15 }?.toLong() ?: return Fitting(null, NOT_WHOLE)
                    if (field.type == FieldType.INTEGER && whole !in Int.MIN_VALUE..Int.MAX_VALUE) return Fitting(null, NOT_WHOLE)
                    JsonPrimitive(whole)
                }
                FieldType.BOOLEAN -> when (Functions.number(value)) {
                    0.0 -> JsonPrimitive(false)
                    1.0 -> JsonPrimitive(true)
                    else -> return Fitting(null, NOT_YES_NO)
                }
                FieldType.DATE -> JsonPrimitive(day(value) ?: return Fitting(null, NOT_DATE))
                FieldType.DATETIME -> {
                    val day = day(value) ?: return Fitting(null, NOT_DATE)
                    val written = Functions.date(value as String)
                    JsonPrimitive(if (written.length == 10) "${day}T00:00:00" else written.takeIf { FieldType.DATETIME.accepts(JsonPrimitive(it)) } ?: return Fitting(null, NOT_DATE))
                }
                FieldType.OTHER -> JsonNull
            }
            if (field.range?.accepts(fitted) == false) return Fitting(null, OUT_OF_RANGE)
            if (!field.inOptions(fitted)) return Fitting(null, NOT_OPTION)
            return Fitting(fitted)
        }

        /** [fitted], left out as [SAME] when it is what the field has: [now], null for none. */
        fun unless(now: JsonPrimitive?, fitted: Fitting): Fitting {
            val value = fitted.value ?: return fitted
            if (now == null || now is JsonNull) return fitted
            // 5 and 5.0 are one number; whole ones are compared as such, being exact beyond what a double holds.
            val (a, b) = value.longOrNull to now.longOrNull
            val same = value == now || !value.isString && !now.isString && if (a != null && b != null) a == b else value.doubleOrNull != null && value.doubleOrNull == now.doubleOrNull
            return if (same) Fitting(value, SAME) else fitted
        }

        private fun text(v: Any): String = if (v is Double) Functions.written(v) else v.toString()

        // The day [v] is, as 2026-12-24; of a date and time, its first ten characters.
        private fun day(v: Any): String? {
            val s = (v as? String)?.let(Functions::date)?.takeIf { it.length == 10 || it.length > 10 && it[10] in "T " }?.take(10) ?: return null
            return try {
                LocalDate.parse(s).toString()
            } catch (_: DateTimeException) {
                null
            }
        }
    }
}
