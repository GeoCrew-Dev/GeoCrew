package org.geocrew.core.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.style.StyleLoss.Kind

class StyleFitTest {
    private val red = StyleColor(0xFFE53935.toInt())
    private val blue = StyleColor(0xFF1E88E5.toInt())
    private val fields = mapOf("岩性" to "string", "深度" to "real")

    private fun fit(style: LayerStyle, usable: (String) -> Boolean = { true }) = style.fittedTo(fields, attitudes = false, usable)

    @Test
    fun whatTheLayerHasTheFieldsForGoesOverWhole() {
        val style = LayerStyle(
            red, size = 9f, field = "岩性", classes = listOf(StyleClass("灰岩", blue, 1.5f, Look(line = LineKind.DASH, pattern = "limestone"))),
            label = "深度", stroke = blue, labelHalo = red, labelOffset = 3f to -4f, zoom = 11, pattern = "sand",
        )
        val fitted = fit(style)
        assertEquals(style, fitted.style)
        assertEquals(emptyList(), fitted.lost)
        val ranges = LayerStyle(red, field = "深度", ranges = listOf(StyleRange(0.0, 5.0, blue)), method = BreakMethod.MANUAL, label = "")
        assertEquals(ranges, fit(ranges).style)
    }

    @Test
    fun whatNeedsAFieldThatIsNotThereGoesAndIsSaid() {
        val gone = fit(LayerStyle(red, size = 9f, field = "时代", classes = listOf(StyleClass("P", blue)), label = "点号"))
        assertEquals(LayerStyle(red, size = 9f), gone.style, "its size and colour are kept")
        assertEquals(listOf(StyleLoss(Kind.FIELD, "时代"), StyleLoss(Kind.LABEL, "点号")), gone.lost)
        // The field is there, but holds words: no value of it would fall in a range.
        val words = fit(LayerStyle(red, field = "岩性", ranges = listOf(StyleRange(0.0, 5.0, blue)), method = BreakMethod.EQUAL))
        assertEquals(LayerStyle(red), words.style)
        assertEquals(listOf(StyleLoss(Kind.NOT_NUMBERS, "岩性")), words.lost)
        assertEquals(false, fit(LayerStyle(red, attitude = true)).style.attitude)
    }

    @Test
    fun rulesTheLayerCannotUseGoAndTheOthersKeepTheirOrder() {
        fun rule(where: String) = StyleRule(where, blue, name = where)
        val style = LayerStyle(red, rules = listOf(rule("a"), rule("时代 = 1"), rule("b")), labelExpr = "时代 || 1", label = "点号")
        val some = fit(style) { "时代" !in it }
        assertEquals(listOf("a", "b"), some.style.rules!!.map { it.where })
        assertNull(some.style.labelExpr)
        assertEquals(listOf(StyleLoss(Kind.RULES, count = 1), StyleLoss(Kind.LABEL_WORDS), StyleLoss(Kind.LABEL, "点号")), some.lost)
        // None left: one colour, not a style of rules without rules, which cannot be kept.
        val none = fit(style) { false }
        assertEquals(StyleMode.SINGLE, none.style.mode)
        assertEquals(3, none.lost.first().count)
        // The label field behind an expression in use says nothing on the map: that it is not there is no loss to tell.
        assertEquals(listOf(StyleLoss(Kind.RULES, count = 1)), fit(style.copy(labelExpr = "1")) { "时代" !in it }.lost)
    }

    @Test
    fun aFileGivesBackTheStyle() {
        val style = LayerStyle(red, size = 7.3f, width = 1.1f, fill = 0.35f, rules = listOf(StyleRule("\"岩性\" = '灰岩'", blue, 1.5f, "灰岩", Look(size = 8.2f))), labelExpr = "\"岩性\"", labelOffset = 1.2f to 0f)
        val text = StyleFile("地层", "POLYGON", style).text()
        assertTrue("7.3" in text && "7.30" !in text, "numbers are written as they were chosen: $text")
        for (t in listOf(text, "\uFEFF$text")) {
            val read = StyleFile.of(t)
            assertEquals(style, read.style)
            assertEquals("地层" to "POLYGON", read.layer to read.geometry)
        }
        // As a newer version of the app might write it: what is not known is left out.
        assertEquals(style, StyleFile.of(text.replace("\"fill\"", "\"glow\": {\"a\": 1}, \"fill\"")).style)
    }

    @Test
    fun aFileThatIsNoneIsRefusedAndOneOutOfBoundsBroughtWithin() {
        fun problem(text: String) = assertFailsWith<StyleFile.Unreadable>(text) { StyleFile.of(text) }.problem
        for (t in listOf("", "{", "[]", "{}", """{"type": "FeatureCollection", "features": []}""", """{"geocrew_style": 1}""", """{"geocrew_style": 1, "style": "red"}""", "\u0000\u0001")) assertEquals(StyleFile.Problem.NOT_STYLE, problem(t), t)
        assertEquals(StyleFile.Problem.NEWER, problem("""{"geocrew_style": 2, "style": {}}"""))
        val wild = StyleFile.of("""{"geocrew_style": 1, "style": {"color": "red", "size": 900, "width": -3, "fill": 7, "label_size": 1, "field": "岩性", "classes": [{"value": "a", "color": "#1e88e5", "scale": 99}, {"value": "a", "color": "#e53935"}, 3]}}""").style
        val s = fit(wild).style
        assertEquals(listOf(30f, 0.5f, 1f, 8f), listOf(s.size, s.width, s.fill, s.labelSize))
        assertEquals(listOf(StyleClass("a", blue)), s.classes)
        assertEquals(LayerStyle(PALETTE.first()), fit(StyleFile.of("""{"geocrew_style": 1, "style": {}}""").style).style)
    }
}
