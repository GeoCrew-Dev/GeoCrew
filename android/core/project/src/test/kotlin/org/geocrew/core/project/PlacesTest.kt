package org.geocrew.core.project

import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class PlacesTest {
    private fun g(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    // Nine field points a few hundred metres apart, one typed as 0, 0, and some that say nowhere.
    private val points: List<JsonObject?> = (0..8).map { i -> g("""{"type": "Point", "coordinates": [${114.300 + i * 0.001}, ${30.600 + i * 0.001}]}""") } +
        listOf(
            g("""{"type": "Point", "coordinates": [0, 0]}"""),
            null,
            g("""{"type": "Point", "coordinates": []}"""),
            g("""{"type": "Point", "coordinates": ["114", "30"]}"""),
            g("""{"type": "GeometryCollection", "geometries": []}"""),
        )

    @Test
    fun theCentreIsTheMedianSoAFarPointDoesNotMoveIt() {
        // Ten middles: longitudes 0 and 114.300 to 114.308; the fifth and sixth sorted are 114.303 and 114.304.
        val (x, y) = Places.centre(points)!!
        assertEquals(114.3035, x, 1e-9)
        assertEquals(30.6035, y, 1e-9)
        // The box's middle would have been about 57.15, 15.30: in the wrong hemisphere's half.
        assertTrue(x > 114.0, "$x")
        assertNull(Places.centre(listOf(null, g("""{"type": "LineString", "coordinates": []}"""))))
        // An odd count takes the middle one.
        assertEquals(2.0, Places.median(listOf(5.0, -1e-300, 2.0)))
        assertFailsWith<IllegalArgumentException> { Places.median(emptyList()) }
    }

    @Test
    fun aGeometrysMiddleIsItsBoxsMiddle() {
        // A line not on any grid, with a bent ring of a multipolygon beside it in a collection.
        val line = g("""{"type": "GeometryCollection", "geometries": [
            {"type": "LineString", "coordinates": [[114.30017, 30.60003], [114.30121, 30.60391]]},
            {"type": "MultiPolygon", "coordinates": [[[[114.299, 30.601], [114.3002, 30.6013], [114.2995, 30.6024], [114.299, 30.601]]]]}]}""")
        val (x, y) = Places.middle(line)!!
        // West 114.299, east 114.30121; south 30.60003, north 30.60391.
        assertEquals((114.299 + 114.30121) / 2, x, 1e-12)
        assertEquals((30.60003 + 30.60391) / 2, y, 1e-12)
        assertEquals(6, Places.positions(line).size, "two of the line, four of the ring")
    }

    @Test
    fun distancesAreOnTheGreatCircle() {
        // A degree of a great circle is the radius times pi over 180, along a meridian or the equator.
        assertEquals(Places.EARTH_RADIUS * PI / 180, Places.metresBetween(114.3, 30.0, 114.3, 31.0), 1e-6)
        assertEquals(Places.EARTH_RADIUS * PI / 180, Places.metresBetween(-0.5, 0.0, 0.5, 0.0), 1e-6)
        // A ten-millionth of a degree is about a centimetre, not rounded away.
        assertEquals(Places.EARTH_RADIUS * PI / 180 * 1e-7, Places.metresBetween(114.3, 0.0, 114.3000001, 0.0), 1e-9)
        // The far side of the Earth: half its circumference.
        assertEquals(Places.EARTH_RADIUS * PI, Places.metresBetween(0.0, 0.0, 180.0, 0.0), 1e-3)
    }

    @Test
    fun theFarthestPositionSaysWhetherALayerIsTooWideToMeasureLocally() {
        val centre = Places.centre(points)!!
        assertTrue(Places.farthest(points, centre) > Places.MAX_FROM_CENTRE, "0, 0 is far off")
        val near = points.take(9)
        // The farthest of the nine is either end, 0.0045 degrees each way from the centre.
        val expected = Places.metresBetween(114.3035, 30.6035, 114.308, 30.608)
        assertEquals(expected, Places.farthest(near, centre), 1e-6)
        assertTrue(expected < 1_000.0)
        assertEquals(0.0, Places.farthest(listOf(null), centre))
    }
}
