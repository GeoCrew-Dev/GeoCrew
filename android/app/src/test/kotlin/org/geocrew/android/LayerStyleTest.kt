package org.geocrew.android

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class LayerStyleTest {
    @Test
    fun labelSizeAndColourAreKeptAndDefaultsLeftOut() {
        val plain = LayerStyle(Color.Red, label = "name")
        assertEquals(null, plain.json()["label_size"], "the default size is not written")
        assertEquals(null, plain.json()["label_color"], "nor the default colour")
        val big = plain.copy(labelSize = 17f, labelColor = Color.Black)
        assertEquals(17.0, big.json()["label_size"]!!.jsonPrimitive.content.toDouble())
        assertEquals("#000000", big.json()["label_color"]!!.jsonPrimitive.content)
        val back = styleOf(JsonObject(mapOf("style" to big.json())), Color.Blue)
        assertEquals(17f, back.labelSize)
        assertEquals(Color.Black, back.labelColor)
        val none = styleOf(JsonObject(mapOf("style" to plain.json())), Color.Blue)
        assertEquals(LayerStyle.DEFAULT_LABEL_SIZE, none.labelSize)
        assertEquals(LayerStyle.DEFAULT_LABEL_COLOR, none.labelColor)
        assertEquals(0, none.labelZoom, "labels show always unless the style says")
        assertEquals(null, plain.json()["label_zoom"])
        val closer = plain.copy(labelZoom = 11)
        assertEquals(11, closer.json()["label_zoom"]!!.jsonPrimitive.content.toInt())
        assertEquals(11, styleOf(JsonObject(mapOf("style" to closer.json())), Color.Blue).labelZoom)
    }

    private fun features(vararg rocks: String?): JsonArray = Json.parseToJsonElement(
        rocks.joinToString(",", "[", "]") { r -> """{"type": "Feature", "properties": {"rock": ${r?.let { "\"$it\"" } ?: "null"}}}""" },
    ).jsonArray

    private fun properties(rock: String): JsonObject = Json.parseToJsonElement("""{"rock": "$rock"}""").jsonObject

    @Test
    fun eachValueGetsAClassInNaturalOrder() {
        val classes = classesFor(features("砂岩", "灰岩", "砂岩", null, " ", "层10", "层2"), "rock", emptyList())
        val values = classes.map { it.value }
        assertEquals(setOf("层2", "层10", "灰岩", "砂岩"), values.toSet(), "blank and missing values are left to the layer's colour")
        assertEquals(4, values.size, "each value once")
        assert(values.indexOf("层2") < values.indexOf("层10")) { "numbers in natural order" }
        assertEquals(4, classes.map { it.color }.toSet().size, "each its own colour")
    }

    @Test
    fun valuesPastTheMostGoToOtherAndAreCounted() {
        val many = features(*Array(MAX_CLASSES + 3) { "层$it" }, null, " ")
        val classes = classesFor(many, "rock", emptyList())
        assertEquals(MAX_CLASSES, classes.size)
        assertEquals(3, valuesLeftOut(many, "rock", classes), "blank and missing values are not counted")
        assertEquals(0, valuesLeftOut(features("砂岩", "砂岩"), "rock", classesFor(features("砂岩"), "rock", emptyList())))
    }

    @Test
    fun keptClassesStayAsTheyWereAndNewValuesFollow() {
        val kept = listOf(StyleClass("灰岩", Color.Black))
        val classes = classesFor(features("砂岩", "灰岩"), "rock", kept)
        assertEquals(listOf("灰岩", "砂岩"), classes.map { it.value })
        assertEquals(Color.Black, classes.first().color)
    }

    @Test
    fun featuresTakeTheirValuesColourOrTheLayers() {
        val style = LayerStyle(Color(0xFF757575), field = "rock", classes = listOf(StyleClass("砂岩", Color(0xFFE53935))))
        assertEquals("#e53935", style.mapColorFor(properties("砂岩")))
        assertEquals("#757575", style.mapColorFor(properties("灰岩")))
        assertEquals("#757575", style.mapColorFor(null))
        assertEquals("#757575", LayerStyle(Color(0xFF757575)).mapColorFor(properties("砂岩")))
    }

    @Test
    fun aCategorizedStyleIsSavedWithItsClasses() {
        val json = LayerStyle(Color(0xFF757575), field = "rock", classes = listOf(StyleClass("砂岩", Color(0xFFE53935)))).json()
        assertEquals("rock", json.getValue("field").jsonPrimitive.content)
        assertEquals("#e53935", json.getValue("classes").jsonArray.single().jsonObject.getValue("color").jsonPrimitive.content)
        assertEquals(null, LayerStyle(Color.Black).json()["field"])
    }

    @Test
    fun anAttitudeSymbolIsSavedOnlyWhenOnAndReadBack() {
        assertEquals(null, LayerStyle(Color(0xFF757575)).json()["attitude"], "off by default, and left out")
        val on = LayerStyle(Color(0xFF757575), attitude = true).json()
        assertEquals("true", on.getValue("attitude").jsonPrimitive.content)
        val layer = Json.parseToJsonElement("""{"style": $on}""").jsonObject
        assertEquals(true, styleOf(layer, Color.Black).attitude)
        assertEquals(false, styleOf(Json.parseToJsonElement("""{"style": {"attitude": "true"}}""").jsonObject, Color.Black).attitude, "only a true")
    }

    @Test
    fun aFeaturesColourIsItsClasssOrItsRangesOrTheLayers() {
        val red = Color(0xFFE53935)
        val grey = Color(0xFF757575)
        val byValue = LayerStyle(grey, field = "rock", classes = listOf(StyleClass("砂岩", red)))
        assertEquals(red, byValue.colorFor(properties("砂岩")))
        assertEquals(grey, byValue.colorFor(properties("灰岩")))
        val byRange = LayerStyle(grey, field = "rock", ranges = listOf(StyleRange(0.0, 10.0, red)))
        assertEquals(red, byRange.colorFor(properties("5")))
        assertEquals(grey, byRange.colorFor(properties("50")))
        assertEquals(grey, LayerStyle(grey).colorFor(properties("砂岩")))
    }
}
