package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class StatisticsTest {
    @Test
    fun statisticsShowSixDigitsAndNeverLoseTheWholePart() {
        assertEquals("12.3457", statText(12.345678))
        assertEquals("1234568", statText(1_234_567.89))
        assertEquals("0.000123", statText(0.000123))
        assertEquals("0.1", statText(0.1))
        assertEquals("40", statText(40.0))
        assertEquals("-7.5", statText(-7.5))
        assertEquals("0", statText(0.0))
    }

    @Test
    fun aNumberFieldHasItsNumberRowsAndATextFieldNot() {
        val dips = Json.parseToJsonElement(
            """{"features": 4, "empty": 1, "numbers": {"count": 3, "min": 30, "max": 50, "sum": 120, "mean": 40, "median": 40, "sd": 10},
                "distinct": 3, "common": []}""",
        ).jsonObject
        val rows = statRows(dips)
        assertEquals(
            listOf(
                R.string.stats_features, R.string.stats_empty, R.string.stats_numbers, R.string.stats_min, R.string.stats_max,
                R.string.stats_sum, R.string.stats_mean, R.string.stats_median, R.string.stats_sd, R.string.stats_distinct,
            ),
            rows.map { it.first },
        )
        assertEquals("10", rows.single { it.first == R.string.stats_sd }.second)

        // One number has no spread: no sd row.
        val one = Json.parseToJsonElement("""{"features": 1, "empty": 0, "numbers": {"count": 1, "min": 7, "max": 7, "sum": 7, "mean": 7, "median": 7, "sd": null}, "distinct": 1}""").jsonObject
        assertEquals(false, statRows(one).any { it.first == R.string.stats_sd })

        val rocks = Json.parseToJsonElement("""{"features": 4, "empty": 0, "distinct": 2, "common": []}""").jsonObject
        assertEquals(listOf(R.string.stats_features, R.string.stats_empty, R.string.stats_distinct), statRows(rocks).map { it.first })
    }
}
