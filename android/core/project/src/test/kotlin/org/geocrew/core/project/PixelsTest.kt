package org.geocrew.core.project

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Xy

class PixelsTest {
    private fun pixels(runs: (Pixels.Run) -> Unit): List<Pair<Int, Int>> =
        buildList { runs(Pixels.Run { line, from, to -> for (c in from..to) add(c to line) }) }

    private fun within(t: List<Double>, width: Int, height: Int, areas: List<List<List<Xy>>>) = pixels { Pixels.within(t, width, height, areas, it) }

    private fun near(column: Double, line: Double, metres: Double, dx: Double, dy: Double, width: Int, height: Int) =
        pixels { Pixels.near(column, line, metres, dx, dy, width, height, it) }

    @Test
    fun aPlaceFallsOnTheColumnAndLineTheGeotransformSaysEvenTurnedAndTiny() {
        // North up, 0.001° pixels from 116, 40.005 down: 116.00175, 40.0037 is 1.75 across and 1.3 down.
        val up = listOf(116.0, 0.001, 0.0, 40.005, 0.0, -0.001)
        val p = assertNotNull(Pixels.of(up, 5, 5, 116.00175, 40.0037))
        assertEquals(1.75, p.x, 1e-9)
        assertEquals(1.3, p.y, 1e-9)
        // The left and top edges are on the raster; just past the right and bottom ones is off it.
        assertEquals(Xy(0.0, 0.0), Pixels.of(up, 5, 5, 116.0, 40.005))
        assertNull(Pixels.of(up, 5, 5, 116.00501, 40.003))
        assertNull(Pixels.of(up, 5, 5, 116.002, 39.99999))
        // A point far off, one that is not a number and a geotransform that squashes everything onto a line.
        assertNull(Pixels.of(up, 5, 5, -73.9, 40.7))
        assertNull(Pixels.of(up, 5, 5, Double.NaN, 40.003))
        assertNull(Pixels.of(listOf(0.0, 1.0, 2.0, 0.0, 0.5, 1.0), 5, 5, 1.0, 1.0))
        assertNull(Pixels.of(listOf(0.0, 1.0, 0.0), 5, 5, 1.0, 1.0))

        // Turned 30° with 7 m by 3 m pixels: the column and line found go back to the place by the geotransform itself.
        val turned = listOf(500_000.3, 6.0621778, 1.5, 4_400_000.7, 3.5, -2.5980762)
        for ((x, y) in listOf(500_010.0 to 4_400_001.0, 500_026.749 to 4_399_999.689)) {
            val q = assertNotNull(Pixels.of(turned, 100, 100, x, y), "$x, $y")
            assertEquals(x, turned[0] + q.x * turned[1] + q.y * turned[2], 1e-6)
            assertEquals(y, turned[3] + q.x * turned[4] + q.y * turned[5], 1e-6)
        }
        // Pixels a nanometre across far from 0 still place to a part of a pixel.
        val tiny = listOf(1_000.0, 1e-9, 0.0, 2_000.0, 0.0, -1e-9)
        assertEquals(2.5, assertNotNull(Pixels.of(tiny, 10, 10, 1_000.0 + 2.5e-9, 2_000.0 - 1e-9)).x, 1e-3)
    }

    @Test
    fun theMiddleOfAPixelIsHalfAPixelInFromItsCorner() {
        val up = listOf(116.0, 0.001, 0.0, 40.005, 0.0, -0.001)
        assertEquals(116.0025, Pixels.centre(up, 2, 0).x, 1e-12)
        assertEquals(40.0045, Pixels.centre(up, 2, 0).y, 1e-12)
    }

