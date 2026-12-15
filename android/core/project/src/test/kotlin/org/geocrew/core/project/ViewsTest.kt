package org.geocrew.core.project

import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.Shapes.Box
import org.junit.Test

class ViewsTest {
    private fun g(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject
    private val view = Box(114.0, 30.0, 114.1, 30.1)

    @Test
    fun pointsShowInsideTheViewOrOnItsEdgeAndNoFurther() {
        assertTrue(Views.shows(g("""{"type": "Point", "coordinates": [114.05, 30.05]}"""), view))
        assertTrue(Views.shows(g("""{"type": "Point", "coordinates": [114.1, 30.05]}"""), view), "on the east edge")
        assertFalse(Views.shows(g("""{"type": "Point", "coordinates": [114.1000001, 30.05]}"""), view))
        assertFalse(Views.shows(g("""{"type": "Point", "coordinates": [0, 0]}"""), view), "a point gone astray")
        // One of two parts in the view is enough, though the other is half the world away.
        assertTrue(Views.shows(g("""{"type": "MultiPoint", "coordinates": [[0, 0], [114.02, 30.09]]}"""), view))
        assertFalse(Views.shows(null, view))
        assertFalse(Views.shows(g("""{"type": "Point", "coordinates": []}"""), view), "no position")
        assertFalse(Views.shows(g("""{"type": "GeometryCollection", "geometries": []}"""), view))
    }

    @Test
    fun aLineShowsWhereItCrossesTheViewNotWhereItsBoxDoes() {
        // Straight across, both ends outside: y = 30.05 runs through the view from west to east.
        assertTrue(Views.shows(g("""{"type": "LineString", "coordinates": [[113.9, 30.05], [114.2, 30.05]]}"""), view))
        // Its box (114.05 to 114.2, 30.05 to 30.2) meets the view, but the line x + y = 144.25 passes the
        // view's north-east corner, where x + y is 144.2 and highest, so none of the view is on it.
        assertFalse(Views.shows(g("""{"type": "LineString", "coordinates": [[114.05, 30.2], [114.2, 30.05]]}"""), view))
        // Just inside the corner: on x + y = 144.19 the corner's 144.2 is above it, so the line cuts the corner off.
        assertTrue(Views.shows(g("""{"type": "LineString", "coordinates": [[114.05, 30.14], [114.14, 30.05]]}"""), view))
        // Upright, off the grid, its x between the view's edges.
        assertTrue(Views.shows(g("""{"type": "LineString", "coordinates": [[114.0333, 29.0], [114.0333, 31.0]]}"""), view))
        assertFalse(Views.shows(g("""{"type": "LineString", "coordinates": [[114.2333, 29.0], [114.2333, 31.0]]}"""), view))
    }

    @Test
    fun anAreaShowsWhenItCoversTheViewButNotWhenTheViewIsInItsHole() {
        val whole = """[[113, 29], [115, 29], [115, 31], [113, 31], [113, 29]]"""
        // No vertex nor edge in the view: the view's middle, 114.05, 30.05, is inside.
        assertTrue(Views.shows(g("""{"type": "Polygon", "coordinates": [$whole]}"""), view))
        // The hole, 113.5 to 114.5 and 29.5 to 30.5, holds the whole view.
        assertFalse(Views.shows(g("""{"type": "Polygon", "coordinates": [$whole, [[113.5, 29.5], [114.5, 29.5], [114.5, 30.5], [113.5, 30.5], [113.5, 29.5]]]}"""), view))
        // A hole the view straddles: the area's fill shows west of 114.05.
        assertTrue(Views.shows(g("""{"type": "Polygon", "coordinates": [$whole, [[114.05, 29.5], [114.5, 29.5], [114.5, 30.5], [114.05, 30.5], [114.05, 29.5]]]}"""), view))
    }

    @Test
    fun tinyNumbersAreTakenAsTheyAre() {
        val small = Box(0.0, 0.0, 1e-7, 1e-7)
        assertTrue(Views.shows(g("""{"type": "Point", "coordinates": [5e-8, 5e-8]}"""), small))
        assertFalse(Views.shows(g("""{"type": "Point", "coordinates": [2e-7, 0]}"""), small))
        assertTrue(Views.shows(g("""{"type": "LineString", "coordinates": [[-1e-7, 5e-8], [2e-7, 5e-8]]}"""), small))
    }
}
