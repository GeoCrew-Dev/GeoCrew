package org.geocrew.core.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class LayerStyleTest {
    @Test
    fun labelSizeAndColourAreKeptAndDefaultsLeftOut() {
        val plain = LayerStyle(StyleColor.Red, label = "name")
        assertEquals(null, plain.json()["label_size"], "the default size is not written")
        assertEquals(null, plain.json()["label_color"], "nor the default colour")
        val big = plain.copy(labelSize = 17f, labelColor = StyleColor.Black)
        assertEquals(17.0, big.json()["label_size"]!!.jsonPrimitive.content.toDouble())
        assertEquals("#000000", big.json()["label_color"]!!.jsonPrimitive.content)
        val back = styleOf(JsonObject(mapOf("style" to big.json())), StyleColor.Blue)
        assertEquals(17f, back.labelSize)
        assertEquals(StyleColor.Black, back.labelColor)
        val none = styleOf(JsonObject(mapOf("style" to plain.json())), StyleColor.Blue)
        assertEquals(LayerStyle.DEFAULT_LABEL_SIZE, none.labelSize)
        assertEquals(LayerStyle.DEFAULT_LABEL_COLOR, none.labelColor)
        assertEquals(0, none.labelZoom, "labels show always unless the style says")
        assertEquals(null, plain.json()["label_zoom"])
        val closer = plain.copy(labelZoom = 11)
        assertEquals(11, closer.json()["label_zoom"]!!.jsonPrimitive.content.toInt())
        assertEquals(11, styleOf(JsonObject(mapOf("style" to closer.json())), StyleColor.Blue).labelZoom)
        // The layer itself, likewise.
        assertEquals(0 to null, none.zoom to plain.json()["zoom"])
        assertEquals(14, styleOf(JsonObject(mapOf("style" to plain.copy(zoom = 14).json())), StyleColor.Blue).zoom)
    }

    private fun properties(rock: String): JsonObject = Json.parseToJsonElement("""{"rock": "$rock"}""").jsonObject

    @Test
    fun eachValueGetsAClassInNaturalOrder() {
        val classes = classesFor(listOf("砂岩", "灰岩", "层10", "层2"), emptyList())
        val values = classes.map { it.value }
        assertEquals(listOf("层2", "层10", "灰岩", "砂岩"), values, "in natural order, whichever is commonest")
        assertEquals(4, classes.map { it.color }.toSet().size, "each its own colour")
    }

    @Test
    fun theValuesOfAFieldAreReadAsTheLayerGivesThem() {
        val out = Json.parseToJsonElement("""{"layer": "点", "field": "rock", "values": [{"value": "砂岩", "count": 9}, {"value": "012", "count": 2}], "distinct": 250}""").jsonObject
        assertEquals(ValuesFound(listOf("砂岩", "012"), 250), valuesFound(out))
        assertEquals(ValuesFound(emptyList(), 0), valuesFound(JsonObject(emptyMap())), "nothing read")
    }

    @Test
    fun valuesPastTheMostGoToOtherAndAreCounted() {
        // The commonest first, one past the most, of 250 in all: the last goes without, though its name sorts first.
        val found = ValuesFound(List(MAX_CLASSES) { "层$it" } + "层", 250)
        val classes = classesFor(found.commonest, emptyList())
        assertEquals(MAX_CLASSES, classes.size)
        assertEquals(false, classes.any { it.value == "层" })
        assertEquals(150, valuesLeftOut(found, classes))
        assertEquals(1, valuesLeftOut(found.copy(distinct = 101), classes))
        assertEquals(0, valuesLeftOut(ValuesFound(listOf("砂岩"), 1), classesFor(listOf("砂岩"), emptyList())))
        // A class kept for a value no feature has any more takes nothing off what is left out, as long as all are listed.
        assertEquals(1, valuesLeftOut(ValuesFound(listOf("砂岩", "灰岩"), 2), listOf(StyleClass("没有了", StyleColor.Black), StyleClass("砂岩", StyleColor.Black))))
    }

    @Test
    fun keptClassesStayAsTheyWereAndNewValuesFollow() {
        val kept = listOf(StyleClass("灰岩", StyleColor.Black))
        val classes = classesFor(listOf("砂岩", "灰岩"), kept)
        assertEquals(listOf("灰岩", "砂岩"), classes.map { it.value })
        assertEquals(StyleColor.Black, classes.first().color)
    }

    @Test
    fun featuresTakeTheirValuesColourOrTheLayers() {
        val style = LayerStyle(StyleColor(0xFF757575), field = "rock", classes = listOf(StyleClass("砂岩", StyleColor(0xFFE53935))))
        assertEquals("#e53935", style.mapColorFor(properties("砂岩")))
        assertEquals("#757575", style.mapColorFor(properties("灰岩")))
        assertEquals("#757575", style.mapColorFor(null))
        assertEquals("#757575", LayerStyle(StyleColor(0xFF757575)).mapColorFor(properties("砂岩")))
    }

    @Test
    fun aCategorizedStyleIsSavedWithItsClasses() {
        val json = LayerStyle(StyleColor(0xFF757575), field = "rock", classes = listOf(StyleClass("砂岩", StyleColor(0xFFE53935)))).json()
        assertEquals("rock", json.getValue("field").jsonPrimitive.content)
        assertEquals("#e53935", json.getValue("classes").jsonArray.single().jsonObject.getValue("color").jsonPrimitive.content)
        assertEquals(null, LayerStyle(StyleColor.Black).json()["field"])
    }

    @Test
    fun aClassCanBeDrawnBiggerOrSmallerThanItsLayer() {
        val style = LayerStyle(
            StyleColor(0xFF757575), size = 6f, width = 3f, field = "rock",
            classes = listOf(StyleClass("砂岩", StyleColor(0xFFE53935), 2f), StyleClass("灰岩", StyleColor(0xFF1E88E5))),
        )
        assertEquals(12f, style.sizeFor(properties("砂岩")))
        assertEquals(6f, style.widthFor(properties("砂岩")))
        assertEquals(6f, style.sizeFor(properties("灰岩")), "a class without its own size keeps the layer's")
        assertEquals(3f, style.widthFor(properties("页岩")), "so does a value with no class")
        assertEquals(6f, style.sizeFor(null))

        val saved = style.json().getValue("classes").jsonArray
        assertEquals(2.0, saved[0].jsonObject.getValue("scale").jsonPrimitive.content.toDouble())
        assertEquals(null, saved[1].jsonObject["scale"], "left out when it is the layer's")
        val read = styleOf(buildJsonObject { put("style", style.json()) }, StyleColor.Black)
        assertEquals(listOf(2f, null), read.classes.map { it.scale }, "read back as saved")
        val wild = Json.parseToJsonElement("""{"style": {"field": "rock", "classes": [{"value": "a", "color": "#000000", "scale": 40}]}}""").jsonObject
        assertEquals(null, styleOf(wild, StyleColor.Black).classes.single().scale, "a size past what the action takes is the layer's")
    }

    @Test
    fun theClassSizeGoesRoundItsChoices() {
        // The first choice is null (the layer's own), so the round is walked by hand.
        val round = mutableListOf(CLASS_SCALES.first())
        repeat(CLASS_SCALES.size - 1) { round += nextScale(round.last()) }
        assertEquals(CLASS_SCALES, round)
        assertEquals(CLASS_SCALES.first(), nextScale(CLASS_SCALES.last()))
        assertEquals(CLASS_SCALES.first(), nextScale(3.3f), "one not listed starts over")
        assertEquals(listOf("×1", "×0.6", "×1.5", "×2"), CLASS_SCALES.map(::scaleText))
    }

    @Test
    fun anAttitudeSymbolIsSavedOnlyWhenOnAndReadBack() {
        assertEquals(null, LayerStyle(StyleColor(0xFF757575)).json()["attitude"], "off by default, and left out")
        val on = LayerStyle(StyleColor(0xFF757575), attitude = true).json()
        assertEquals("true", on.getValue("attitude").jsonPrimitive.content)
        val layer = Json.parseToJsonElement("""{"style": $on}""").jsonObject
        assertEquals(true, styleOf(layer, StyleColor.Black).attitude)
        assertEquals(false, styleOf(Json.parseToJsonElement("""{"style": {"attitude": "true"}}""").jsonObject, StyleColor.Black).attitude, "only a true")
    }

    @Test
    fun aFeaturesColourIsItsClasssOrItsRangesOrTheLayers() {
        val red = StyleColor(0xFFE53935)
        val grey = StyleColor(0xFF757575)
        val byValue = LayerStyle(grey, field = "rock", classes = listOf(StyleClass("砂岩", red)))
        assertEquals(red, byValue.colorFor(properties("砂岩")))
        assertEquals(grey, byValue.colorFor(properties("灰岩")))
        val byRange = LayerStyle(grey, field = "rock", ranges = listOf(StyleRange(0.0, 10.0, red)))
        assertEquals(red, byRange.colorFor(properties("5")))
        assertEquals(grey, byRange.colorFor(properties("50")))
        assertEquals(grey, LayerStyle(grey).colorFor(properties("砂岩")))
    }
}