    @Test
    fun bilinearValuesFollowAPlaneInsideAndLieLevelAtTheEdgesAndKeepClearOfMissingPixels() {
        // The pixels of a plane, height 3 a column and 7 a line from 2 at the first pixel's middle. Bilinear weighing
        // gives a plane back exactly, so inside the expected value is the plane at the place less half a pixel each way.
        val plane = { c: Int, l: Int -> 2.0 + 3.0 * c + 7.0 * l }
        fun expected(column: Double, line: Double) = 2.0 + 3.0 * (column - 0.5) + 7.0 * (line - 0.5)
        for ((c, l) in listOf(1.75 to 1.3, 0.5 to 0.5, 3.99 to 2.01, 2.5 to 3.5, 1.0 to 4.0)) {
            assertEquals(expected(c, l), assertNotNull(Pixels.bilinear(c, l, 5, 5, plane)), 1e-9, "$c, $l")
        }
        // Within half a pixel of the left edge, the edge column stands in for the one past it: level across.
        assertEquals(expected(0.5, 2.5), Pixels.bilinear(0.1, 2.5, 5, 5, plane)!!, 1e-9)
        assertEquals(expected(4.5, 4.5), Pixels.bilinear(4.9, 4.99, 5, 5, plane)!!, 1e-9)
        assertEquals(listOf(4 to 4), Pixels.around(4.9, 4.99, 5, 5))
        assertEquals(listOf(1 to 0, 2 to 0, 1 to 1, 2 to 1), Pixels.around(1.75, 1.3, 5, 5))
        // Off the raster: none.
        assertNull(Pixels.bilinear(5.0, 1.0, 5, 5, plane))
        assertNull(Pixels.bilinear(-0.01, 1.0, 5, 5, plane))

        // A pixel with no data at 2, 1: a place in it has no value; one next to it takes its own pixel's value as it is.
        val holed = { c: Int, l: Int -> if (c == 2 && l == 1) null else plane(c, l) }
        assertNull(Pixels.bilinear(2.5, 1.5, 5, 5, holed))
        assertEquals(plane(1, 1), Pixels.bilinear(1.75, 1.3, 5, 5, holed))
        // Far from the hole the weighing goes on as before.
        assertEquals(expected(3.9, 3.9), Pixels.bilinear(3.9, 3.9, 5, 5, holed)!!, 1e-9)

        // Very small heights (a millionth of a millimetre a pixel) and a one-pixel raster.
        val small = { c: Int, l: Int -> 1e-9 * (c + l) }
        assertEquals(1e-9 * (1.25 + 0.8), Pixels.bilinear(1.75, 1.3, 5, 5, small)!!, 1e-18)
        assertEquals(42.0, Pixels.bilinear(0.9, 0.1, 1, 1) { _, _ -> 42.0 })
    }

    @Test
    fun theMiddlesWithinAnAreaLeaveOutItsHoleAndWhatIsOffTheRaster() {
        // 1 m pixels from 0, 10 down, 10 by 10. A square 2..6 by 2..6 (in y) holds the middles of columns 2..5 and the
        // lines whose middles have y 2.5..5.5, lines 4..7: 16 pixels, counted by hand. A hole 3..4 by 3..4 takes out the
        // one middle 3.5, 3.5 (column 3, line 6). A second area reaching off the raster to the west keeps only what is on it.
        val t = listOf(0.0, 1.0, 0.0, 10.0, 0.0, -1.0)
        fun ring(x0: Double, y0: Double, x1: Double, y1: Double) = listOf(Xy(x0, y0), Xy(x1, y0), Xy(x1, y1), Xy(x0, y1), Xy(x0, y0))
        val square = listOf(ring(2.0, 2.0, 6.0, 6.0))
        val inside = within(t, 10, 10, listOf(square))
        assertEquals(16, inside.size)
        assertEquals((4..7).flatMap { l -> (2..5).map { c -> c to l } }, inside)
        val holed = within(t, 10, 10, listOf(square + listOf(ring(3.0, 3.0, 4.0, 4.0))))
        assertEquals(inside - (3 to 6), holed)
        // Off to the west by 1000 m: only column 0 of lines 8 and 9 (middles 0.5, 1.5 and 0.5, 0.5).
        assertEquals(listOf(0 to 8, 0 to 9), within(t, 10, 10, listOf(listOf(ring(-1000.0, 0.2, 1.0, 1.9)))))
        // An area smaller than a pixel between middles holds none; one far off and one with no rings hold none.
        assertEquals(emptyList(), within(t, 10, 10, listOf(listOf(ring(4.6, 4.6, 4.9, 4.9)))))
        assertEquals(emptyList(), within(t, 10, 10, listOf(listOf(ring(500.0, 500.0, 600.0, 600.0)))))
        assertEquals(emptyList(), within(t, 10, 10, listOf(emptyList())))
    }

