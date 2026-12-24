package org.geocrew.core.project

import java.math.BigDecimal
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.truncate

/** A failure: an expression uses one of GeoCrew's functions in a way it cannot be used; [message] says which and why, and [code], one of those here, what kind of mistake it is. */
class BadFunction(val code: String, message: String) : IllegalArgumentException(message) {
    companion object {
        /** Too many arguments, too few, or one that has to be something else. */
        const val ARGUMENTS = "expression_arguments"

        /** A bracket left open. */
        const val OPEN = "expression_open"

        /** Used together with SELECT. */
        const val SELECT = "expression_select"

        /** A regular expression that is none. */
        const val PATTERN = "expression_pattern"

        /** A unit of time that is none. */
        const val UNIT = "expression_unit"

        /** A layer that the project has not. */
        const val LAYER = "expression_layer"

        /** A layer to lie in that has no areas. */
        const val AREAS = "expression_areas"

        /** A layer that does not say its CRS. */
        const val CRS = "expression_crs"

        /** A position in degrees for a layer whose coordinates are metres. */
        const val METRES = "expression_metres"

        /** A position in metres for a layer whose coordinates are degrees. */
        const val DEGREES = "expression_degrees"

        /** A position with its latitude first. */
        const val ORDER = "expression_order"

        /** A bracket, a comma, a quotation mark or a sign as a Chinese keyboard gives it, outside any text. */
        const val WIDE = "expression_wide"
    }
}

/**
 * The functions an expression may use (ADR 0007) besides what SQLite itself
 * understands: GeoCrew's own ([OWN]), which the store works out for each
 * feature before the expression runs, as the app cannot register functions in
 * the SQLite that GDAL brings along; and the most useful of SQLite's own, for
 * the list the user picks from ([ALL]). An empty value gives an empty one, as
 * in SQL, and so does one the function can make nothing of.
 */
object Functions {
    enum class Group { GEOMETRY, TEXT, MATH, DATE }

    /**
     * Function [name], taking [args] arguments; [example] how it is written.
     * [own] when it is GeoCrew's, not SQLite's; [shape] when it goes by the
     * feature's geometry; [layer] when its argument names another layer.
     */
    data class Function(val name: String, val group: Group, val args: IntRange, val example: String, val says: String, val own: Boolean = true, val shape: Boolean = false, val layer: Boolean = false)

    private fun shape(name: String, args: Int, example: String, says: String, layer: Boolean = false) = Function(name, Group.GEOMETRY, args..args, example, says, shape = true, layer = layer)

    private fun own(name: String, group: Group, args: IntRange, example: String, says: String) = Function(name, group, args, example, says)

    private fun sqlite(name: String, group: Group, args: IntRange, example: String, says: String) = Function(name, group, args, example, says, own = false)

