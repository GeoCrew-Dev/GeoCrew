package org.geocrew.android

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class GraduatedStyleTest {
    private fun features(vararg depths: Any?): JsonArray = Json.parseToJsonElement(
        depths.joinToString(",", "[", "]") { d -> """{"type": "Feature", "properties": {"depth": ${if (d is String) "\"$d\"" else d.toString()}}}""" },
    ).jsonArray

    private val red = Color(0xFFE53935)
    private val blue = Color(0xFF1E88E5)

    @Test
    fun equalRangesSpanTheValues() {
        val ranges = rangesFor(features(0, 10, 3, null, "x", 7), "depth", 2, BreakMethod.EQUAL, red, blue)
        assertEquals(listOf(0.0 to 5.0, 5.0 to 10.0), ranges.map { it.from to it.to })
        assertEquals(red, ranges.first().color, "the ramp starts at its first colour")
        assertEquals(blue, ranges.last().color, "and ends at its last")
    }

    @Test
    fun quantilesHoldAboutAsManyEach() {
        val ranges = rangesFor(features(1, 2, 3, 4, 100, 200), "depth", 2, BreakMethod.QUANTILE, red, blue)
        assertEquals(listOf(1.0 to 4.0, 4.0 to 200.0), ranges.map { it.from to it.to })
    }

    @Test
    fun naturalBreaksFallBetweenClusters() {
        val ranges = rangesFor(features(31, 2, 11, 1, 30, 12, 3, 10), "depth", 3, BreakMethod.NATURAL, red, blue)
        assertEquals(listOf(1.0 to 10.0, 10.0 to 30.0, 30.0 to 31.0), ranges.map { it.from to it.to })
        assertEquals(listOf(0, 0, 0, 1, 1, 1, 2, 2), listOf(1, 2, 3, 10, 11, 12, 30, 31).map { rangeOf(ranges, it.toDouble()) })
    }

    @Test
    fun naturalBreaksAskedForMoreGroupsThanValuesGiveOnePerValue() {
        assertEquals(listOf(2.0, 3.0), naturalBreaks(listOf(1.0, 2.0, 3.0), 5))
        assertEquals(emptyList(), naturalBreaks(listOf(4.0, 4.0), 1))
        val many = List(5000) { if (it < 2500) it % 7 / 10.0 else 100 + it % 5 / 10.0 }.sorted()
        assertEquals(listOf(100.0), naturalBreaks(many, 2), "a big field is sampled and still splits at its gap")
    }

    @Test
    fun oneValueMakesOneRangeAndNoneMakeNone() {
        assertEquals(listOf(5.0 to 5.0), rangesFor(features(5, 5), "depth", 4, BreakMethod.EQUAL, red, blue).map { it.from to it.to })
        assertEquals(emptyList(), rangesFor(features("a", null), "depth", 4, BreakMethod.EQUAL, red, blue))
    }

    @Test
    fun aValueFallsInItsRangeAndTheLastTakesItsEnd() {
        val ranges = listOf(StyleRange(0.0, 5.0, red), StyleRange(5.0, 10.0, blue))
        assertEquals(0, rangeOf(ranges, 0.0))
        assertEquals(1, rangeOf(ranges, 5.0))
        assertEquals(1, rangeOf(ranges, 10.0))
        assertNull(rangeOf(ranges, 10.5))
        assertNull(rangeOf(ranges, -1.0))
    }

    private fun properties(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test
    fun featuresTakeTheirRangesColour() {
        val style = LayerStyle(Color(0xFF757575), field = "depth", ranges = listOf(StyleRange(0.0, 5.0, red), StyleRange(5.0, 10.0, blue)))
        assertEquals(StyleMode.GRADUATED, style.mode)
        assertEquals("#e53935", style.mapColorFor(properties("""{"depth": 2.5}""")))
        assertEquals("#1e88e5", style.mapColorFor(properties("""{"depth": "7"}""")), "numbers kept as text too")
        assertEquals("#757575", style.mapColorFor(properties("""{"depth": 11}""")), "out of every range")
        assertEquals("#757575", style.mapColorFor(properties("""{"depth": "deep"}""")))
    }

    @Test
    fun aGraduatedStyleIsSavedWithItsRanges() {
        val json = LayerStyle(Color.Black, field = "depth", ranges = listOf(StyleRange(0.0, 5.5, red))).json()
        val range = json.getValue("ranges").jsonArray.single().jsonObject
        assertEquals("5.5", range.getValue("to").toString())
        assertNull(json["classes"])
        assertEquals("5.5", boundText(5.5))
        assertEquals("120", boundText(120.0))
        assertEquals("0.0001", boundText(0.0001), "small values keep their digits")
        assertEquals("3.33333", boundText(10.0 / 3))
    }

    @Test
    fun howTheRangesWereMadeIsKept() {
        val saved = LayerStyle(Color.Black, field = "depth", ranges = listOf(StyleRange(0.0, 5.5, red)), method = BreakMethod.NATURAL).json()
        assertEquals("natural", saved.getValue("method").jsonPrimitive.content)
        assertEquals(BreakMethod.NATURAL, styleOf(buildJsonObject { put("style", saved) }, Color.Black).method)
        assertNull(styleOf(buildJsonObject { put("style", LayerStyle(Color.Black).json()) }, Color.Black).method, "a style of one colour says none")
    }
}
