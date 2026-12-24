package org.geocrew.android

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.style.LayerStyle
import org.geocrew.core.style.MAX_RULES
import org.geocrew.core.style.StyleColor as Color
import org.geocrew.core.style.StyleMode
import org.geocrew.core.style.StyleRule
import org.geocrew.core.style.nextRuleColor
import org.geocrew.core.style.ruleBroken
import org.geocrew.core.style.styleOf
import org.junit.Test

// A style by rules (ADR 0006): which rule a feature meets the project says, and here it is drawn by it.
class RuleStyleTest {
    private val grey = Color(0xFF757575)
    private val red = Color(0xFFE53935)
    private val blue = Color(0x801E88E5)
    private val style = LayerStyle(
        grey, size = 6f, width = 3f,
        rules = listOf(StyleRule("\"深度\" > 10", red, scale = 1.5f, name = "深的"), StyleRule("\"岩性\" = '灰岩'", blue)),
    )

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun feature(rule: String) = json("""{"type": "Feature", "id": 7, "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001", "rule": "not this"}$rule}""")

    @Test
    fun aFeatureIsDrawnByItsRuleAndTheRestAsTheLayer() {
        assertEquals(StyleMode.RULES, style.mode)
        val none = JsonObject(emptyMap())
        assertEquals(listOf(red, blue, grey, grey), listOf(0, 1, null, 2).map { style.colorFor(none, it) }, "a place past the last is of rules just taken away")
        assertEquals(listOf("#e53935", "rgba(30, 136, 229, 0.502)", "#757575", "#757575"), listOf(0, 1, null, 2).map { style.mapColorFor(none, it) })
        assertEquals(listOf(9f, 6f, 6f), listOf(0, 1, null).map { style.sizeFor(none, it) })
        assertEquals(listOf(4.5f, 3f, 3f), listOf(0, 1, null).map { style.widthFor(none, it) })
        // Every look a point can have, for the pictures of other shapes to be there.
        assertEquals(setOf(grey.toArgb() to 6f, red.toArgb() to 9f, blue.toArgb() to 6f), style.pointLooks())
    }

    @Test
    fun theMapTakesTheRuleOfTheFeatureNotAFieldOfThatName() {
        val drawn = tagged(feature(""", "rule": 0"""), "a", style, 1.0)
        assertNull(drawn["rule"], "not for the map")
        fun JsonObject.shown(key: String) = getValue("properties").jsonObject.getValue(key).jsonPrimitive.content
        assertEquals("#e53935" to 9.0, drawn.shown(FEATURE_COLOR) to drawn.shown(SIZE).toDouble())
        val rest = tagged(feature(""), "a", style, 1.0)
        assertEquals("#757575" to 6.0, rest.shown(FEATURE_COLOR) to rest.shown(SIZE).toDouble())
        assertEquals("not this", rest.shown("rule"))
        // A style of another kind takes no notice of a rule left from before.
        assertEquals("#757575", tagged(feature(""", "rule": 0"""), "a", LayerStyle(grey), 1.0).shown(FEATURE_COLOR))
    }

    @Test
    fun aStyleByRulesIsSavedAndReadTheSame() {
        val saved = style.json()
        assertNull(saved["field"])
        assertEquals(style, styleOf(JsonObject(mapOf("style" to saved)), Color.Black))
        // One that cannot be read keeps its place, or the features of the next would take its colour.
        val odd = styleOf(json("""{"style": {"kind": "rules", "color": "#757575", "rules": ["?", {"where": "1", "color": "#e53935", "scale": 40}]}}"""), Color.Black)
        assertEquals(listOf(grey to null, red to null), odd.rules!!.map { it.color to it.scale })
        assertEquals(StyleMode.SINGLE, styleOf(json("""{"style": {"color": "#757575", "rules": []}}"""), Color.Black).mode)
    }

    @Test
    fun aRuleWhoseFieldHasGoneIsSaid() {
        val fields = listOf("深度", "Au \"ppm\"")
        assertFalse(ruleBroken("\"深度\" > 10 AND \"Au \"\"ppm\"\"\" = '\"没有\"' AND \"fid\" > 3", fields), "a piece of text is no field")
        assertTrue(ruleBroken("\"埋深\" > 10", fields))
    }

    @Test
    fun aNewRuleTakesAColourNoOtherHas() {
        var rules = emptyList<StyleRule>()
        repeat(15) { rules = rules + StyleRule("1", nextRuleColor(rules, grey)) }
        assertEquals(15, rules.map { it.color }.toSet().size)
        assertFalse(grey in rules.map { it.color })
        repeat(MAX_RULES) { rules = rules + StyleRule("1", nextRuleColor(rules, grey)) }
        assertEquals(MAX_RULES + 15, rules.size)
    }
}