    /** Every function offered, a group after the other. [Function.says] is for a model; the app says each in the user's words. */
    val ALL: List<Function> = listOf(
        shape("line_length", 0, "line_length() > 100", "a line's length in metres on the WGS84 ellipsoid, whatever the layer's CRS; NULL for points and areas"),
        shape("area", 0, "area() / 1000000", "an area's size in square metres on the ellipsoid, holes taken out; NULL for points and lines"),
        shape("perimeter", 0, "perimeter()", "the length of an area's edges in metres on the ellipsoid, holes' edges too; NULL for points and lines"),
        shape("x", 0, "x()", "a point's x in the layer's own CRS: the longitude, or metres east; of a line or an area that of its middle"),
        shape("y", 0, "y()", "a point's y in the layer's own CRS: the latitude, or metres north; of a line or an area that of its middle"),
        shape("longitude", 0, "longitude()", "a point's longitude in degrees (CGCS2000), whatever the layer's CRS; of a line or an area that of its middle"),
        shape("latitude", 0, "latitude()", "a point's latitude in degrees (CGCS2000), whatever the layer's CRS; of a line or an area that of its middle"),
        shape("distance_to", 2, "distance_to(114.3, 30.6) < 500", "metres on the ellipsoid from the feature's nearest place to the position (x, y) given in the layer's CRS, east or longitude first; 0 within an area"),
        shape("azimuth_to", 2, "azimuth_to(114.3, 30.6)", "the direction from the feature (its middle) to the position (x, y) in the layer's CRS, in degrees clockwise from true north, 0 to 360"),
        shape("in_area", 1, "in_area('工作区')", "1 when the feature lies in an area of the layer named (saved features, whatever its filter), else 0; a line or an area goes by a place on it near its middle", layer = true),
        shape("distance_to_layer", 1, "distance_to_layer('断层') < 200", "metres from the closest place of the feature to the nearest saved feature of the layer named; 0 where they meet; of the feature's own layer, the nearest other one", layer = true),
        own("regex_match", Group.TEXT, 2..2, "regex_match(\"岩性\", '^灰|^白')", "1 when the text has a part that the regular expression fits, else 0"),
        own("regex_extract", Group.TEXT, 2..3, "regex_extract(\"样号\", '[0-9]+')", "the first part of the text that the regular expression fits; with a third argument, that group of it"),
        own("regex_replace", Group.TEXT, 3..3, "regex_replace(\"样号\", '[ -]', '')", "the text with every part that the regular expression fits replaced (\$1 for its first group)"),
        own("to_number", Group.TEXT, 1..1, "to_number(\"品位\") > 0.5", "the number a text is, also in full-width digits; NULL when it is no number, such as <0.05"),
        sqlite("length", Group.TEXT, 1..1, "length(\"描述\") > 10", "how many characters a text has"),
        sqlite("substr", Group.TEXT, 2..3, "substr(\"样号\", 1, 3)", "part of a text: from which character (1 the first), how many"),
        sqlite("replace", Group.TEXT, 3..3, "replace(\"岩性\", '（', '(')", "a text with each of one piece in it replaced by another"),
        sqlite("trim", Group.TEXT, 1..1, "trim(\"点名\")", "a text without the spaces before and after it"),
        sqlite("upper", Group.TEXT, 1..1, "upper(\"样号\")", "a text with a to z as capitals"),
        sqlite("coalesce", Group.TEXT, 2..9, "coalesce(\"岩性\", '未定')", "the first of its arguments that is not empty (NULL)"),
        sqlite("round", Group.MATH, 1..2, "round(\"品位\", 2)", "a number rounded to so many decimals, none unless given"),
        own("floor", Group.MATH, 1..1, "floor(\"深度\")", "the whole number at or below"),
        own("ceil", Group.MATH, 1..1, "ceil(\"深度\")", "the whole number at or above"),
        own("trunc", Group.MATH, 1..1, "trunc(\"深度\")", "a number without its decimals"),
        sqlite("abs", Group.MATH, 1..1, "abs(\"高差\")", "a number without its sign"),
        sqlite("min", Group.MATH, 2..9, "min(\"倾角\", 90)", "the least of its arguments"),
        sqlite("max", Group.MATH, 2..9, "max(\"厚度\", 0)", "the greatest of its arguments"),
        own("sqrt", Group.MATH, 1..1, "sqrt(area())", "the square root"),
        own("power", Group.MATH, 2..2, "power(\"半径\", 2)", "the first argument to the power of the second"),
        own("exp", Group.MATH, 1..1, "exp(\"值\")", "e to the power of a number"),
        own("ln", Group.MATH, 1..1, "ln(\"含量\")", "the natural logarithm"),
        own("log10", Group.MATH, 1..1, "log10(\"含量\")", "the logarithm to base 10"),
        own("sin", Group.MATH, 1..1, "sin(radians(\"倾角\"))", "the sine of an angle in radians: put radians() round one in degrees"),
        own("cos", Group.MATH, 1..1, "cos(radians(\"倾角\"))", "the cosine of an angle in radians"),
        own("tan", Group.MATH, 1..1, "tan(radians(\"倾角\"))", "the tangent of an angle in radians"),
        own("asin", Group.MATH, 1..1, "degrees(asin(\"比值\"))", "the angle, in radians, of a sine"),
        own("acos", Group.MATH, 1..1, "degrees(acos(\"比值\"))", "the angle, in radians, of a cosine"),
        own("atan", Group.MATH, 1..1, "degrees(atan(\"坡比\"))", "the angle, in radians, of a tangent"),
        own("atan2", Group.MATH, 2..2, "degrees(atan2(\"dy\", \"dx\"))", "the angle, in radians, of a direction by its y and x"),
        own("radians", Group.MATH, 1..1, "radians(\"倾角\")", "degrees as radians"),
        own("degrees", Group.MATH, 1..1, "degrees(atan(\"坡比\"))", "radians as degrees"),
        own("pi", Group.MATH, 0..0, "pi() * power(\"半径\", 2)", "3.14159..."),
        own("today", Group.DATE, 0..0, "\"日期\" = today()", "today's date on this phone, as 2026-12-24"),
        own("date_add", Group.DATE, 3..3, "date_add(\"日期\", 7, 'day')", "a date, or a date and time, so many days, weeks, months, years, hours or minutes later (earlier with a minus); a month from 31 January is the last of February"),
        own("days_between", Group.DATE, 2..2, "days_between(\"日期\", today()) > 30", "how many days from the first date to the second"),
        own("year", Group.DATE, 1..1, "year(\"日期\") = 2026", "a date's year, on this phone's clock when it has a time"),
        own("month", Group.DATE, 1..1, "month(\"日期\")", "a date's month, 1 to 12"),
        own("day", Group.DATE, 1..1, "day(\"日期\")", "a date's day of the month"),
    )

