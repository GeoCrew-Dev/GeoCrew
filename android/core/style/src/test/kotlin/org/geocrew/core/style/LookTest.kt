package org.geocrew.core.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class LookTest {
    private val red = StyleColor(0xFFE53935.toInt())
    private val blue = StyleColor(0xFF1E88E5.toInt())
    private val black = StyleColor(0xFF000000.toInt())

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun of(style: LayerStyle) = styleOf(JsonObject(mapOf("style" to style.json())), black)

    @Test
    fun aClassSaysWhatItHasOfItsOwnAndTheLayerTheRest() {
        val style = LayerStyle(
            red, size = 8f, width = 2f, field = "类型", stroke = black,
            classes = listOf(
                StyleClass("断层", blue, look = Look(width = 5f, line = LineKind.DASH_DOT)),
                StyleClass("钻孔", blue, scale = 2f, look = Look(shape = PointShape.SQUARE, stroke = red)),
                StyleClass("大的", blue, scale = 2f, look = Look(size = 11f)),
            ),
        )
        fun drawn(value: String) = style.drawnFor(json("""{"类型": "$value"}"""))
        assertEquals(Drawn(blue, 8f, 5f, PointShape.CIRCLE, LineKind.DASH_DOT, black), drawn("断层"))
        assertEquals(Drawn(blue, 16f, 4f, PointShape.SQUARE, LineKind.SOLID, red), drawn("钻孔"), "a scale still counts for what the look leaves")
        assertEquals(11f, drawn("大的").size, "a size of its own wins over the scale")
        assertEquals(Drawn(red, 8f, 2f, PointShape.CIRCLE, LineKind.SOLID, black), drawn("别的"))
        assertEquals(style, of(style), "kept as it was")
    }

    @Test
    fun rangesAndRulesHaveThemToo() {
        val ranges = LayerStyle(red, field = "深度", ranges = listOf(StyleRange(0.0, 10.0, blue, Look(size = 4f)), StyleRange(10.0, 20.0, blue, Look(size = 12f, shape = PointShape.CROSS))))
        assertEquals(12f, ranges.sizeFor(json("""{"深度": 15}""")))
        assertEquals(ranges, of(ranges))
        val rules = LayerStyle(red, rules = listOf(StyleRule("1", blue, look = Look(line = LineKind.DOT, width = 1.5f))))
        assertEquals(LineKind.DOT, rules.drawnFor(null, 0).line)
        assertEquals(LineKind.SOLID, rules.drawnFor(null, null).line)
        assertEquals(rules, of(rules))
        assertEquals(listOf(red, blue), rules.looks().map { it.color })
    }

    @Test
    fun aStyleFromBeforeIsWrittenAndDrawnAsBefore() {
        val old = json("""{"color": "#e53935", "size": 8.0, "width": 3.0, "fill": 0.25, "field": "类型", "classes": [{"value": "断层", "color": "#1e88e5", "scale": 1.5}]}""")
        val style = styleOf(JsonObject(mapOf("style" to old)), black)
        assertEquals(old, style.json(), "nothing new is written that nobody chose")
        assertEquals(Drawn(blue, 12f, 4.5f, PointShape.CIRCLE, LineKind.SOLID, null), style.drawnFor(json("""{"类型": "断层"}""")))
    }

    @Test
    fun whatThisAppDoesNotKnowIsAsTheLayer() {
        val style = styleOf(
            json("""{"style": {"color": "#e53935", "line": "wavy", "stroke": "red", "label_offset": [3], "field": "a", "classes": [{"value": "x", "color": "#1e88e5", "size": 900, "shape": "star", "line": 3, "stroke": "#zz"}]}}"""),
            black,
        )
        assertEquals(LineKind.SOLID, style.line)
        assertNull(style.stroke)
        assertEquals(LayerStyle.NO_OFFSET, style.labelOffset)
        assertEquals(Look.PLAIN, style.classes.single().look)
    }

    @Test
    fun labelsKeepTheirHaloTheirPlaceAndTheirExpression() {
        val style = LayerStyle(red, labelHalo = StyleColor(0), labelOffset = 4f to -10.5f, labelExpr = "\"点号\" || ' ' || \"岩性\"", stroke = StyleColor(0), line = LineKind.DASH)
        assertEquals(style, of(style))
        assertEquals("K1 灰岩", labelOf(json("""{"id": 1, "label": "K1 灰岩"}""")))
        assertNull(labelOf(json("""{"id": 1}""")))
    }
}
