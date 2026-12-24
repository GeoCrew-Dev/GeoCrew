package org.geocrew.core.project

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class FunctionsTest {
    private fun of(name: String, vararg args: Any?) = Functions.of(name, args.toList(), LocalDate.of(2026, 12, 24), ZoneId.of("Asia/Shanghai"))

    /** Each function is worked out for one ordinary set of arguments; those of a shape are [ShapeValuesTest]'s. */
    @Test
    fun everyOwnFunctionGivesWhatItSays() {
        // The numbers by Python 3's math module.
        val expected = mapOf(
            of("floor", -2.5) to -3L, of("ceil", -2.5) to -2L, of("trunc", -2.7) to -2L, of("sqrt", 2L) to 1.4142135623730951, of("power", 2L, 10L) to 1024.0,
            of("exp", 1L) to 2.718281828459045, of("ln", 10L) to 2.302585092994046, of("log10", 1000L) to 3.0, of("atan2", 1L, -1L) to 2.356194490192345,
            of("sin", of("radians", 30L)) to 0.5, of("cos", of("radians", 60L)) to 0.5, of("tan", of("radians", 45L)) to 1.0,
            of("degrees", of("asin", 0.5)) to 30.0, of("degrees", of("acos", 0.5)) to 60.0, of("degrees", of("atan", 1L)) to 45.0, of("pi") to 3.141592653589793,
        )
        for ((got, want) in expected) if (want is Double) assertTrue(abs(got as Double - want) < 1e-12, "$got $want") else assertEquals(want, got)
        assertEquals(1L to 0L, of("regex_match", "灰白色灰岩", "^灰|^白") to of("regex_match", "页岩", "^灰|^白"))
        assertEquals("12" to "3", of("regex_extract", "ZK12-3", "[0-9]+") to of("regex_extract", "ZK12-3", "([0-9]+)-([0-9]+)", 2L))
        assertEquals("ZK123", of("regex_replace", "ZK 12-3", "[ -]", ""))
        assertEquals("3/12", of("regex_replace", "12-3", "(\\d+)-(\\d+)", "$2/$1"))
        assertEquals(0.31 to 12.5, of("to_number", " 0.31 ") to of("to_number", "１２．５"))
        assertEquals("2026-12-24", of("today"))
        assertEquals("2026-12-31", of("date_add", "2026-12-24", 7L, "day"))
        assertEquals(listOf("2027-02-28", "2028-02-29", "2026-01-28"), listOf(of("date_add", "2027-01-31", 1L, "month"), of("date_add", "2027-02-28", 12L, "月")?.let { of("date_add", it, 1L, "天") }, of("date_add", "2026-01-31", -3L, "days")))
        assertEquals("2026-12-23T04:31:01Z", of("date_add", "2026-12-23T04:01:01Z", 30L, "minute"))
        assertEquals("2026-12-23T05:01:01.250Z", of("date_add", "2026-12-23T04:01:01.250Z", 1L, "hour"))
        assertEquals(24L to -1L, of("days_between", "2026-12-01", "2026-12-25") to of("days_between", "2027-01-01", "2026-12-31"))
        // 17:30 in UTC is the next day in China.
        assertEquals(listOf<Any?>(2027L, 1L, 1L), listOf("year", "month", "day").map { of(it, "2026-12-31T17:30:00Z") })
        val tried = setOf("floor", "ceil", "trunc", "sqrt", "power", "exp", "ln", "log10", "atan2", "sin", "cos", "tan", "radians", "degrees", "asin", "acos", "atan", "pi",
            "regex_match", "regex_extract", "regex_replace", "to_number", "today", "date_add", "days_between", "year", "month", "day")
        assertEquals(Functions.OWN.values.filter { !it.shape }.map { it.name }.toSet(), tried, "a function added needs its example here")
    }

    @Test
    fun nothingComesOfNothingAndOfWhatIsNoNumberOrDate() {
        for (f in Functions.OWN.values.filter { !it.shape && it.args.first > 0 }) assertNull(of(f.name, *arrayOfNulls(f.args.first)), f.name)
        for (bad in listOf("<0.05", "", "12D", "1,500", "未测")) assertNull(of("to_number", bad), bad)
        assertNull(of("sqrt", -1L)); assertNull(of("ln", 0L)); assertNull(of("asin", 2L)); assertNull(of("power", 10L, 400L)); assertNull(of("floor", "abc"))
        assertEquals(3L, of("floor", "3.9"), "a text that is a number is taken as one")
        assertEquals(listOf<Any?>(5L, 5L, 5L, 24L), listOf("2026/1/5", "2026年1月5日", "2026-1-5 8:30", "2026/12/24").map { of("day", it) })
        assertEquals("2026-01-06", of("date_add", "2026/1/5", 1L, "day"))
        // Half a day of a time is twelve hours; of a day, none.
        assertEquals(listOf<Any?>("2026-01-06T06:00:00", "2026-01-06", "2026-01-05T01:30:00"), listOf(of("date_add", "2026-01-04T18:00:00", 1.5, "day"), of("date_add", "2026-01-05", 1.5, "day"), of("date_add", "2026-01-05", 1.5, "hour")))
        for (bad in listOf("2026/13/1", "2026-13-01", "昨天", "2026-02-30")) assertNull(of("day", bad), bad)
        assertNull(of("date_add", "2026-12-24", "很多", "day"))
        assertNull(of("regex_extract", "ZK12", "([0-9]+)", 5L))
        assertNull(of("regex_extract", "ZK", "[0-9]+"))
    }

    @Test
    fun whatNoFeatureCouldPutRightIsRefused() {
        assertFailsWith<BadFunction> { of("regex_match", "a", "(") }
        assertFailsWith<BadFunction> { of("regex_replace", "a", "a", "$1") }
        assertFailsWith<BadFunction> { of("date_add", "2026-12-24", 1L, "fortnight") }
    }

    /** What a tap puts in, the cursor at the bar: filled in there, it is a call the function takes. */
    @Test
    fun aTapPutsTheFunctionInWithTheCursorWhereItGoesOn() {
        fun typed(name: String) = Functions.typed(Functions.ALL.single { it.name == name }).let { (text, at) -> text.substring(0, at) + "|" + text.substring(at) }
        assertEquals(listOf("area()|", "in_area('|')", "sqrt(|)", "distance_to(|, )", "regex_replace(|, , )", "regex_extract(|, )"), listOf("area", "in_area", "sqrt", "distance_to", "regex_replace", "regex_extract").map(::typed))
        assertEquals("\"Au \"\"ppm\"\"\"", Functions.fieldName("Au \"ppm\""))
    }

    /** What the list shows can be typed as it stands: each example is one the function takes. */
    @Test
    fun theExamplesAreWrittenRight() {
        for (f in Functions.ALL) {
            assertTrue("${f.name}(" in f.example, f.example)
            val calls = Calls.of(f.example).calls
            assertEquals(f.own, calls.any { it.function == f }, f.example)
        }
        assertEquals(Functions.ALL.size, Functions.ALL.map { it.name }.toSet().size)
    }
}
