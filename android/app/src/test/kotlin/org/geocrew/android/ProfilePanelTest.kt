package org.geocrew.android

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What of a layer, as layer.features gives it, goes into its profile's chart. */
class ProfilePanelTest {
    private fun layer(fields: String, vararg features: String) =
        Json.parseToJsonElement("""{"fields": [$fields], "features": [${features.joinToString()}]}""").jsonObject

    private fun point(properties: String, x: Double? = 100.0) =
        """{"geometry": ${x?.let { """{"type": "Point", "coordinates": [$it, 30.0]}""" }}, "properties": {$properties}}"""

    private val fields = """{"name": "备注", "type": "string"}, {"name": "里程_米", "type": "real"}, {"name": "高程_1", "type": "real"}"""

    @Test
    fun aLinesPartsStandApartWithTheirGapsAndPlaces() {
        val profile = profileOf(
            layer(
                fields,
                point(""""备注": "老", "里程_米": 0, "高程_1": 512.5""", 100.0),
                point(""""备注": null, "里程_米": 50, "高程_1": null""", 100.1), // off the DEM
                point(""""备注": null, "里程_米": 75.5, "高程_1": -3""", 100.2),
                point(""""备注": null, "里程_米": 0, "高程_1": 9""", 101.0), // the line's second part
                point(""""备注": null, "里程_米": 20, "高程_1": 8""", null),
            ),
        )!!
        assertEquals(listOf(listOf(0.0, 50.0, 75.5), listOf(0.0, 20.0)), profile.sections.map { s -> s.map { it.chainage } })
        assertEquals(listOf(listOf(512.5, null, -3.0), listOf(9.0, 8.0)), profile.sections.map { s -> s.map { it.height } })
        assertEquals(100.2 to 30.0, profile.places[profile.sections[0][2].index])
        assertEquals(101.0 to 30.0, profile.places[profile.sections[1][0].index])
        assertNull(profile.places[profile.sections[1][1].index])
    }

    @Test
    fun pointsWithoutAChainageAreLeftOutAndTheRestKeepTheirPlaces() {
        val profile = profileOf(layer(fields, point(""""里程_米": null, "高程_1": 5""", 99.0), point(""""里程_米": 10, "高程_1": 6""", 100.0)))!!
        val only = profile.sections.single().single()
        assertEquals(10.0, only.chainage, 0.0)
        assertEquals(100.0 to 30.0, profile.places[only.index])
    }

    @Test
    fun aLayerThatIsNoProfileHasNoChart() {
        // Chainages alone, as "points along a line" gives them; heights typed as text; no layer yet.
        assertNull(profileOf(layer("""{"name": "里程_米", "type": "real"}""", point(""""里程_米": 0"""))))
        assertNull(profileOf(layer("""{"name": "里程_米", "type": "real"}, {"name": "高程", "type": "string"}""", point(""""里程_米": 0, "高程": "12""""))))
        assertNull(profileOf(null))
        assertNull(profileFields(listOf(FormField("孔深", "real"), FormField("高程", "real"))))
        assertEquals("chainage_m2" to "elevation", profileFields(listOf(FormField("chainage_m2", "real"), FormField("elevation", "integer"))))
    }
}
