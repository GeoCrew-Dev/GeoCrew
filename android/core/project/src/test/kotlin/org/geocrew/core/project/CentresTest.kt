package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class CentresTest {
    private fun g(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    @Test
    fun anAreaWithAHoleFarFromZeroHasItsCentreOfArea() {
        // Worked by hand: a 10 by 10 square (area 100, centre 5, 5) less a 2 by 2 hole
        // (area 4, centre 2, 2) gives (500 - 8) / 96 = 5.125 each way. Both rings drawn
        // the same way round and far from zero (a zone's metres), so neither the
        // direction nor the size of the numbers may change it.
        val x = 500000.0
        val y = 3300000.0
        val area = g(
            """{"type": "Polygon", "coordinates": [
              [[$x, $y], [${x + 10}, $y], [${x + 10}, ${y + 10}], [$x, ${y + 10}], [$x, $y]],
              [[${x + 1}, ${y + 1}], [${x + 3}, ${y + 1}], [${x + 3}, ${y + 3}], [${x + 1}, ${y + 3}], [${x + 1}, ${y + 1}]]]}""",
        )
        val c = Centres.centre(area)!!
        assertEquals(x + 5.125, c.x, 1e-9)
        assertEquals(y + 5.125, c.y, 1e-9)
        // It lies in the area, so the point on it is the same point.
        assertEquals(c, Centres.on(area))
    }

    @Test
    fun theCentreOfAHookLiesOutsideItAndThePointOnItIsInside() {
        // A 3 by 3 square less the 2 by 1 piece x 1..3, y 1..2 (area 7):
        // x = (9 * 1.5 - 2 * 2) / 7 = 9.5 / 7, y = 1.5, in the piece taken away.
        val hook = g("""{"type": "Polygon", "coordinates": [[[0, 0], [3, 0], [3, 1], [1, 1], [1, 2], [3, 2], [3, 3], [0, 3], [0, 0]]]}""")
        val c = Centres.centre(hook)!!
        assertEquals(9.5 / 7, c.x, 1e-12)
        assertEquals(1.5, c.y, 1e-12)
        // Across at y = 1.5 the area runs from x = 0 to x = 1: its middle.
        val on = Centres.on(hook)!!
        assertEquals(0.5, on.x, 1e-12)
        assertEquals(1.5, on.y, 1e-12)
    }

    @Test
    fun linesGoByTheirLengthAndPointsByTheirMean() {
        // Two pieces of 10: middles (5, 0) and (10, 5), so (7.5, 2.5); nearest on the line
        // is 2.5 off on either piece, the first found kept.
        val bend = g("""{"type": "LineString", "coordinates": [[0, 0], [10, 0], [10, 10]]}""")
        assertEquals(Shapes.Xy(7.5, 2.5), Centres.centre(bend))
        assertEquals(Shapes.Xy(7.5, 0.0), Centres.on(bend))
        // One point far off pulls the mean; the point on it is the nearest real one.
        val points = g("""{"type": "MultiPoint", "coordinates": [[0, 0], [4, 0], [100, 0]]}""")
        assertEquals(104.0 / 3, Centres.centre(points)!!.x, 1e-12)
        assertEquals(Shapes.Xy(4.0, 0.0), Centres.on(points))
        // A line of one point repeated has no length: its point.
        assertEquals(Shapes.Xy(2.0, 3.0), Centres.centre(g("""{"type": "LineString", "coordinates": [[2, 3], [2, 3]]}""")))
        assertNull(Centres.centre(null))
        assertNull(Centres.centre(g("""{"type": "Polygon", "coordinates": []}""")))
    }

    @Test
    fun twoAreasWithAGapAtTheirMiddleGiveAPlaceInsideTheLarger() {
        // A field of 10 × 4 below and one of 10 × 2 above: their centre, at y = 7.33, is in the gap between them.
        val fields = Json.parseToJsonElement(
            """{"type": "MultiPolygon", "coordinates": [[[[0, 20], [10, 20], [10, 22], [0, 22], [0, 20]]], [[[0, 0], [10, 0], [10, 4], [0, 4], [0, 0]]]]}""",
        ).jsonObject
        assertEquals(Shapes.Xy(5.0, 2.0), Centres.on(fields), "the larger's own middle, not a corner of either")
        assertTrue(Shapes.inArea(Centres.on(fields)!!, fields))
    }

    @Test
    fun anEmptyHoleIsNoHole() {
        val area = Json.parseToJsonElement("""{"type": "Polygon", "coordinates": [[[0, 0], [4, 0], [4, 4], [0, 4], [0, 0]], []]}""").jsonObject
        assertEquals(Shapes.Xy(2.0, 2.0), Centres.centre(area))
        assertEquals(1, Shapes.areas(area).single().size)
    }

    // A 2 cm square with a 1 cm hole in its lower left quarter, drawn the other way round, in a 3° zone's metres: the area
    // less the hole is 4 − 1 = 3 cm²; the centre by hand (4·(1, 1) − 1·(0.5, 0.5)) / 3 = 7/6 cm from the corner each way.
    // Where which way a ring runs is told from its large coordinates alone, that is a guess at this size.
    @Test
    fun anAreaOfCentimetresFarFromZeroStillHasItsCentre() {
        val cm = 0.0078125 // a 128th of a metre, near enough one, that a double adds to millions without rounding
        for ((x, y) in listOf(38_500_000.0 to 3_390_000.0, 38_500_123.5 to 3_391_007.25, 12_724_000.25 to -2_100_000.5)) {
            fun p(i: Double, j: Double) = "[${x + i * cm}, ${y + j * cm}]"
            val shape = g("""{"type": "Polygon", "coordinates": [[${p(0.0, 0.0)}, ${p(0.0, 2.0)}, ${p(2.0, 2.0)}, ${p(2.0, 0.0)}, ${p(0.0, 0.0)}],
                [${p(0.0, 0.0)}, ${p(1.0, 0.0)}, ${p(1.0, 1.0)}, ${p(0.0, 1.0)}, ${p(0.0, 0.0)}]]}""")
            val c = Centres.centre(shape)!!
            assertEquals(7 / 6.0, (c.x - x) / cm, 1e-5)
            assertEquals(7 / 6.0, (c.y - y) / cm, 1e-5)
            val on = Centres.on(shape)!!
            assertTrue(Shapes.inAreas(on, Shapes.areas(shape)), "$on")
        }
    }

    // An area flattened onto the line y = 0.37 x: its sums come to a few parts in 10¹⁶ of its size, not to nothing. Its
    // edges run 3 along, 4 on, 2 back and 5 back, each going twice over, so the middle of their length is worked out by hand.
    @Test
    fun anAreaFlattenedToALineHasTheMiddleOfThatLine() {
        val stops = listOf(0.1, 3.1, 7.1, 5.1, 0.1)
        for ((x, y) in listOf(0.0 to 0.0, 500_123.3 to 3_390_456.7)) {
            val shape = g("""{"type": "Polygon", "coordinates": [[${stops.joinToString { "[${x + it}, ${y + it * 0.37}]" }}]]}""")
            // (3·1.6 + 4·5.1 + 2·6.1 + 5·2.6) / 14
            val along = 50.4 / 14
            val c = Centres.centre(shape)!!
            assertEquals(x + along, c.x, 1e-6)
            assertEquals(y + along * 0.37, c.y, 1e-6)
        }
    }
}
