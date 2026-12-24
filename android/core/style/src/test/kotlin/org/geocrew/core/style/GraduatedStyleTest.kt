package org.geocrew.core.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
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

    private val red = StyleColor(0xFFE53935)
    private val blue = StyleColor(0xFF1E88E5)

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
        val style = LayerStyle(StyleColor(0xFF757575), field = "depth", ranges = listOf(StyleRange(0.0, 5.0, red), StyleRange(5.0, 10.0, blue)))
        assertEquals(StyleMode.GRADUATED, style.mode)
        assertEquals("#e53935", style.mapColorFor(properties("""{"depth": 2.5}""")))
        assertEquals("#1e88e5", style.mapColorFor(properties("""{"depth": "7"}""")), "numbers kept as text too")
        assertEquals("#757575", style.mapColorFor(properties("""{"depth": 11}""")), "out of every range")
        assertEquals("#757575", style.mapColorFor(properties("""{"depth": "deep"}""")))
    }

    @Test
    fun aGraduatedStyleIsSavedWithItsRanges() {
        val json = LayerStyle(StyleColor.Black, field = "depth", ranges = listOf(StyleRange(0.0, 5.5, red))).json()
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
        val saved = LayerStyle(StyleColor.Black, field = "depth", ranges = listOf(StyleRange(0.0, 5.5, red)), method = BreakMethod.NATURAL).json()
        assertEquals("natural", saved.getValue("method").jsonPrimitive.content)
        assertEquals(BreakMethod.NATURAL, styleOf(buildJsonObject { put("style", saved) }, StyleColor.Black).method)
        assertNull(styleOf(buildJsonObject { put("style", LayerStyle(StyleColor.Black).json()) }, StyleColor.Black).method, "a style of one colour says none")
    }
    @Test
    fun boundsTypedByHandMakeRangesWhenEachIsBigger() {
        val ramp = listOf(red, blue)
        val made = manualRanges(listOf("0", " 2.5", "40"), ramp)!!
        assertEquals(listOf(0.0 to 2.5, 2.5 to 40.0), made.map { it.from to it.to })
        assertEquals(listOf(red, blue), made.map { it.color })
        assertNull(manualRanges(listOf("0", "5", "5"), ramp), "each bigger than the one before")
        assertNull(manualRanges(listOf("10", "5", "20"), ramp))
        assertNull(manualRanges(listOf("0", "x", "20"), ramp), "numbers only")
        assertNull(manualRanges(listOf("0", "5"), ramp), "two ranges at least")
        assertNull(manualRanges((0..10).map { it.toString() }, ramp), "nine at most")
        // What there is, to change by hand: the first range's start, then each range's end.
        assertEquals(listOf("0", "2.5", "40"), boundsOf(made))
        assertEquals(emptyList<String>(), boundsOf(emptyList()))
        // Shortened, the outer bounds still hold the least and the greatest value; plain ones stay as they are.
        val long = listOf(StyleRange(-1.23456789, 0.3, red), StyleRange(0.3, 98765.4321, blue))
        assertEquals(listOf("-1.23457", "0.3", "98765.5"), boundsOf(long))
        assertEquals(listOf("0.3", "0.7"), boundsOf(listOf(StyleRange(0.3, 0.7, red))))
    }

    @Test
    fun aSavedStyleOpensWithTheRampItWasColouredAlong() {
        val plain = (0..4).map { StyleRange(it.toDouble(), it + 1.0, StyleColor.Unspecified) }
        for (preset in RampPreset.entries) {
            val ramp = presetRamp(preset, red)
            assertEquals(ramp.size, rampOf(recolored(plain, ramp), red).size, "$preset")
        }
        assertEquals(presetRamp(RampPreset.GREEN_YELLOW_RED, red), rampOf(recolored(plain, presetRamp(RampPreset.GREEN_YELLOW_RED, red)), red), "the yellow in the middle too")
        assertEquals(listOf(red, blue), rampOf(recolored(plain, listOf(red, blue)), red))
    }

    @Test
    fun aRampColoursAlongAllItsColours() {
        val green = StyleColor(0xFF00FF00)
        val ramp = listOf(red, green, blue)
        assertEquals(red, rampColor(ramp, 0f))
        assertEquals(green, rampColor(ramp, 0.5f))
        assertEquals(blue, rampColor(ramp, 1f))
        assertEquals(red, rampColor(listOf(red), 0.7f))
        // A new ramp leaves the bounds where they are.
        val ranges = listOf(StyleRange(0.0, 1.0, red), StyleRange(1.0, 3.0, red), StyleRange(3.0, 9.0, red))
        val again = recolored(ranges, ramp)
        assertEquals(ranges.map { it.from to it.to }, again.map { it.from to it.to })
        assertEquals(listOf(red, green, blue), again.map { it.color })
        // Ranges worked out from the values take every colour of the ramp too.
        assertEquals(listOf(red, green, blue), rangesFor(features(0, 3, 6, 9), "depth", 3, BreakMethod.EQUAL, ramp).map { it.color })
    }

    @Test
    fun readyMadeRampsGoFromTheirFirstColourToTheirLast() {
        val yellowMiddle = presetRamp(RampPreset.GREEN_YELLOW_RED, red)
        assertEquals(3, yellowMiddle.size)
        assertEquals(StyleColor(0xFFFFEB3B), yellowMiddle[1])
        val shades = presetRamp(RampPreset.SHADES, blue.copy(alpha = 0.5f))
        // From light to dark of the layer's own colour, without its see-through.
        assertEquals(listOf(1f, 1f), shades.map { it.alpha })
        assertTrue(luminance(shades.first()) > luminance(blue) && luminance(shades.last()) < luminance(blue))
        assertTrue(luminance(presetRamp(RampPreset.WHITE_BLACK, red).first()) > luminance(presetRamp(RampPreset.WHITE_BLACK, red).last()))
        // A style whose bounds were typed by hand says so, and reads back so.
        val style = LayerStyle(StyleColor(0xFF757575), field = "depth", ranges = listOf(StyleRange(0.0, 5.0, red), StyleRange(5.0, 10.0, blue)), method = BreakMethod.MANUAL)
        assertEquals("manual", style.json().getValue("method").jsonPrimitive.content)
        assertEquals(BreakMethod.MANUAL, styleOf(buildJsonObject { put("style", style.json()) }, StyleColor.Gray).method)
    }

    private fun luminance(c: StyleColor) = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue
}