    /**
     * What to type for [function], and where the cursor then goes in it: after
     * one that takes nothing, between the quotes of one that takes a layer's
     * name, and else at its first argument, with the commas there already.
     */
    fun typed(function: Function): Pair<String, Int> = when {
        function.args.last == 0 -> "${function.name}()".let { it to it.length }
        function.layer -> "${function.name}('')" to function.name.length + 2
        else -> "${function.name}(${", ".repeat(function.args.first - 1)})" to function.name.length + 1
    }

    /** A field's [name] as an expression has it. */
    fun fieldName(name: String): String = "\"" + name.replace("\"", "\"\"") + "\""

    /** GeoCrew's own functions, by name. */
    val OWN: Map<String, Function> = ALL.filter { it.own }.associateBy { it.name }

    /**
     * What [name], one of [OWN] that goes by no geometry, gives for [args]
     * (null, a Long, a Double or a String each): one of those. [today] and
     * [zone] are the phone's. Refused ([BadFunction]) for an argument no
     * feature's value could put right: a regular expression that is none, a
     * unit of time that is none.
     */
    fun of(name: String, args: List<Any?>, today: LocalDate, zone: ZoneId): Any? = when (name) {
        "pi" -> Math.PI
        "today" -> today.toString()
        "regex_match" -> pattern(name, args[1])?.let { p -> text(args[0])?.let { if (p.containsMatchIn(it)) 1L else 0L } }
        "regex_extract" -> pattern(name, args[1])?.let { p ->
            val group = if (args.size > 2) number(args[2])?.toInt() ?: return null else 0
            text(args[0])?.let { p.find(it)?.groups }?.let { if (group in it.indices) it[group]?.value else null }
        }
        "regex_replace" -> pattern(name, args[1])?.let { p ->
            val to = text(args[2]) ?: return null
            text(args[0])?.let {
                try {
                    p.replace(it, to)
                } catch (e: RuntimeException) {
                    throw BadFunction(BadFunction.PATTERN, "$name: ${e.message}") // $3 of an expression with two groups, say
                }
            }
        }
        "to_number" -> args[0]?.let { v -> if (v is String) Numbers.double(v) else v }
        "date_add" -> dateAdd(args)
        "days_between" -> dateOf(args[0], zone)?.let { a -> dateOf(args[1], zone)?.let { b -> ChronoUnit.DAYS.between(a, b) } }
        "year" -> dateOf(args[0], zone)?.year?.toLong()
        "month" -> dateOf(args[0], zone)?.monthValue?.toLong()
        "day" -> dateOf(args[0], zone)?.dayOfMonth?.toLong()
        else -> maths(name, args.map { number(it) ?: return null })
    }

    private fun maths(name: String, n: List<Double>): Any? {
        val value = when (name) {
            "floor" -> return whole(floor(n[0]))
            "ceil" -> return whole(ceil(n[0]))
            "trunc" -> return whole(truncate(n[0]))
            "sqrt" -> sqrt(n[0])
            "power" -> n[0].pow(n[1])
            "exp" -> exp(n[0])
            "ln" -> ln(n[0])
            "log10" -> log10(n[0])
            "sin" -> sin(n[0])
            "cos" -> cos(n[0])
            "tan" -> tan(n[0])
            "asin" -> asin(n[0])
            "acos" -> acos(n[0])
            "atan" -> atan(n[0])
            "atan2" -> atan2(n[0], n[1])
            "radians" -> Math.toRadians(n[0])
            "degrees" -> Math.toDegrees(n[0])
            else -> throw IllegalStateException("there is no function $name")
        }
        return value.takeIf { it.isFinite() }
    }

    private fun whole(x: Double): Any? = if (kotlin.math.abs(x) < 9e15) x.toLong() else x.takeIf { it.isFinite() }

    /** [v] as a number, as SQL would take it in a sum: a text only when it is one all through. */
    fun number(v: Any?): Double? = when (v) {
        is Number -> v.toDouble().takeIf { it.isFinite() }
        is String -> Numbers.double(v)
        else -> null
    }

    private fun text(v: Any?): String? = when (v) {
        null -> null
        is Double -> written(v)
        else -> v.toString()
    }

    /** A number as people write it: 30 rather than 30.0, and 36500123.456 rather than 3.6500123456E7, unless it is too long to read so. */
    fun written(v: Double): String {
        if (!v.isFinite() || v != 0.0 && kotlin.math.abs(v) !in 1e-12..1e18) return v.toString()
        return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()
    }

