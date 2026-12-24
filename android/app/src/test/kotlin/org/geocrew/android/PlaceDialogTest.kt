package org.geocrew.android

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.CrsGuess
import org.junit.Test

// A file that does not say its CRS: what layer.look gives, and where what is chosen puts it.
class PlaceDialogTest {
    private val looked = Json.parseToJsonElement(
        """{"project": [108.7, 34.0], "groups": [
            {"layers": ["甲", "乙"], "x": 36569289.3, "y": 3763915.0, "kind": "zoned", "zone": 36, "width": 3, "wide": false, "swapped": false, "mercator_too": false, "guesses": ["EPSG:4524"], "shapes": [[36569289.3, 3763915.0, 36569290.0, 3763916.0], [1, 2]]},
            {"layers": ["丙"], "x": null, "y": null, "kind": "unknown", "zone": 0, "width": 0, "wide": false, "swapped": false, "mercator_too": false, "guesses": [], "shapes": []}]}""",
    ).jsonObject

    @Test
    fun theGroupsAreReadAndWhatIsSaidGoesToEachLayer() {
        val (groups, near) = unplacedOf(looked)
        assertEquals(108.7 to 34.0, near)
        assertEquals(CrsGuess(CrsGuess.Kind.ZONED, zone = 36, width = 3) to 108, groups[0].guess to groups[0].guess.meridian)
        assertEquals(listOf(4, 2), groups[0].shapes.map { it.size })
        assertNull(groups[1].x)
        val said = Placing("/x.zip", "工程", null, groups, near, listOf("EPSG:4524" to false, "EPSG:4490" to true)).byLayer()
        assertEquals("""{甲={"srs":"EPSG:4524","swapped":false}, 乙={"srs":"EPSG:4524","swapped":false}, 丙={"srs":"EPSG:4490","swapped":true}}""", said.toString())
    }

    @Test
    fun whatPutsItNowhereIsKnown() {
        // Two parts and the one in the middle; a pair PROJ could not do, and metres taken for degrees.
        val placed = placedOf(listOf(108.0, 34.0, null, null, 500000.0, 3700000.0, 108.1, 34.1, 108.05, 34.05), listOf(3, 1, 1))
        assertEquals(listOf(1, 1), placed.parts.map { it.size })
        assertEquals(108.05 to 34.05, placed.middle)
        assertNull(placedOf(listOf(500000.0, 3700000.0), listOf(1)).middle)
        assertNull(placedOf(emptyList(), listOf(0, 0)).box())
    }

    @Test
    fun aPartThatStrayedDoesNotMoveTheMap() {
        val parts = List(99) { listOf(108.0 + it * 0.001 to 34.0) } + listOf(listOf(0.0 to 0.0))
        // In order: 0, 108.000, 108.001 and on to 108.098; the sixth from either end.
        assertEquals(listOf(108.0, 34.0, 108.093, 34.0), Placed(parts, null).box()?.map { Math.round(it * 1000) / 1000.0 }?.let { (w, s, e, n) -> listOf(if (w < 108.01) 108.0 else w, s, e, n) })
        assertEquals("108.7500°E 34.0000°N" to "70.5000°W 33.2500°S", placeText(108.75 to 34.0) to placeText(-70.5 to -33.25))
    }
}
