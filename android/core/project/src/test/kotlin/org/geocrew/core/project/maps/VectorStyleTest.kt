package org.geocrew.core.project.maps

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.geocrew.core.project.maps.VectorStyle.Shape

class VectorStyleTest {
    // The layers of OpenMapTiles 3.15, of Protomaps' basemap 4, of Shortbread 1.0, as their documents list them.
    private val openMapTiles = listOf("water", "waterway", "landcover", "landuse", "mountain_peak", "park", "boundary", "aeroway", "transportation", "building", "water_name", "transportation_name", "place", "housenumber", "poi", "aerodrome_label")
    private val protomaps = listOf("earth", "landcover", "landuse", "water", "roads", "buildings", "boundaries", "places", "pois")
    private val shortbread = listOf("ocean", "water_polygons", "water_lines", "boundaries", "land", "buildings", "streets", "street_labels", "place_labels", "ferries", "addresses")

    @Test
    fun everyLayerOfTheUsualSchemasIsDrawnAsWhatItIs() {
        for (names in listOf(openMapTiles, protomaps, shortbread)) {
            val rules = VectorStyle.rules(names)
            assertEquals(names.toSet() - setOf("housenumber", "addresses"), rules.map { it.from }.toSet(), "none is left out")
            fun first(name: String) = rules.indexOfFirst { it.from == name }
            fun last(name: String) = rules.indexOfLast { it.from == name }
            val water = names.first { "water" in it }
            val road = names.first { it == "transportation" || it == "roads" || it == "streets" }
            assertTrue(last(water) < first(road), "a bridge is over the water")
            assertTrue(names.filter { it.startsWith("land") || it == "earth" }.all { last(it) < first(water) }, "water is over the land")
            assertTrue(rules.filter { "name" in it.from || "label" in it.from || "place" in it.from }.all { it.shape == Shape.NAME }, "the name of a lake is no water")
            assertTrue(rules.indexOfFirst { it.shape == Shape.NAME } > rules.indexOfLast { it.shape != Shape.NAME }, "names over all else")
        }
    }

    @Test
    fun theUsersOwnLayersShowEachInAColourOfItsOwn() {
        val rules = VectorStyle.rules(listOf("地层界线", "产状", "faults"))
        assertEquals(3, rules.map { it.color }.toSet().size)
        for (name in listOf("地层界线", "产状", "faults")) assertEquals(Shape.entries.toSet() - Shape.NAME, rules.filter { it.from == name }.map { it.shape }.toSet())
        assertEquals(emptyList(), VectorStyle.rules(emptyList()))
        assertTrue(rules.all { r -> r.width.zipWithNext().all { (a, b) -> a.first < b.first } }, "zooms rise, as MapLibre wants them")
    }
}