    private val patterns = object : LinkedHashMap<String, Regex>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Regex>?) = size > 20
    }

    private fun pattern(name: String, v: Any?): Regex? {
        val written = text(v) ?: return null
        return synchronized(patterns) {
            patterns.getOrPut(written) {
                try {
                    Regex(written)
                } catch (e: IllegalArgumentException) {
                    throw BadFunction(BadFunction.PATTERN, "$name: \"$written\" is not a regular expression: ${e.message?.lineSequence()?.firstOrNull()}")
                }
            }
        }
    }

    /**
     * [text], a date or a date and time as people and Excel write it
     * (2026/1/5, 2026.1.5 8:30, 2026年1月5日), as the app writes one:
     * 2026-01-05, 2026-01-05T08:30:00. Anything else as it is, without the
     * spaces round it.
     */
    fun date(text: String): String {
        val m = LOOSE.matchEntire(text.trim()) ?: return text.trim()
        val (year, month, day, hour, rest) = m.destructured
        return "$year-${month.padStart(2, '0')}-${day.padStart(2, '0')}" + if (hour.isEmpty()) "" else "T${hour.padStart(2, '0')}$rest" + if (rest.length == 3) ":00" else ""
    }

    private val LOOSE = Regex("""(\d{4})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})\s*日?(?:[T\s]\s*(\d{1,2})(:\d{2}.*))?""")

    // The day a date, or a date and time, falls on: one that says its offset from UTC, on the phone's own clock.
    private fun dateOf(v: Any?, zone: ZoneId): LocalDate? {
        val s = (v as? String)?.let(::date) ?: return null
        return try {
            if (s.length <= 10) LocalDate.parse(s) else offset(s)?.atZoneSameInstant(zone)?.toLocalDate() ?: LocalDateTime.parse(s.replace(' ', 'T')).toLocalDate()
        } catch (_: DateTimeException) {
            null
        }
    }

    private fun offset(s: String): OffsetDateTime? = try {
        OffsetDateTime.parse(s.replace(' ', 'T'))
    } catch (_: DateTimeException) {
        null
    }

    private val UNITS = mapOf(
        "day" to ChronoUnit.DAYS, "days" to ChronoUnit.DAYS, "天" to ChronoUnit.DAYS, "日" to ChronoUnit.DAYS, "week" to ChronoUnit.WEEKS, "weeks" to ChronoUnit.WEEKS, "周" to ChronoUnit.WEEKS,
        "month" to ChronoUnit.MONTHS, "months" to ChronoUnit.MONTHS, "月" to ChronoUnit.MONTHS, "year" to ChronoUnit.YEARS, "years" to ChronoUnit.YEARS, "年" to ChronoUnit.YEARS,
        "hour" to ChronoUnit.HOURS, "hours" to ChronoUnit.HOURS, "小时" to ChronoUnit.HOURS, "minute" to ChronoUnit.MINUTES, "minutes" to ChronoUnit.MINUTES, "分钟" to ChronoUnit.MINUTES,
    )

    private fun dateAdd(args: List<Any?>): String? {
        val unit = UNITS[(args[2] ?: return null).toString().trim().lowercase()] ?: throw BadFunction(BadFunction.UNIT, "date_add: the unit is 'day', 'week', 'month', 'year', 'hour' or 'minute'")
        val s = (args[0] as? String)?.let(::date) ?: return null
        val many = number(args[1])?.takeIf { kotlin.math.abs(it) < 1e9 } ?: return null
        // Half a day is twelve hours, for a time; a date alone goes by whole days, and months are not all as long.
        if (many % 1.0 != 0.0 && (unit.isTimeBased || s.length > 10) && unit <= ChronoUnit.WEEKS) return later(s, Math.round(many * unit.duration.seconds), ChronoUnit.SECONDS)
        return later(s, many.toLong(), unit)
    }

    // [s], a date or a date and time, [n] times [unit] later.
    private fun later(s: String, n: Long, unit: ChronoUnit): String? {
        return try {
            if (s.length <= 10) {
                val from = LocalDate.parse(s)
                // Hours of a day with no time: from its beginning, and then a time it is.
                if (unit.isTimeBased) from.atStartOfDay().plus(n, unit).format(PLAIN) else from.plus(n, unit).toString()
            } else {
                val fraction = '.' in s
                offset(s)?.plus(n, unit)?.format(if (fraction) DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX") else DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX"))
                    ?: LocalDateTime.parse(s.replace(' ', 'T')).plus(n, unit).format(PLAIN)
            }
        } catch (_: DateTimeException) {
            null
        }
    }

    private val PLAIN = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
}
