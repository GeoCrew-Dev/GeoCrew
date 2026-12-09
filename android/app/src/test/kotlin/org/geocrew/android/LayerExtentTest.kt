package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class LayerExtentTest {
    @Test
    fun cornersAreToSixPlacesInDegreesAndTwoInMetres() {
        assertEquals("114.300000, 30.600000" to "114.400000, 30.750000", cornerTexts(listOf(114.3, 30.6, 114.4, 30.75)))
        assertEquals("38500123.46, 3400000.00" to "38501000.00, 3401234.50", cornerTexts(listOf(38_500_123.456, 3_400_000.0, 38_501_000.0, 3_401_234.5)))
    }

    @Test
    fun aLayersSourceIsTheFileItCameFrom() {
        assertEquals("资料.gpkg: 剖面", layerSource(Json.parseToJsonElement("""{"name": "剖面", "source": "资料.gpkg: 剖面"}""").jsonObject))
        assertNull(layerSource(Json.parseToJsonElement("""{"name": "新建"}""").jsonObject), "made here")
        assertNull(layerSource(Json.parseToJsonElement("""{"source": " "}""").jsonObject))
        assertNull(layerSource(null), "info not read")
    }
}
