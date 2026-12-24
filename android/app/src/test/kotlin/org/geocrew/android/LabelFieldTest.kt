package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.style.LayerStyle
import org.geocrew.core.style.StyleColor as Color

class LabelFieldTest {
    // A layer with the template's name field and a rock type field.
    private val collection: JsonObject = Json.parseToJsonElement(
        """{"type": "FeatureCollection", "fields": [{"name": "点名", "type": "string"}, {"name": "岩性", "type": "string"}], "features": []}""",
    ).jsonObject

    @Test
    fun theNameFieldLabelsUntilAnotherIsChosen() {
        assertEquals("点名", labelField(LayerStyle(Color.Black), collection))
        assertEquals("岩性", labelField(LayerStyle(Color.Black, label = "岩性"), collection))
    }

    @Test
    fun aFeatureGoesByItsNameFieldElseByWhatTheMapShows() {
        val imported = Json.parseToJsonElement("""{"fields": [{"name": "name", "type": "string"}, {"name": "岩性", "type": "string"}], "features": []}""").jsonObject
        val point = Json.parseToJsonElement("""{"点名": "D014", "name": "D014", "岩性": "灰岩", "空": " "}""").jsonObject
        assertEquals("D014", featureName(point, collection, "岩性"), "its name, whatever labels it")
        assertEquals("D014", featureName(point, imported, "name"), "no name field of a template's: the label")
        assertNull(featureName(point, imported, null))
        assertNull(featureName(point, imported, "空"), "a blank one says nothing")
        assertNull(featureName(null, collection, "岩性"))
    }

    @Test
    fun labelsCanBeOff() {
        assertNull(labelField(LayerStyle(Color.Black, label = ""), collection))
    }

    @Test
    fun aFieldThatIsGoneLabelsNothing() {
        assertNull(labelField(LayerStyle(Color.Black, label = "产状"), collection))
    }

    @Test
    fun labelsShowTheFirstLineCutShort() {
        assertEquals("D001", MapLabels.shown("D001"))
        assertEquals("砂岩", MapLabels.shown("\n  砂岩  \n灰岩"))
        assertNull(MapLabels.shown(" \n "))
        val long = MapLabels.shown("x".repeat(100))!!
        assertEquals(40, long.length)
        assertEquals('…', long.last())
    }
}