    @Test
    fun theNearPixelsAreThoseWhoseMiddlesLieWithinTheDistanceOfThePlaceCutAtTheEdge() {
        // Pixels 30 m wide and 20 m high, a place at column 2.3, line 1.8 (in pixel 2, 1), 35 m. Worked out by hand from
        // the gaps to the middles: across -54, -24, 6, 36 m for columns 0 to 3, down -26, -6, 14, 34 m for lines 0 to 3.
        // Column 1 reaches 25.5 m up or down (lines 1, 2), column 2 34.5 m (lines 0 to 3), columns 0 and 3 nothing.
        val all = near(2.3, 1.8, 35.0, 30.0, 20.0, 10, 10)
        assertEquals(setOf(1 to 1, 1 to 2, 2 to 0, 2 to 1, 2 to 2, 2 to 3), all.toSet())
        assertEquals(6, all.size)
        // Three lines high: line 3 is off the raster.
        assertEquals(setOf(1 to 1, 1 to 2, 2 to 0, 2 to 1, 2 to 2), near(2.3, 1.8, 35.0, 30.0, 20.0, 10, 3).toSet())
        // Nearer than any middle: the pixel the place lies in alone.
        assertEquals(listOf(2 to 1), near(2.3, 1.8, 1.0, 30.0, 20.0, 10, 10))
        // Off the raster, and on its right edge (off too).
        assertEquals(emptyList(), near(-0.1, 1.0, 100.0, 30.0, 20.0, 10, 10))
        assertEquals(emptyList(), near(10.0, 1.0, 100.0, 30.0, 20.0, 10, 10))
        // The box looked in: 2 (ceil(35/30) + 1) + 1 = 7 across, 2 (ceil(35/20) + 1) + 1 = 7 down.
        assertEquals(49L, Pixels.nearBox(35.0, 30.0, 20.0))
    }

    @Test
    fun theMiddlesWithinUntidyAreasAreThoseASlowCountFinds() {
        // Turned pixels, an area with a hole, one in two parts that overlap, a spike far off the raster and corners on
        // the middles' own lines, against asking for each pixel whether a line to the right of its middle, drawn in the
        // raster's CRS, meets the rings an odd number of times.
        val t = listOf(500_000.3, 6.0621778, 1.5, 4_400_000.7, 3.5, -2.5980762)
        fun at(c: Double, l: Double) = Xy(t[0] + c * t[1] + l * t[2], t[3] + c * t[4] + l * t[5])
        val holed = listOf(
            listOf(at(1.2, 1.1), at(17.9, 3.3), at(5000.0, 9.7), at(14.4, 15.2), at(3.1, 12.6), at(1.2, 1.1)),
            listOf(at(5.3, 5.2), at(9.8, 5.9), at(7.7, 10.4), at(5.3, 5.2)),
        )
        val over = listOf(listOf(at(8.0, 8.05), at(25.0, 8.05), at(25.0, 19.3), at(8.0, 19.3), at(8.0, 8.05)))
        fun inside(p: Xy, rings: List<List<Xy>>) = rings.sumOf { ring ->
            ring.zipWithNext().count { (a, b) -> (a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x }
        } % 2 == 1
        val slow = (0 until 18).flatMap { l -> (0 until 20).map { c -> c to l } }.filter { (c, l) ->
            listOf(holed, over).any { inside(Pixels.centre(t, c, l), it) }
        }
        assertEquals(slow, within(t, 20, 18, listOf(holed, over)))
        assertTrue(slow.size > 100, "${slow.size}")
        // A corner of an area on the line of a row's middles is met once, not twice or never: columns 2 and 3 of line 2.
        val up = listOf(0.0, 1.0, 0.0, 10.0, 0.0, -1.0)
        val kite = listOf(listOf(Xy(1.7, 7.5), Xy(3.2, 9.4), Xy(4.3, 7.5), Xy(3.2, 5.4), Xy(1.7, 7.5)))
        assertEquals(listOf(2 to 2, 3 to 2), within(up, 10, 10, listOf(kite)).filter { it.second == 2 })
        // A ring of thousands of corners round a circle holds about its area in pixels.
        val round = listOf((0..6000).map { k -> Xy(50 + 40.3 * cos(k * PI / 3000), 50 + 40.3 * sin(k * PI / 3000)) })
        assertEquals(PI * 40.3 * 40.3, within(listOf(0.0, 1.0, 0.0, 100.0, 0.0, -1.0), 100, 100, listOf(round)).size.toDouble(), 30.0)
    }
}
