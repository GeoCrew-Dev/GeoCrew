package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class MapLabelsTest {
    private fun geometry(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test
    fun aLongLineIsLabelledAgainAlongIt() {
        assertEquals(listOf(0.5), MapLabels.repeatsAlong(500.0), "a short line once, in the middle")
        assertEquals(listOf(0.5), MapLabels.repeatsAlong(5_000.0), "two would leave the middle bare: still one")
        val five = MapLabels.repeatsAlong(10_000.0)
        assertEquals(5, five.size)
        assertEquals(0.5, five.first(), "the middle first")
        assertEquals(listOf(0.1, 0.3, 0.5, 0.7, 0.9), five.sorted().map { Math.round(it * 10) / 10.0 })
        assertEquals(7, MapLabels.repeatsAlong(1_000_000.0).size, "at most seven")
        // About 11 km along the equator: five labels, each turned with the line, the first in the middle.
        val placed = MapLabels.anchors(geometry("""{"type":"LineString","coordinates":[[0,0],[0.1,0]]}"""))
        assertEquals(5, placed.size)
        near(0.05, placed.first().first.first, 1e-9)
        assertTrue(placed.all { it.third == "line" && kotlin.math.abs(it.second) < 1e-9 })
        assertEquals(1, MapLabels.anchors(geometry("""{"type":"LineString","coordinates":[[0,0],[0.1,0]]}"""), repeat = false).size)
        assertEquals(1, MapLabels.anchors(geometry("""{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,1],[0,0]]]}""")).size, "an area once")
    }

    @Test
    fun labelsShowFromOneOfTheZoomsTheMapHasLayersFor() {
        assertEquals(0, MapLabels.zoomClass(0))
        assertEquals(0, MapLabels.zoomClass(10), "below the first, always")
        assertEquals(11, MapLabels.zoomClass(11))
        assertEquals(11, MapLabels.zoomClass(13))
        assertEquals(14, MapLabels.zoomClass(22))
        assertEquals(0, MapLabels.zoomClass(-3))
        assertEquals(LabelLook().key, LabelLook(minZoom = 14).key, "the same image at any zoom")
    }

    @Test
    fun darkLabelsGetALightHalo() {
        assertEquals(0xFF000000.toInt(), MapLabels.haloFor(0xFFFFFFFF.toInt()), "white text, black halo")
        assertEquals(0xFF000000.toInt(), MapLabels.haloFor(0xFFFFEB3B.toInt()), "yellow is light")
        assertEquals(0xFFFFFFFF.toInt(), MapLabels.haloFor(0xFF000000.toInt()), "black text, white halo")
        assertEquals(0xFFFFFFFF.toInt(), MapLabels.haloFor(0xFF1E88E5.toInt()), "blue is dark enough")
    }

    @Test
    fun labelsOfAnotherLookAreOtherImages() {
        assertTrue(LabelLook().key != LabelLook(size = 17f).key)
        assertTrue(LabelLook().key != LabelLook(color = 0xFF000000.toInt()).key)
    }

    private fun near(expected: Double, actual: Double, within: Double = 1e-9) = assertEquals(expected, actual, within)

    @Test
    fun lineLabelSitsHalfwayAlongItsLength() {
        val (at, rotate, kind) = assertNotNull(MapLabels.anchor(geometry("""{"type":"LineString","coordinates":[[0,0],[1,0],[3,0]]}""")))
        near(1.5, at.first)
        near(0.0, at.second)
        near(0.0, rotate)
        assertEquals("line", kind)
    }

    @Test
    fun lineLabelTurnsWithTheLineAndStaysUpright() {
        // Going north-east near the equator (the longitude shrinks a little by the latitude's cosine): the text rises to the right, a turn of 45 degrees anticlockwise.
        near(-45.0, MapLabels.anchor(geometry("""{"type":"LineString","coordinates":[[0,0],[1,1]]}"""))!!.second, 0.01)
        // The same line drawn the other way would be upside down, so it is turned round.
        near(-45.0, MapLabels.anchor(geometry("""{"type":"LineString","coordinates":[[1,1],[0,0]]}"""))!!.second, 0.01)
        // Straight north: a quarter turn.
        near(-90.0, MapLabels.anchor(geometry("""{"type":"LineString","coordinates":[[0,0],[0,1]]}"""))!!.second)
    }

    @Test
    fun multiLineUsesItsLongestPart() {
        val (at, _, _) = assertNotNull(MapLabels.anchor(geometry("""{"type":"MultiLineString","coordinates":[[[10,0],[10.1,0]],[[0,0],[2,0]]]}""")))
        near(1.0, at.first)
    }

    @Test
    fun areaLabelSitsAtTheCentroid() {
        val (at, rotate, kind) = assertNotNull(MapLabels.anchor(geometry("""{"type":"Polygon","coordinates":[[[0,0],[4,0],[4,2],[0,2],[0,0]]]}""")))
        near(2.0, at.first)
        near(1.0, at.second)
        near(0.0, rotate)
        assertEquals("area", kind)
    }

    @Test
    fun aBentAreaGetsItsLabelInsideIt() {
        // A C shape: its centroid falls in the gap, so the label goes in the widest part of the line halfway up.
        val c = """{"type":"Polygon","coordinates":[[[0,0],[4,0],[4,1],[1,1],[1,3],[4,3],[4,4],[0,4],[0,0]]]}"""
        val (at, _, kind) = assertNotNull(MapLabels.anchor(geometry(c)))
        assertEquals("area", kind)
        near(0.5, at.first)
        near(2.0, at.second)
    }

    @Test
    fun aCentroidInAHoleMovesOutOfIt() {
        val ring = """{"type":"Polygon","coordinates":[[[0,0],[6,0],[6,6],[0,6],[0,0]],[[1,1],[5,1],[5,5],[1,5],[1,1]]]}"""
        val (at, _, _) = assertNotNull(MapLabels.anchor(geometry(ring)))
        near(3.0, at.second)
        assertTrue(at.first < 1 || at.first > 5, "not in the hole: ${at.first}")
        assertEquals(false, MapLabels.inside(listOf(listOf(0.0 to 0.0, 6.0 to 0.0, 6.0 to 6.0, 0.0 to 6.0), listOf(1.0 to 1.0, 5.0 to 1.0, 5.0 to 5.0, 1.0 to 5.0)), 3.0 to 3.0))
    }

    @Test
    fun multiPolygonUsesItsBiggestPart() {
        val (at, _, _) = assertNotNull(
            MapLabels.anchor(geometry("""{"type":"MultiPolygon","coordinates":[[[[10,10],[11,10],[11,11],[10,10]]],[[[0,0],[2,0],[2,2],[0,2],[0,0]]]]}""")),
        )
        near(1.0, at.first)
        near(1.0, at.second)
    }

    @Test
    fun flatRingFallsBackToTheMiddleOfItsPoints() {
        val (at, _, _) = assertNotNull(MapLabels.anchor(geometry("""{"type":"Polygon","coordinates":[[[0,0],[1,0],[2,0],[0,0]]]}""")))
        near(1.0, at.first)
    }

    @Test
    fun pointsAndBrokenGeometriesGetNoShapeLabel() {
        assertNull(MapLabels.anchor(geometry("""{"type":"Point","coordinates":[0,0]}""")))
        assertNull(MapLabels.anchor(geometry("""{"type":"LineString","coordinates":[[0,0]]}""")))
        assertNull(MapLabels.anchor(null))
    }

    private fun near(expected: Pair<Double, Double>, actual: Pair<Double, Double>) {
        near(expected.first, actual.first, 1e-9)
        near(expected.second, actual.second, 1e-9)
    }

    @Test
    fun anAttitudeSymbolRunsAlongTheStrikeWithItsTickTowardTheDip() {
        // Dipping east: the strike runs north and south, the tick points right, the angle beyond it.
        val east = MapLabels.attitudeMark(90.0, half = 10.0, tick = 5.0)
        near(0.0 to 10.0, east.strikeFrom)
        near(0.0 to -10.0, east.strikeTo)
        near(5.0 to 0.0, east.tick)
        near(1.0 to 0.0, east.toward)
        // Dipping north: the strike runs east and west, the tick points up (y grows downward).
        val north = MapLabels.attitudeMark(0.0, half = 10.0, tick = 5.0)
        near(-10.0 to 0.0, north.strikeTo)
        near(0.0 to -5.0, north.tick)
        // Dipping south-west: the tick goes left and down; the strike (by the right-hand rule, 135) right and down.
        val southWest = MapLabels.attitudeMark(225.0, half = 10.0, tick = 5.0)
        val k = Math.sqrt(0.5)
        near(-5.0 * k to 5.0 * k, southWest.tick)
        near(10.0 * k to 10.0 * k, southWest.strikeTo)
    }

    @Test
    fun anAttitudeSymbolShowsWholeDegreesAndACrossForALevelBed() {
        assertEquals(135 to 42, MapLabels.attitudeShown(135.4, 41.6))
        assertEquals(0 to 30, MapLabels.attitudeShown(359.6, 30.0), "359.6 is read as 0")
        assertEquals(350 to 90, MapLabels.attitudeShown(-10.0, 95.0), "a direction past north comes round; a dip stays at most 90")
        assertNull(MapLabels.attitudeShown(null, 30.0), "a tilted bed with no direction gets no symbol")
        assertNull(MapLabels.attitudeShown(120.0, null))
        assertNull(MapLabels.attitudeShown(null, null))
        // A level bed, as the app keeps it (dip 0, no direction), or with a direction from elsewhere: a cross, no number.
        assertEquals(null to 0, MapLabels.attitudeShown(null, 0.0))
        assertEquals(null to 0, MapLabels.attitudeShown(null, -0.0), "minus zero is level too")
        assertEquals(null to 0, MapLabels.attitudeShown(120.0, 0.2), "0.2 shows as 0, which points nowhere")
        assertEquals(null to 0, MapLabels.attitudeShown(null, 1e-12), "a tiny dip is level")
        assertEquals(null to 0, MapLabels.attitudeShown(null, 0.49))
        assertNull(MapLabels.attitudeShown(null, 0.5), "0.5 shows as 1: tilted, and with no direction no symbol")
        assertEquals(1 to 1, MapLabels.attitudeShown(0.5, 0.5), "whole degrees round half up (Math.round)")
    }

    @Test
    fun aLevelBedFromItsFieldsIsACrossOfEqualArms() {
        fun of(vararg pairs: Pair<String, String?>) =
            MapLabels.attitudeOf(JsonObject(pairs.associate { (k, v) -> k to (if (v == null) JsonNull else JsonPrimitive(v)) }), "倾向", "倾角")
        assertEquals(null to 0, of("倾向" to null, "倾角" to "0"), "dip direction left empty")
        assertEquals(null to 0, of("倾向" to "", "倾角" to " 0 "), "an empty text and spaces round the dip")
        assertEquals(null to 0, of("倾角" to "0"), "no dip direction at all")
        assertNull(of("倾向" to null, "倾角" to null), "nothing measured: the dot stays")
        assertNull(of("倾向" to "90", "倾角" to "很缓"), "a dip that is not a number")
        // The two arms: as long as each other, at right angles, crossing at the point. Worked by hand: (0,±8) and (±8,0).
        val (one, two) = MapLabels.levelMark(half = 8.0)
        fun length(arm: Pair<Pair<Double, Double>, Pair<Double, Double>>) = Math.hypot(arm.second.first - arm.first.first, arm.second.second - arm.first.second)
        assertEquals(16.0, length(one), 1e-9)
        assertEquals(length(one), length(two), 1e-9)
        val dot = (one.second.first - one.first.first) * (two.second.first - two.first.first) + (one.second.second - one.first.second) * (two.second.second - two.first.second)
        assertEquals(0.0, dot, 1e-9, "at right angles")
        near(0.0 to 0.0, (one.first.first + one.second.first) / 2 to (one.first.second + one.second.second) / 2)
        near(0.0 to 0.0, (two.first.first + two.second.first) / 2 to (two.first.second + two.second.second) / 2)
        assertEquals(8.0, MapLabels.attitudeReach(null), 1e-9, "a name starts past the cross's right arm")
    }

    @Test
    fun aNameStartsBeyondThePointsAttitudeSymbol() {
        assertEquals(24.0, MapLabels.attitudeReach(90), 1e-9, "dipping east, past the angle written there")
        assertEquals(11.0, MapLabels.attitudeReach(0), 1e-9, "dipping north, past the line along the strike")
        assertEquals(11.0, MapLabels.attitudeReach(180), 1e-9)
        assertTrue(MapLabels.attitudeReach(270) < 1.0, "dipping west, nothing reaches right")
        assertTrue(MapLabels.attitudeReach(20) < 12.0, "an angle above the name is not in its way")
    }
}
